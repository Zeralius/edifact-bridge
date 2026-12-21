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
 * The warehouse as the bridge and goods receipt see it. {@code samples/wms/delivery-notice.json} is
 * the contract: the bridge's tests check that it sends exactly this.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(Containers.class)
class DeliveryApiTest {

  private static final String FIRST_PALLET = "395200000000000012";
  private static final String SECOND_PALLET = "395200000000000029";

  @Autowired MockMvcTester mvc;
  @Autowired JdbcClient jdbc;

  @BeforeEach
  void emptyWarehouse() {
    jdbc.sql("TRUNCATE expected_deliveries, processed_messages CASCADE").update();
  }

  @Test
  void showsWhatShouldBeOnAScannedPallet() {
    assertThat(announce(notice())).hasStatus(HttpStatus.CREATED);

    assertThat(scan(FIRST_PALLET))
        .hasStatus(HttpStatus.OK)
        .bodyJson()
        .isStrictlyEqualTo(
            """
            {
              "sscc": "395200000000000012",
              "packageType": "201",
              "deliveryNumber": "DES-2026-0815",
              "supplierId": "9520000000011",
              "supplierName": "Musterwerk Lebensmittel GmbH",
              "status": "EXPECTED",
              "estimatedDelivery": "2026-12-15",
              "lines": [
                {
                  "lineNumber": 1, "gtin": "9521234000105", "description": "Haferflocken 500 g",
                  "quantity": 480, "unit": "PCE", "batchNumber": "B26-117",
                  "bestBefore": "2027-06-30", "orderNumber": "PO-77812"
                },
                {
                  "lineNumber": 2, "gtin": "9521234000204",
                  "description": "Dinkelmehl Type 630 1 kg",
                  "quantity": 240, "unit": "PCE", "batchNumber": "",
                  "bestBefore": "", "orderNumber": "PO-77812"
                }
              ],
              "sharesLinesWith": []
            }
            """);
  }

  @Test
  void listsTheDelivery() {
    announce(notice());

    var list = assertThat(mvc.get().uri("/api/v1/expected-deliveries").exchange()).bodyJson();
    list.extractingPath("$.length()").isEqualTo(1);
    list.extractingPath("$[0].number").isEqualTo("DES-2026-0815");
    list.extractingPath("$[0].ssccs").isEqualTo(2);
    list.extractingPath("$[0].lines").isEqualTo(3);
  }

  @Test
  void processesARepeatedMessageOnce() {
    UUID message = UUID.randomUUID();

    assertThat(announce(message, notice())).hasStatus(HttpStatus.CREATED);
    assertThat(announce(message, notice())).hasStatus(HttpStatus.OK);

    assertThat(count("expected_deliveries")).isEqualTo(1);
    assertThat(count("delivery_lines")).isEqualTo(3);
  }

  @Test
  void refusesASecondDeliveryWithTheSameNumber() {
    announce(notice());
    UUID second = UUID.randomUUID();

    assertThat(announce(second, notice()))
        .hasStatus(HttpStatus.CONFLICT)
        .bodyJson()
        .extractingPath("$.detail")
        .asString()
        .contains("DES-2026-0815", "already known");
    // The refused message must not count as processed
    assertThat(announce(second, notice())).hasStatus(HttpStatus.CONFLICT);
  }

  @Test
  void replacesADelivery() {
    announce(notice());

    String replacement = notice().replace("ORIGINAL", "REPLACE").replace("480", "400");
    assertThat(announce(replacement)).hasStatus(HttpStatus.CREATED);

    assertThat(scan(FIRST_PALLET)).bodyJson().extractingPath("$.lines[0].quantity").isEqualTo(400);
    assertThat(count("expected_deliveries")).isEqualTo(1);
  }

  @Test
  void cancelsADelivery() {
    announce(notice());

    String cancellation = notice().replace("ORIGINAL", "CANCEL");
    assertThat(announce(cancellation)).hasStatus(HttpStatus.CREATED);

    assertThat(scan(FIRST_PALLET)).bodyJson().extractingPath("$.status").isEqualTo("CANCELLED");
  }

  @Test
  void refusesToCancelWhatItDoesNotKnow() {
    assertThat(announce(notice().replace("ORIGINAL", "CANCEL"))).hasStatus(HttpStatus.CONFLICT);
  }

  @Test
  void findsWhatIsPackedInCartonsOnAPallet() {
    // The second pallet's lines move to a carton level below it
    String nested =
        notice()
            .replace(
                "\"id\": \"3\",\n        \"parentId\": \"1\"",
                "\"id\": \"3\",\n        \"parentId\": \"2\"");
    assertThat(nested).isNotEqualTo(notice());
    announce(nested);

    assertThat(scan(FIRST_PALLET)).bodyJson().extractingPath("$.lines.length()").isEqualTo(3);
    assertThat(scan(SECOND_PALLET)).bodyJson().extractingPath("$.lines.length()").isEqualTo(1);
  }

  @Test
  void saysWhichPalletsShareTheirLines() {
    announce(
        notice()
            .replace(
                "\"" + FIRST_PALLET + "\"", "\"" + FIRST_PALLET + "\", \"395200000000000036\""));

    assertThat(scan(FIRST_PALLET))
        .bodyJson()
        .extractingPath("$.sharesLinesWith")
        .asArray()
        .containsExactly("395200000000000036");
  }

  @Test
  void doesNotKnowALabelNobodyAnnounced() {
    assertThat(scan("395200000000000999")).hasStatus(HttpStatus.NOT_FOUND);
  }

  @Test
  void refusesANoticeWithoutANumber() {
    assertThat(announce(notice().replace("DES-2026-0815", ""))).hasStatus(HttpStatus.BAD_REQUEST);
  }

  private MvcTestResult announce(String json) {
    return announce(UUID.randomUUID(), json);
  }

  private MvcTestResult announce(UUID messageId, String json) {
    return mvc.post()
        .uri("/api/v1/expected-deliveries")
        .header("Idempotency-Key", messageId)
        .contentType(MediaType.APPLICATION_JSON)
        .content(json)
        .exchange();
  }

  private MvcTestResult scan(String sscc) {
    return mvc.get().uri("/api/v1/handling-units/{sscc}", sscc).exchange();
  }

  private int count(String table) {
    return jdbc.sql("SELECT count(*) FROM " + table).query(Integer.class).single();
  }

  private static String notice() {
    try {
      return Files.readString(Path.of("..", "samples", "wms", "delivery-notice.json"));
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
