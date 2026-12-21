package io.github.zeralius.edibridge.service;

import static io.github.zeralius.edibridge.service.TestSupport.sample;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.jayway.jsonpath.JsonPath;
import io.github.zeralius.edibridge.service.FakeWms.Request;
import java.io.UnsupportedEncodingException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.json.JsonAssert;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * An interchange's whole way through the bridge: in over REST, acknowledged, stored, and delivered
 * to a warehouse that doesn't always answer.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestSupport.Infrastructure.class)
class InterchangeApiTest {

  private static final MediaType EDIFACT = MediaType.parseMediaType("application/EDIFACT");
  private static final Duration LONG_ENOUGH = Duration.ofSeconds(15);
  private static final AtomicInteger NUMBERS = new AtomicInteger(1000);

  @Autowired MockMvcTester mvc;
  @Autowired FakeWms wms;
  @Autowired JdbcClient jdbc;

  // Every test sends its own interchange with its own document, so they don't see each other
  private final int number = NUMBERS.incrementAndGet();
  private final String reference = "DSP" + number;
  private final String document = "DES-" + number;

  @Test
  void acknowledgesAndDeliversADespatchAdvice() {
    // The sample as it is: what the warehouse gets must be exactly the contract with the WMS stub
    MvcTestResult result = send(sample("desadv/two-pallets.edi"));

    assertThat(result).hasStatus(HttpStatus.ACCEPTED);
    assertThat(result).doesNotContainHeader(InterchangeController.REPLAYED);
    assertThat(text(result, "$.status")).isEqualTo("ACCEPTED");
    assertThat(text(result, "$.contrl"))
        .contains("'UCI+DSP0000123+9520000000011:14+9520000000028:14+7'");

    Request request = awaitRequests("DES-2026-0815", 1).getFirst();
    assertThat(request.contentType()).isEqualTo("application/json");
    assertThat(request.messageId()).isNotBlank();
    JsonAssert.comparator(JsonCompareMode.STRICT)
        .assertIsMatch(sample("wms/delivery-notice.json"), request.body());

    awaitDelivery(result, "DELIVERED");
    assertThat(show(result)).bodyJson().extractingPath("$.deliveries[0].attempts").isEqualTo(1);
  }

  @Test
  void deliversAnInvoice() {
    // As it is, like the despatch advice above
    MvcTestResult result = send(sample("invoic/two-rates.edi"));

    assertThat(result).hasStatus(HttpStatus.ACCEPTED);
    Request request = awaitRequests("INV-2026-0456", 1).getFirst();
    assertThat(request.path()).isEqualTo("/api/v1/invoices");
    JsonAssert.comparator(JsonCompareMode.STRICT)
        .assertIsMatch(sample("wms/invoice-notice.json"), request.body());
    awaitDelivery(result, "DELIVERED");
    assertThat(show(result))
        .bodyJson()
        .extractingPath("$.deliveries[0].documentType")
        .isEqualTo("INVOICE");
  }

  @Test
  void holdsAnInvoiceBackUntilEveryDeliveryItIsAboutHasArrived() {
    String other = document + "-B";
    wms.plan(other, 503, 503, 503);
    MvcTestResult first = send(advice());
    awaitDelivery(first, "DELIVERED");
    send(advice().replace(reference, reference + "B").replace(document, other));
    awaitRequests(other, 1);

    MvcTestResult invoice =
        send(
            invoice()
                .replace(
                    "RFF+AAK:" + document + "'",
                    "RFF+AAK:" + document + "'\nRFF+AAK:" + other + "'")
                .replace("UNT+52+1'", "UNT+53+1'"));

    awaitDelivery(invoice, "DELIVERED");
    // Four attempts for the second advice, and the invoice only after the last one
    assertThat(wms.requestsFor(other)).hasSize(4);
    assertThat(wms.all().indexOf(wms.requestsFor("INV-" + number).getFirst()))
        .isGreaterThan(wms.all().indexOf(wms.requestsFor(other).getLast()));
    assertThat(wms.requestsFor("INV-" + number)).hasSize(1);
  }

  @Test
  void keepsAnInvoiceWhileTheWarehouseThatKnowsTheDeliveriesIsDown() {
    wms.plan("INV-" + number, 503, 503);

    MvcTestResult result = send(invoice());

    // The amounts are right, and that is all the answer says
    assertThat(result).hasStatus(HttpStatus.ACCEPTED);
    awaitDelivery(result, "DELIVERED");
    assertThat(wms.requestsFor("INV-" + number)).hasSize(3);
  }

  @Test
  void parksAnInvoiceForAnUnknownDeliveryUntilItIsKnown() {
    wms.plan("INV-" + number, 409);
    MvcTestResult result = send(invoice());
    awaitDelivery(result, "PARKED");

    assertThat(mvc.post().uri(location(result) + "/retries").exchange())
        .hasStatus(HttpStatus.ACCEPTED);

    awaitDelivery(result, "DELIVERED");
  }

  @Test
  void servesTheContrlAsEdifact() throws UnsupportedEncodingException {
    MvcTestResult result = send(advice());

    MvcTestResult contrl = mvc.get().uri(location(result) + "/contrl").exchange();

    assertThat(contrl).hasStatus(HttpStatus.OK);
    assertThat(contrl.getResponse().getContentType()).startsWith("application/EDIFACT");
    assertThat(contrl.getResponse().getContentAsString()).isEqualTo(text(result, "$.contrl"));
  }

  @Test
  void givesAResentFileTheSameAnswerAndDeliversItOnce() {
    MvcTestResult first = send(advice());
    awaitDelivery(first, "DELIVERED");

    MvcTestResult second = send(advice());
    MvcTestResult withOtherLineBreaks = send(advice().replace("\n", "\r\n"));

    for (MvcTestResult resent : List.of(second, withOtherLineBreaks)) {
      assertThat(resent).hasStatus(HttpStatus.ACCEPTED);
      assertThat(resent).hasHeader(InterchangeController.REPLAYED, "true");
      assertThat(body(resent)).isEqualTo(body(first));
    }
    assertStaysAt(1);
  }

  @Test
  void storesAFileSentSeveralTimesAtOnceOnlyOnce() throws Exception {
    List<Callable<MvcTestResult>> senders = new ArrayList<>();
    for (int i = 0; i < 8; i++) {
      senders.add(() -> send(advice()));
    }
    List<String> answers = new ArrayList<>();
    try (var pool = Executors.newFixedThreadPool(senders.size())) {
      for (Future<MvcTestResult> sent : pool.invokeAll(senders)) {
        assertThat(sent.get()).hasStatus(HttpStatus.ACCEPTED);
        answers.add(body(sent.get()));
      }
    }

    assertThat(answers).hasSize(8).containsOnly(answers.getFirst());
    awaitRequests(document, 1);
    assertStaysAt(1);
  }

  @Test
  void refusesOtherContentUnderAUsedControlReference() {
    send(advice());

    MvcTestResult other = send(advice().replace("QTY+12:480", "QTY+12:500"));

    assertThat(other).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
    assertThat(text(other, "$.problems[0].code")).isEqualTo("CONTROL_REFERENCE_REUSED");
    assertThat(text(other, "$.contrl")).contains("+4+26'"); // refused: duplicate detected
    awaitRequests(document, 1);
    assertStaysAt(1);
  }

  @Test
  void refusesABrokenInterchangeAndTakesTheFixedOneUnderTheSameReference() {
    MvcTestResult broken = send(advice().replace("QTY+12:480", "QTY+12:many"));

    assertThat(broken).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
    assertThat(broken).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
    assertThat(text(broken, "$.problems[0].code")).isEqualTo("INVALID_CHARACTER_DATA");
    assertThat(text(broken, "$.contrl")).contains("UCD+37+2:2'");
    assertThat(show(broken)).bodyJson().extractingPath("$.status").isEqualTo("REFUSED");
    assertThat(show(broken)).bodyJson().extractingPath("$.deliveries").asArray().isEmpty();

    MvcTestResult fixed = send(advice());

    assertThat(fixed).hasStatus(HttpStatus.ACCEPTED);
    awaitDelivery(fixed, "DELIVERED");
    assertStaysAt(1);
  }

  @Test
  void hasNobodyToAcknowledgeIfTheInputIsNotEdifact() {
    MvcTestResult result = send("Hello, this is not a despatch advice.");

    assertThat(result).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
    assertThat(result).bodyJson().doesNotHavePath("$.contrl");
    assertThat(result).doesNotContainHeader("Location");
  }

  @Test
  void neverAnswersAContrlWithAContrl() {
    MvcTestResult accepted = send(advice());

    MvcTestResult echoed = send(text(accepted, "$.contrl"));

    assertThat(echoed).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
    assertThat(text(echoed, "$.contrl")).isNull();
    assertThat(mvc.get().uri(location(echoed) + "/contrl").exchange())
        .hasStatus(HttpStatus.NOT_FOUND);
  }

  @Test
  void keepsTryingWhileTheWarehouseIsDown() {
    wms.plan(document, 503, 503, FakeWms.LOSE_THE_ANSWER);

    MvcTestResult result = send(advice());

    assertThat(result).hasStatus(HttpStatus.ACCEPTED); // the partner doesn't have to care
    List<Request> requests = awaitRequests(document, 4);
    assertThat(requests)
        .extracting(Request::messageId)
        .containsOnly(requests.getFirst().messageId());
    awaitDelivery(result, "DELIVERED");
    assertThat(show(result)).bodyJson().extractingPath("$.deliveries[0].attempts").isEqualTo(4);
    assertThat(show(result)).bodyJson().extractingPath("$.deliveries[0].lastError").isNull();
  }

  @Test
  void parksWhatTheWarehouseRefusesUntilSomeoneRetries() {
    wms.plan(document, 409);
    MvcTestResult result = send(advice());

    awaitDelivery(result, "PARKED");
    assertThat(show(result))
        .bodyJson()
        .extractingPath("$.deliveries[0].lastError")
        .asString()
        .startsWith("HTTP 409");
    assertStaysAt(1);

    assertThat(mvc.post().uri(location(result) + "/retries").exchange())
        .hasStatus(HttpStatus.ACCEPTED)
        .bodyJson()
        .extractingPath("$.deliveries")
        .isEqualTo(1);
    awaitDelivery(result, "DELIVERED");
  }

  @Test
  void holdsAReplacementBackUntilTheOriginalIsDelivered() {
    wms.plan(document, 503, 503, 503);
    send(advice());
    awaitRequests(document, 1);
    MvcTestResult replacement =
        send(
            advice()
                .replace(reference, reference + "R")
                .replace("+" + document + "+9'", "+" + document + "+5'"));
    MvcTestResult unrelated =
        send(advice().replace(reference, reference + "U").replace(document, document + "-OTHER"));

    awaitDelivery(unrelated, "DELIVERED");
    awaitDelivery(replacement, "DELIVERED");
    assertThat(wms.requestsFor(document))
        .extracting(request -> JsonPath.<String>read(request.body(), "$.despatchAdvice.function"))
        .containsExactly("ORIGINAL", "ORIGINAL", "ORIGINAL", "ORIGINAL", "REPLACE");
  }

  @Test
  void refusesTwoInterchangesInOneRequestAndTakesTheFirstOnItsOwn() {
    // A real one, then a test one: before, both counted as a test and nothing was delivered
    String test =
        advice().replace(reference, reference + "T").replace("++DESADV'", "++DESADV++++1'");

    MvcTestResult both = send(advice() + test);

    assertThat(both).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
    assertThat(text(both, "$.problems[0].code")).isEqualTo("MORE_THAN_ONE_INTERCHANGE");
    assertThat(text(both, "$.contrl"))
        .contains("UCI+" + reference + "+9520000000011:14+9520000000028:14+4+18'")
        .doesNotContain(reference + "T");
    assertThat(show(both)).bodyJson().extractingPath("$.test").isEqualTo(false);
    assertThat(show(both)).bodyJson().extractingPath("$.controlReference").isEqualTo(reference);
    assertThat(show(both)).bodyJson().extractingPath("$.deliveries").asArray().isEmpty();

    MvcTestResult first = send(advice());

    assertThat(first).hasStatus(HttpStatus.ACCEPTED);
    awaitDelivery(first, "DELIVERED");
    assertStaysAt(1);
  }

  @Test
  void refusesAQuantityWithAnExponentBeforeItReachesTheWarehouse() {
    // 1E999999 would overflow the warehouse's NUMERIC and be retried for ever
    MvcTestResult result = send(advice().replace("QTY+12:480", "QTY+12:1E999999"));

    assertThat(result).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
    assertThat(text(result, "$.problems[0].code")).isEqualTo("INVALID_NUMBER");
    assertThat(show(result)).bodyJson().extractingPath("$.deliveries").asArray().isEmpty();
  }

  @Test
  void checksATestInterchangeButDoesNotDeliverIt() {
    String test = advice().replace("++DESADV'", "++DESADV++++1'");

    MvcTestResult result = send(test);

    assertThat(result).hasStatus(HttpStatus.ACCEPTED);
    assertThat(result).bodyJson().extractingPath("$.test").isEqualTo(true);
    assertThat(show(result)).bodyJson().extractingPath("$.deliveries").asArray().isEmpty();

    // The real one may use the same reference afterwards
    MvcTestResult real = send(advice());
    assertThat(real).hasStatus(HttpStatus.ACCEPTED);
    awaitDelivery(real, "DELIVERED");
    assertStaysAt(1);
  }

  @Test
  void keepsTheInterchangeAsItCameIn() {
    MvcTestResult result = send(advice());

    byte[] stored =
        jdbc.sql("SELECT content FROM interchanges WHERE id = :id")
            .param("id", UUID.fromString(text(result, "$.id")))
            .query(byte[].class)
            .single();
    assertThat(stored).asString().isEqualTo(advice());
  }

  @Test
  void doesNotKnowAnInterchangeNobodySent() {
    String unknown = "/api/v1/interchanges/" + UUID.randomUUID();

    assertThat(mvc.get().uri(unknown).exchange()).hasStatus(HttpStatus.NOT_FOUND);
    assertThat(mvc.get().uri(unknown + "/contrl").exchange()).hasStatus(HttpStatus.NOT_FOUND);
    assertThat(mvc.post().uri(unknown + "/retries").exchange()).hasStatus(HttpStatus.NOT_FOUND);
  }

  /** The valid sample with this test's own control reference and document number. */
  private String advice() {
    return sample("desadv/two-pallets.edi")
        .replace("DSP0000123", reference)
        .replace("DES-2026-0815", document);
  }

  /** The valid invoice, for this test's own document. */
  private String invoice() {
    return sample("invoic/two-rates.edi")
        .replace("INV0000456", "INV" + number)
        .replace("INV-2026-0456", "INV-" + number)
        .replace("DES-2026-0815", document);
  }

  private MvcTestResult send(String edifact) {
    return mvc.post().uri("/api/v1/interchanges").contentType(EDIFACT).content(edifact).exchange();
  }

  private MvcTestResult show(MvcTestResult sent) {
    return mvc.get().uri(location(sent)).exchange();
  }

  private static String location(MvcTestResult sent) {
    return sent.getResponse().getHeader("Location");
  }

  private List<Request> awaitRequests(String documentNumber, int count) {
    await()
        .atMost(LONG_ENOUGH)
        .untilAsserted(() -> assertThat(wms.requestsFor(documentNumber)).hasSize(count));
    return wms.requestsFor(documentNumber);
  }

  private void awaitDelivery(MvcTestResult sent, String status) {
    await()
        .atMost(LONG_ENOUGH)
        .untilAsserted(() ->
            assertThat(show(sent))
                .bodyJson()
                .extractingPath("$.deliveries[0].status")
                .isEqualTo(status));
  }

  /** The warehouse gets no further request about this test's document for a while. */
  private void assertStaysAt(int requests) {
    await()
        .during(Duration.ofMillis(600)) // a dozen polls, and longer than the longest retry pause
        .atMost(Duration.ofSeconds(5))
        .until(() -> wms.requestsFor(document).size() == requests);
  }

  private static String text(MvcTestResult result, String path) {
    return JsonPath.read(body(result), path);
  }

  private static String body(MvcTestResult result) {
    try {
      return result.getResponse().getContentAsString();
    } catch (UnsupportedEncodingException e) {
      throw new IllegalStateException(e);
    }
  }
}
