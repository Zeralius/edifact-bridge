package io.github.zeralius.edibridge.wms;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Invoices at the warehouse. {@code samples/wms/invoice-notice.json} is the contract, and it is
 * about the delivery in {@code delivery-notice.json}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(Containers.class)
class InvoiceApiTest {

  @Autowired MockMvcTester mvc;
  @Autowired JdbcClient jdbc;

  @BeforeEach
  void emptyWarehouse() {
    jdbc.sql("TRUNCATE expected_deliveries, invoices, processed_messages CASCADE").update();
  }

  @Test
  void takesAnInvoiceForAKnownDelivery() {
    announce(sample("delivery-notice.json"));

    assertThat(deliver(invoice())).hasStatus(HttpStatus.CREATED);

    assertThat(invoices())
        .bodyJson()
        .isStrictlyEqualTo(
            """
            [
              {
                "number": "INV-2026-0456",
                "supplierId": "9520000000011",
                "invoiceDate": "2026-12-16",
                "dueDate": "2027-01-15",
                "currency": "EUR",
                "total": 1694.72,
                "deliveryNumbers": ["DES-2026-0815"]
              }
            ]
            """);
  }

  @Test
  void refusesAnInvoiceForAnUnknownDeliveryUntilItIsAnnounced() {
    UUID message = UUID.randomUUID();

    assertThat(deliver(message, invoice()))
        .hasStatus(HttpStatus.CONFLICT)
        .bodyJson()
        .extractingPath("$.detail")
        .asString()
        .endsWith("not known or were cancelled: DES-2026-0815");
    assertThat(invoices()).bodyJson().extractingPath("$").asArray().isEmpty();

    // The same message must get through once the delivery is there
    announce(sample("delivery-notice.json"));
    assertThat(deliver(message, invoice())).hasStatus(HttpStatus.CREATED);
  }

  @Test
  void needsEveryDeliveryOfTheInvoice() {
    announce(sample("delivery-notice.json"));

    assertThat(
            deliver(invoice().replace("\"DES-2026-0815\"", "\"DES-2026-0815\", \"DES-2026-0816\"")))
        .hasStatus(HttpStatus.CONFLICT)
        .bodyJson()
        .extractingPath("$.detail")
        .asString()
        .endsWith(": DES-2026-0816");
  }

  @Test
  void refusesAnInvoiceForACancelledDelivery() {
    announce(sample("delivery-notice.json"));
    announce(sample("delivery-notice.json").replace("ORIGINAL", "CANCEL"));

    assertThat(deliver(invoice())).hasStatus(HttpStatus.CONFLICT);
  }

  @Test
  void refusesAnInvoiceForAnotherSuppliersDelivery() {
    announce(sample("delivery-notice.json"));

    assertThat(deliver(invoice().replace("9520000000011", "9520000000059")))
        .hasStatus(HttpStatus.CONFLICT);
  }

  @Test
  void processesARepeatedMessageOnce() {
    announce(sample("delivery-notice.json"));
    UUID message = UUID.randomUUID();

    assertThat(deliver(message, invoice())).hasStatus(HttpStatus.CREATED);
    assertThat(deliver(message, invoice())).hasStatus(HttpStatus.OK);

    assertThat(invoices()).bodyJson().extractingPath("$.length()").isEqualTo(1);
  }

  @Test
  void refusesASecondInvoiceWithTheSameNumber() {
    announce(sample("delivery-notice.json"));
    deliver(invoice());

    assertThat(deliver(invoice().replace("1694.72", "2694.72")))
        .hasStatus(HttpStatus.CONFLICT)
        .bodyJson()
        .extractingPath("$.detail")
        .asString()
        .endsWith("is already known");
  }

  @Test
  void refusesAnInvoiceAboutNoDelivery() {
    assertThat(deliver(invoice().replace("\"DES-2026-0815\"", "")))
        .hasStatus(HttpStatus.BAD_REQUEST);
  }

  private void announce(String notice) {
    assertThat(post("/api/v1/expected-deliveries", UUID.randomUUID(), notice))
        .hasStatus(HttpStatus.CREATED);
  }

  private MvcTestResult deliver(String json) {
    return deliver(UUID.randomUUID(), json);
  }

  private MvcTestResult deliver(UUID messageId, String json) {
    return post("/api/v1/invoices", messageId, json);
  }

  private MvcTestResult post(String uri, UUID messageId, String json) {
    return mvc.post()
        .uri(uri)
        .header("Idempotency-Key", messageId)
        .contentType(MediaType.APPLICATION_JSON)
        .content(json)
        .exchange();
  }

  private MvcTestResult invoices() {
    return mvc.get().uri("/api/v1/invoices").exchange();
  }

  private static String invoice() {
    return sample("invoice-notice.json");
  }

  private static String sample(String name) {
    try {
      return Files.readString(Path.of("..", "samples", "wms", name));
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
