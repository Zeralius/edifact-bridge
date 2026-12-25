package io.github.zeralius.edibridge.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.zeralius.crashpoint.CrashEngine;
import io.github.zeralius.crashpoint.CrashScenario;
import io.github.zeralius.crashpoint.junit.CrashTests;
import io.github.zeralius.crashpoint.spring.CrashableSpringApp;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.springframework.boot.restclient.RestClientCustomizer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * "Accepted" is a promise: the warehouse gets the document, and as one document. Here the bridge
 * dies after every step that leaves a trace, starts again, and has to keep it (ADR 0006).
 */
class CrashTest {

  private static final String DELIVERY = "DES-2026-0815";

  private static final CrashEngine ENGINE = new CrashEngine();
  private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");

  private static FakeWms warehouse;
  private static FakeWms yard;

  /** One request to the warehouse, as something that outlasts the bridge. */
  interface Request {
    ClientHttpResponse send() throws IOException;
  }

  @Configuration
  static class EveryRequestIsAnEffect {

    @Bean
    RestClientCustomizer throughTheEngine() {
      return builder ->
          builder.requestInterceptor((request, body, execution) ->
              ENGINE.boundary(Request.class, () -> execution.execute(request, body)).send());
    }
  }

  @BeforeAll
  static void startWhatSurvives() {
    POSTGRES.start();
    warehouse = new FakeWms();
    yard = new FakeWms();
  }

  @AfterAll
  static void stop() {
    warehouse.close();
    yard.close();
    POSTGRES.stop();
  }

  @TestFactory
  Stream<DynamicTest> theWarehouseAnswers() {
    return CrashTests.of(deliveryWith(201, bridge()));
  }

  /** It takes the document and drops the connection, so the bridge has to ask again. */
  @TestFactory
  Stream<DynamicTest> theWarehouseTakesItAndSaysNothing() {
    return CrashTests.of(deliveryWith(FakeWms.LOSE_THE_ANSWER, bridge()));
  }

  /** Each of them has to get it as one document, whatever the other one does. */
  @TestFactory
  Stream<DynamicTest> twoReceiversGetItAndOneSaysNothing() {
    return CrashTests.of(
        deliveryWith(
            FakeWms.LOSE_THE_ANSWER,
            bridge()
                .property("edibridge.receivers.yard.url", yard.url())
                .property("edibridge.receivers.yard.documents", "DESPATCH_ADVICE"),
            yard));
  }

  private static CrashScenario<ConfigurableApplicationContext> deliveryWith(
      int firstAnswer, CrashableSpringApp bridge, FakeWms... others) {
    String edifact = TestSupport.sample("desadv/two-pallets.edi");
    List<FakeWms> receivers = Stream.concat(Stream.of(warehouse), Stream.of(others)).toList();
    Map<FakeWms, Integer> earlierRequests = new HashMap<>();
    return CrashScenario.of(ENGINE, bridge)
        .given(app -> {
          database(app).sql("truncate interchanges cascade").update();
          for (FakeWms receiver : receivers) {
            earlierRequests.put(receiver, receiver.requestsFor(DELIVERY).size());
          }
          warehouse.plan(DELIVERY, firstAnswer);
        })
        .when(app -> {
          app.getBean(Intake.class).receive(edifact);
          deliverDue(app);
        })
        .recover(app -> {
          // The partner may have got no answer and sends the file again
          app.getBean(Intake.class).receive(edifact);
          // In production the relay looks every half second; twice is enough for one lost answer
          for (int pass = 1; pass <= 2; pass++) {
            Thread.sleep(20); // longer than the pause before a retry
            deliverDue(app);
          }
        })
        .then(app -> {
          for (FakeWms receiver : receivers) {
            var requests = receiver.requestsFor(DELIVERY);
            assertThat(requests.subList(earlierRequests.get(receiver), requests.size()))
                .extracting(FakeWms.Request::messageId)
                .as("a receiver sees one document, however often it is sent")
                .isNotEmpty()
                .containsOnly(requests.getLast().messageId());
          }
          assertThat(states(app, "interchanges")).containsExactly("ACCEPTED");
          assertThat(states(app, "outbox_deliveries"))
              .hasSize(receivers.size())
              .containsOnly("DELIVERED");
        })
        .withLostReplies()
        .withCrashesDuringRecovery();
  }

  private static void deliverDue(ConfigurableApplicationContext app) {
    for (var receiver : app.getBean(Receivers.class).all()) {
      app.getBean(DeliveryRelay.class).deliverDue(receiver.name());
    }
  }

  private static CrashableSpringApp bridge() {
    return new CrashableSpringApp(ENGINE, BridgeServiceApplication.class)
        .with(EveryRequestIsAnEffect.class)
        .withoutScheduling()
        .property("server.port", 0)
        .property("spring.datasource.url", POSTGRES.getJdbcUrl())
        .property("spring.datasource.username", POSTGRES.getUsername())
        .property("spring.datasource.password", POSTGRES.getPassword())
        .property("edibridge.wms.url", warehouse.url())
        .property("edibridge.wms.first-retry-after", "1ms")
        .property("edibridge.wms.max-retry-after", "1ms");
  }

  private static List<String> states(ConfigurableApplicationContext app, String table) {
    return database(app).sql("select status from " + table).query(String.class).list();
  }

  private static JdbcClient database(ConfigurableApplicationContext app) {
    return app.getBean(JdbcClient.class);
  }
}
