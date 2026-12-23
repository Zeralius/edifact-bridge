package io.github.zeralius.edibridge.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.zeralius.crashpoint.CrashEngine;
import io.github.zeralius.crashpoint.CrashScenario;
import io.github.zeralius.crashpoint.junit.CrashTests;
import io.github.zeralius.crashpoint.spring.CrashableSpringApp;
import java.io.IOException;
import java.util.List;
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
  }

  @AfterAll
  static void stop() {
    warehouse.close();
    POSTGRES.stop();
  }

  @TestFactory
  Stream<DynamicTest> theWarehouseAnswers() {
    return CrashTests.of(deliveryWith(201));
  }

  /** It takes the document and drops the connection, so the bridge has to ask again. */
  @TestFactory
  Stream<DynamicTest> theWarehouseTakesItAndSaysNothing() {
    return CrashTests.of(deliveryWith(FakeWms.LOSE_THE_ANSWER));
  }

  private static CrashScenario<ConfigurableApplicationContext> deliveryWith(int firstAnswer) {
    String edifact = TestSupport.sample("desadv/two-pallets.edi");
    int[] earlierRequests = {0};
    return CrashScenario.of(ENGINE, bridge())
        .given(app -> {
          database(app).sql("truncate interchanges cascade").update();
          earlierRequests[0] = warehouse.requestsFor(DELIVERY).size();
          warehouse.plan(DELIVERY, firstAnswer);
        })
        .when(app -> {
          app.getBean(Intake.class).receive(edifact);
          app.getBean(DeliveryRelay.class).deliverDue();
        })
        .recover(app -> {
          // The partner may have got no answer and sends the file again
          app.getBean(Intake.class).receive(edifact);
          // In production the relay looks every half second; twice is enough for one lost answer
          for (int pass = 1; pass <= 2; pass++) {
            Thread.sleep(20); // longer than the pause before a retry
            app.getBean(DeliveryRelay.class).deliverDue();
          }
        })
        .then(app -> {
          var requests = warehouse.requestsFor(DELIVERY);
          assertThat(requests.subList(earlierRequests[0], requests.size()))
              .extracting(FakeWms.Request::messageId)
              .as("the warehouse sees one document, however often it is sent")
              .isNotEmpty()
              .containsOnly(requests.getLast().messageId());
          assertThat(states(app, "interchanges")).containsExactly("ACCEPTED");
          assertThat(states(app, "outbox_deliveries")).containsExactly("DELIVERED");
        })
        .withLostReplies()
        .withCrashesDuringRecovery();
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
