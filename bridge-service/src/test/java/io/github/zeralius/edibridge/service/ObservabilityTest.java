package io.github.zeralius.edibridge.service;

import static io.github.zeralius.edibridge.service.TestSupport.sample;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import io.github.zeralius.edibridge.InboundConverter;
import io.github.zeralius.edibridge.edifact.Interchange;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.UnsupportedEncodingException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** What an operator sees: the metrics, and which interchange a log line is about. */
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureMetrics
@Import(TestSupport.Infrastructure.class)
class ObservabilityTest {

  private static final String ADVICE = sample("desadv/two-pallets.edi");

  @Autowired MockMvcTester mvc;
  @Autowired FakeWms wms;
  @Autowired JdbcClient jdbc;
  @Autowired Receivers receivers;
  @Autowired MeterRegistry registry;

  @Test
  void countsInterchangesByPartnerTypeAndOutcome() throws UnsupportedEncodingException {
    String mine = ADVICE.replace("9520000000011", "9520000000066").replace("DES-2026", "DES-A");
    send(mine, HttpStatus.ACCEPTED);
    send(mine, HttpStatus.ACCEPTED);
    send(
        mine.replace("DSP0000123", "DSP1").replace("CNT+2:3", "CNT+2:4"),
        HttpStatus.UNPROCESSABLE_CONTENT);
    // A test may go wrong without anyone being alarmed
    send(
        mine.replace("++DESADV'", "++DESADV++++1'").replace("CNT+2:3", "CNT+2:4"),
        HttpStatus.UNPROCESSABLE_CONTENT);
    send(
        sample("orders-not-supported.edi").replace("9520000000035", "9520000000066"),
        HttpStatus.UNPROCESSABLE_CONTENT);
    send("Hello", HttpStatus.UNPROCESSABLE_CONTENT);

    assertThat(scrape())
        .contains(
            interchanges("9520000000066", "DESADV", "accepted"),
            interchanges("9520000000066", "DESADV", "repeated"),
            interchanges("9520000000066", "DESADV", "refused"),
            interchanges("unknown", "unknown", "refused"))
        .anyMatch(line -> line.contains("type=\"other\""));
  }

  @Test
  void doesNotMakeATimeSeriesForEverySenderSomebodyMakesUp() {
    var own = new SimpleMeterRegistry();
    var metrics = new BridgeMetrics(own, jdbc, receivers);
    Interchange interchange = new InboundConverter().convert(ADVICE).interchange().orElseThrow();
    for (int i = 0; i < BridgeMetrics.MAX_PARTNERS + 20; i++) {
      metrics.count(from("MADE-UP-" + i, interchange), BridgeMetrics.Outcome.REFUSED);
    }

    var counters = own.find("edibridge.interchanges").counters();
    assertThat(counters).hasSize(BridgeMetrics.MAX_PARTNERS + 1);
    assertThat(own.get("edibridge.interchanges").tag("partner", "other").counter().count())
        .isEqualTo(20);
  }

  private static Interchange from(String sender, Interchange other) {
    return new Interchange(
        other.syntax(),
        new Interchange.Party(sender, "14"),
        other.recipient(),
        other.preparedAt(),
        other.controlReference(),
        other.test(),
        other.messages());
  }

  @Test
  void showsWhatWaitsAndWhatNeedsAPerson() {
    double parked = gauge("edibridge.deliveries.parked");
    wms.plan("DES-PARKED", 409);
    send(
        ADVICE.replace("DSP0000123", "DSP2").replace("DES-2026-0815", "DES-PARKED"),
        HttpStatus.ACCEPTED);
    await()
        .untilAsserted(
            () -> assertThat(gauge("edibridge.deliveries.parked")).isEqualTo(parked + 1));

    assertThat(gauge("edibridge.carrier.messages.waiting.age")).isZero();
    assertThat(
            mvc.post()
                .uri("/api/v1/shipments")
                .contentType(MediaType.APPLICATION_JSON)
                .content(sample("wms/shipment-ready.json"))
                .exchange())
        .hasStatus(HttpStatus.CREATED);
    jdbc.sql("UPDATE carrier_messages SET created_at = now() - INTERVAL '2 hours'").update();
    assertThat(gauge("edibridge.carrier.messages.waiting.age")).isBetween(7200.0, 7300.0);

    jdbc.sql("UPDATE carrier_messages SET confirmed_at = now()").update();
    assertThat(gauge("edibridge.carrier.messages.waiting.age")).isZero();
  }

  @Test
  void logsTheInterchangeAsAFieldFromReceiptToDelivery() {
    var lines = new CopyOnWriteArrayList<ILoggingEvent>();
    var appender =
        new AppenderBase<ILoggingEvent>() {
          @Override
          protected void append(ILoggingEvent line) {
            line.prepareForDeferredProcessing(); // keeps the fields as they are now
            lines.add(line);
          }
        };
    var logger = (Logger) LoggerFactory.getLogger("io.github.zeralius.edibridge");
    appender.start();
    logger.addAppender(appender);
    try {
      send(
          ADVICE.replace("DSP0000123", "DSP3").replace("DES-2026-0815", "DES-LOGGED"),
          HttpStatus.ACCEPTED);

      var fields = Map.of("partner", "9520000000011", "interchange", "DSP3");
      await()
          .untilAsserted(() ->
              assertThat(lines)
                  .filteredOn(line -> line.getMDCPropertyMap().equals(fields))
                  .extracting(ILoggingEvent::getFormattedMessage)
                  .containsExactlyInAnyOrder(
                      "Interchange DSP3 from 9520000000011: accepted",
                      "Delivered DES-LOGGED to wms"));
    } finally {
      logger.detachAppender(appender);
    }
  }

  private void send(String edifact, HttpStatus expected) {
    assertThat(
            mvc.post()
                .uri("/api/v1/interchanges")
                .contentType(MediaType.parseMediaType("application/EDIFACT"))
                .content(edifact)
                .exchange())
        .hasStatus(expected);
  }

  private double gauge(String name) {
    return registry.get(name).gauge().value();
  }

  private List<String> scrape() throws UnsupportedEncodingException {
    var result = mvc.get().uri("/actuator/prometheus").exchange();
    assertThat(result).hasStatus(HttpStatus.OK);
    return result.getResponse().getContentAsString().lines().toList();
  }

  private static String interchanges(String partner, String type, String outcome) {
    return "edibridge_interchanges_total{outcome=\"%s\",partner=\"%s\",type=\"%s\"} 1.0"
        .formatted(outcome, partner, type);
  }
}
