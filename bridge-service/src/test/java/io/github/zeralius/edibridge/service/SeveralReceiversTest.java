package io.github.zeralius.edibridge.service;

import static io.github.zeralius.edibridge.service.TestSupport.sample;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.zeralius.edibridge.service.FakeWms.Request;
import io.github.zeralius.edibridge.service.Outbox.Delivery;
import io.github.zeralius.edibridge.service.Outbox.Status;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** The warehouse gets everything, the yard only despatch advices, and neither notices the other. */
@SpringBootTest
@AutoConfigureMetrics
@Import(TestSupport.Infrastructure.class)
class SeveralReceiversTest {

  private static final FakeWms YARD = new FakeWms();
  private static final AtomicInteger NUMBERS = new AtomicInteger(5000);

  @DynamicPropertySource
  static void yard(DynamicPropertyRegistry registry) {
    registry.add("edibridge.receivers.yard.url", YARD::url);
    registry.add("edibridge.receivers.yard.documents", () -> "DESPATCH_ADVICE");
  }

  @AfterAll
  static void stop() {
    YARD.close();
  }

  @Autowired Intake intake;
  @Autowired Outbox outbox;
  @Autowired FakeWms wms;
  @Autowired JdbcClient jdbc;
  @Autowired MeterRegistry registry;
  @Autowired PostgreSQLContainer postgres;

  private final int number = NUMBERS.incrementAndGet();
  private final String document = "DES-" + number;

  @Test
  void bothGetADespatchAdviceAndOnlyTheWarehouseAnInvoice() {
    UUID advice = send(advice(document));
    UUID invoice = send(invoice());
    awaitStates(advice, Status.DELIVERED, Status.DELIVERED);
    awaitStates(invoice, Status.DELIVERED);

    assertThat(outbox.deliveriesOf(advice))
        .extracting(Delivery::receiver)
        .containsExactly("wms", "yard");
    assertThat(outbox.deliveriesOf(invoice)).extracting(Delivery::receiver).containsExactly("wms");
    Request there = wms.requestsFor(document).getFirst();
    Request yard = YARD.requestsFor(document).getFirst();
    assertThat(yard.path()).isEqualTo("/api/v1/expected-deliveries");
    assertThat(yard.body()).isEqualTo(there.body());
    assertThat(yard.messageId()).isNotEqualTo(there.messageId());
    assertThat(YARD.all()).noneMatch(request -> request.path().endsWith("/invoices"));
  }

  @Test
  void aReceiverThatIsDownNeitherHoldsUpNorRepeatsTheOther() {
    YARD.plan(document, 503, 503, FakeWms.LOSE_THE_ANSWER);
    UUID advice = send(advice(document));
    awaitStates(advice, Status.DELIVERED, Status.DELIVERED);

    assertThat(YARD.requestsFor(document)).hasSize(4);
    assertThat(YARD.requestsFor(document).stream().map(Request::messageId).distinct()).hasSize(1);
    assertThat(wms.requestsFor(document)).hasSize(1);
    assertThat(outbox.deliveriesOf(advice)).extracting(Delivery::attempts).containsExactly(1, 4);
  }

  @Test
  void aReceiverThatDoesNotAnswerHoldsUpOnlyItself() {
    var answers = YARD.holdAnswers();
    try {
      UUID first = send(advice(document));
      await().until(() -> !YARD.requestsFor(document).isEmpty());
      UUID second = send(advice(document + "-B").replace("DSP" + number, "DSP" + number + "B"));
      awaitStates(second, Status.DELIVERED, Status.PENDING);
      assertThat(outbox.deliveriesOf(first).getFirst().status()).isEqualTo(Status.DELIVERED);
      assertThat(
              registry
                  .get("edibridge.deliveries.waiting.age")
                  .tag("receiver", "yard")
                  .gauge()
                  .value())
          .isPositive();

      answers.countDown();
      awaitStates(first, Status.DELIVERED, Status.DELIVERED);
      awaitStates(second, Status.DELIVERED, Status.DELIVERED);
      assertThat(YARD.requestsFor(document + "-B")).hasSize(1);
    } finally {
      answers.countDown();
    }
  }

  @Test
  void whatOneRefusesIsParkedAndRetriedOnlyThere() {
    YARD.plan(document, 409);
    UUID advice = send(advice(document));
    awaitStates(advice, Status.DELIVERED, Status.PARKED);

    assertThat(outbox.retryParked(advice)).isEqualTo(1);
    awaitStates(advice, Status.DELIVERED, Status.DELIVERED);
    assertThat(wms.requestsFor(document)).hasSize(1);
    assertThat(YARD.requestsFor(document)).hasSize(2);
  }

  @Test
  void aReplacementWaitsOnlyWhereTheOriginalIsMissing() {
    YARD.plan(document, 503, 503, 503);
    send(advice(document));
    UUID replacement =
        send(
            advice(document)
                .replace("DSP" + number, "DSP" + number + "R")
                .replace("+" + document + "+9'", "+" + document + "+5'"));
    awaitStates(replacement, Status.DELIVERED, Status.PENDING);
    assertThat(YARD.requestsFor(document)).as("the original isn't there yet").hasSizeLessThan(4);

    awaitStates(replacement, Status.DELIVERED, Status.DELIVERED);
    assertThat(wms.requestsFor(document)).hasSize(2);
    assertThat(YARD.requestsFor(document)).hasSize(5);
    assertThat(YARD.requestsFor(document).getLast().body()).contains("REPLACE");
  }

  @Test
  void whatWaitsForARemovedReceiverIsReported() {
    UUID advice = send(advice(document));
    awaitStates(advice, Status.DELIVERED, Status.DELIVERED);
    jdbc.sql(
            """
            UPDATE outbox_deliveries SET receiver = 'gone', status = 'PENDING'
            WHERE interchange_id = ? AND receiver = 'yard'
            """)
        .param(advice)
        .update();
    assertThat(outbox.waitingForNobody()).containsOnlyKeys("gone").containsEntry("gone", 1);
    jdbc.sql("UPDATE outbox_deliveries SET status = 'PARKED' WHERE receiver = 'gone'").update();
    assertThat(outbox.retryParked(advice)).as("nobody would deliver it").isZero();
    assertThat(YARD.requestsFor(document)).hasSize(1);
  }

  /** The database of a bridge that had only the warehouse, with a document on its way. */
  @Test
  void whatWaitedBeforeTheUpdateStillGoesToTheWarehouse() {
    jdbc.sql("CREATE SCHEMA before").update();
    var before =
        Flyway.configure()
            .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
            .schemas("before");
    before.target("4").load().migrate();
    UUID interchange = UUID.randomUUID();
    jdbc.sql(
            """
            INSERT INTO before.interchanges
              (id, status, sender_id, sender_qualifier, recipient_id, recipient_qualifier,
               control_reference, test, content, content_hash, problems)
            VALUES (?, 'ACCEPTED', 'a', '14', 'b', '14', 'R1', false, '', '', '[]')
            """)
        .param(interchange)
        .update();
    jdbc.sql(
            """
            INSERT INTO before.outbox_deliveries
              (message_id, interchange_id, document_type, document_number, ordering_keys, payload)
            VALUES (gen_random_uuid(), ?, 'INVOICE', 'I-1', '{a/D-1}', '{}')
            """)
        .param(interchange)
        .update();

    before.target("latest").load().migrate();

    assertThat(
            jdbc.sql("SELECT receiver || ' ' || status FROM before.outbox_deliveries")
                .query(String.class)
                .list())
        .containsExactly("wms PENDING");
  }

  private String advice(String documentNumber) {
    return sample("desadv/two-pallets.edi")
        .replace("DSP0000123", "DSP" + number)
        .replace("DES-2026-0815", documentNumber);
  }

  private String invoice() {
    return sample("invoic/two-rates.edi")
        .replace("INV0000456", "INV" + number)
        .replace("INV-2026-0456", "INV-" + number)
        .replace("DES-2026-0815", document);
  }

  private UUID send(String edifact) {
    var receipt = intake.receive(edifact);
    assertThat(receipt.problems()).isEmpty();
    return receipt.interchange().orElseThrow().id();
  }

  private void awaitStates(UUID interchange, Status... expected) {
    await()
        .atMost(Duration.ofSeconds(15))
        .pollInterval(Duration.ofMillis(20))
        .until(() -> states(interchange).equals(Arrays.asList(expected)));
  }

  private List<Status> states(UUID interchange) {
    return outbox.deliveriesOf(interchange).stream().map(Delivery::status).toList();
  }
}
