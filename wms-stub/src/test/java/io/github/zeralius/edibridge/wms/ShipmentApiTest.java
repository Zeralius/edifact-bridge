package io.github.zeralius.edibridge.wms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.jayway.jsonpath.JsonPath;
import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.springframework.test.json.JsonAssert;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Shipments on their way to a bridge that doesn't always answer. */
@SpringBootTest
@AutoConfigureMockMvc
@Import({Containers.class, ShipmentApiTest.Bridge.class})
class ShipmentApiTest {

  private static final Duration LONG_ENOUGH = Duration.ofSeconds(15);
  private static final AtomicInteger NUMBERS = new AtomicInteger(1000);

  @Autowired MockMvcTester mvc;
  @Autowired FakeBridge bridge;

  // Every test has its own shipment, so they don't see each other
  private final String number = "SHP-" + NUMBERS.incrementAndGet();

  @TestConfiguration(proxyBeanMethods = false)
  static class Bridge {

    @Bean
    FakeBridge fakeBridge() {
      return new FakeBridge();
    }

    @Bean
    DynamicPropertyRegistrar bridgeProperties(FakeBridge bridge) {
      return registry -> {
        registry.add("wms.bridge.url", bridge::url);
        registry.add("wms.bridge.poll-interval", () -> "50ms");
        registry.add("wms.bridge.first-retry-after", () -> "100ms");
        registry.add("wms.bridge.max-retry-after", () -> "400ms");
      };
    }
  }

  @Test
  void reportsAShipmentToTheBridge() {
    // The sample as it is: what the bridge gets must be exactly the contract
    assertThat(ready(sample())).hasStatus(HttpStatus.ACCEPTED);

    awaitStatus("SHP-2026-0042", "REPORTED");
    assertThat(bridge.requestsFor("SHP-2026-0042")).hasSize(1);
    JsonAssert.comparator(JsonCompareMode.STRICT)
        .assertIsMatch(sample(), bridge.requestsFor("SHP-2026-0042").getFirst());
  }

  @Test
  void keepsTryingWhileTheBridgeIsDown() {
    bridge.plan(number, 503, 500, FakeBridge.LOSE_THE_ANSWER);

    assertThat(ready(shipment())).hasStatus(HttpStatus.ACCEPTED); // nobody at the dock has to wait

    awaitStatus(number, "REPORTED");
    assertThat(bridge.requestsFor(number))
        .hasSize(4)
        .containsOnly(bridge.requestsFor(number).get(0));
    assertThat(view(number)).containsEntry("attempts", 4);
  }

  @Test
  void reportsAShipmentOnceHoweverOftenItIsSent() {
    ready(shipment());
    awaitStatus(number, "REPORTED");

    assertThat(ready(shipment())).hasStatus(HttpStatus.OK);

    assertStaysAt(1);
  }

  @Test
  void refusesAnotherShipmentUnderTheSameNumber() {
    ready(shipment());

    assertThat(ready(shipment().replace("412.5", "500")))
        .hasStatus(HttpStatus.CONFLICT)
        .bodyJson()
        .extractingPath("$.detail")
        .asString()
        .contains(number);
    awaitStatus(number, "REPORTED");
    assertStaysAt(1);
  }

  @Test
  void takesARefusedShipmentAgainOnceItIsCorrected() {
    bridge.plan(number, 422);
    ready(shipment().replace("412.5", "412500"));

    awaitStatus(number, "REFUSED");
    assertThat(view(number).get("lastAnswer"))
        .asString()
        .startsWith("HTTP 422")
        .contains("planned");
    assertStaysAt(1);

    assertThat(ready(shipment())).hasStatus(HttpStatus.ACCEPTED);
    awaitStatus(number, "REPORTED");
    assertThat(bridge.requestsFor(number).getLast()).contains("412.5").doesNotContain("412500");
  }

  @Test
  void refusesAShipmentWithoutANumber() {
    assertThat(ready(shipment().replace(number, " "))).hasStatus(HttpStatus.BAD_REQUEST);
  }

  private String shipment() {
    return sample().replace("SHP-2026-0042", number);
  }

  private MvcTestResult ready(String json) {
    return mvc.post()
        .uri("/api/v1/shipments")
        .contentType(MediaType.APPLICATION_JSON)
        .content(json)
        .exchange();
  }

  private Map<String, Object> view(String shipment) {
    try {
      String all = mvc.get().uri("/api/v1/shipments").exchange().getResponse().getContentAsString();
      List<Map<String, Object>> found = JsonPath.read(all, "$[?(@.number == '" + shipment + "')]");
      return found.getFirst();
    } catch (UnsupportedEncodingException e) {
      throw new IllegalStateException(e);
    }
  }

  private void awaitStatus(String shipment, String status) {
    await()
        .atMost(LONG_ENOUGH)
        .untilAsserted(() -> assertThat(view(shipment)).containsEntry("status", status));
  }

  /** The bridge gets no further request about this test's shipment for a while. */
  private void assertStaysAt(int requests) {
    await()
        .during(Duration.ofMillis(600)) // a dozen polls, and longer than the longest retry pause
        .atMost(Duration.ofSeconds(5))
        .until(() -> bridge.requestsFor(number).size() == requests);
  }

  private static String sample() {
    try {
      return Files.readString(Path.of("..", "samples", "wms", "shipment-ready.json"));
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
