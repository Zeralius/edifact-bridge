package io.github.zeralius.edibridge.service;

import static io.github.zeralius.edibridge.service.TestSupport.sample;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;

import com.jayway.jsonpath.JsonPath;
import io.github.zeralius.edibridge.iftmin.InvalidOutputException;
import io.github.zeralius.edibridge.iftmin.TransportInstructionWriter;
import java.io.UnsupportedEncodingException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * A shipment's way through the bridge: the warehouse reports it, the carrier fetches the IFTMIN.
 * {@code samples/wms/shipment-ready.json} is the contract: the tests of the WMS stub check that it
 * sends exactly this.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestSupport.Infrastructure.class)
class ShipmentApiTest {

  private static final String CARRIER = "9520000000042";
  private static final String OTHER_CARRIER = "9520000000059";
  private static final AtomicInteger NUMBERS = new AtomicInteger(1000);

  @Autowired MockMvcTester mvc;
  @Autowired JdbcClient jdbc;
  @MockitoSpyBean TransportInstructionWriter writer;

  private final String number = "SHP-" + NUMBERS.incrementAndGet();

  @BeforeEach
  void emptyMailboxes() {
    jdbc.sql("DELETE FROM carrier_messages").update();
  }

  @Test
  void writesTheInstructionForTheCarrier() {
    MvcTestResult reported = report(sample("wms/shipment-ready.json"));

    assertThat(reported).hasStatus(HttpStatus.CREATED);
    assertThat(reported).doesNotContainHeader(InterchangeController.REPLAYED);
    String reference = text(reported, "$.controlReference");
    assertThat(location(reported))
        .isEqualTo("/api/v1/carriers/" + CARRIER + "/messages/" + reference);

    MvcTestResult fetched = mvc.get().uri(location(reported)).exchange();
    assertThat(fetched).hasStatus(HttpStatus.OK);
    assertThat(fetched.getResponse().getContentType())
        .isEqualTo("application/EDIFACT;charset=ISO-8859-1");
    assertThat(fetched)
        .hasHeader("Content-Disposition", "attachment; filename=\"" + reference + ".edi\"");
    String edifact = new String(fetched.getResponse().getContentAsByteArray(), ISO_8859_1);
    assertThat(withoutTimeOfWriting(edifact))
        .isEqualTo(
            withoutTimeOfWriting(sample("iftmin/two-pallets.edi"))
                .replace("IFT0000001", reference));
  }

  @Test
  void givesARepeatedShipmentTheSameMessage() {
    MvcTestResult first = report(shipment());

    MvcTestResult second = report(shipment());
    MvcTestResult inOtherSpelling =
        report(shipment().replace("412.5", "412.500").replaceAll("\\s*\n\\s*", " "));

    for (MvcTestResult repeated : List.of(second, inOtherSpelling)) {
      assertThat(repeated).hasStatus(HttpStatus.CREATED);
      assertThat(repeated).hasHeader(InterchangeController.REPLAYED, "true");
      assertThat(body(repeated)).isEqualTo(body(first));
    }
    assertThat(waiting(CARRIER)).hasSize(1);
  }

  @Test
  void writesOneMessageForAShipmentReportedSeveralTimesAtOnce() throws Exception {
    List<Callable<MvcTestResult>> reports = new ArrayList<>();
    for (int i = 0; i < 8; i++) {
      reports.add(() -> report(shipment()));
    }
    List<String> answers = new ArrayList<>();
    try (var pool = Executors.newFixedThreadPool(reports.size())) {
      for (Future<MvcTestResult> reported : pool.invokeAll(reports)) {
        assertThat(reported.get()).hasStatus(HttpStatus.CREATED);
        answers.add(body(reported.get()));
      }
    }

    assertThat(answers).hasSize(8).containsOnly(answers.getFirst());
    assertThat(waiting(CARRIER)).hasSize(1);
  }

  @Test
  void refusesAnotherShipmentUnderAUsedNumber() {
    MvcTestResult first = report(shipment());

    MvcTestResult other = report(shipment().replace("412.5", "500"));

    assertThat(other).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
    assertThat(JsonPath.<List<String>>read(body(other), "$.problems[*].code"))
        .containsExactly("SHIPMENT_NUMBER_REUSED");
    assertThat(text(other, "$.problems[0].detail"))
        .contains(number, text(first, "$.controlReference"));
    assertThat(waiting(CARRIER)).hasSize(1);
  }

  @Test
  void refusesABrokenShipmentWithEveryProblemAndTakesTheFixedOne() {
    MvcTestResult broken =
        report(
            shipment()
                .replace("395200000000000043", "395200000000000044")
                .replace("412.5", "412500")
                .replace("Beispielhausen", "Łódź"));

    assertThat(broken).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
    assertThat(broken).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
    assertThat(JsonPath.<List<String>>read(body(broken), "$.problems[*].field"))
        .containsExactly("delivery.city", "pallets[0].sscc", "pallets[0].grossWeightKg");
    assertThat(waiting(CARRIER)).isEmpty();

    assertThat(report(shipment())).hasStatus(HttpStatus.CREATED);
  }

  @Test
  void refusesANumberTheDatabaseCouldNotEvenLookUp() {
    MvcTestResult result = report(shipment().replace(number, "SHP\\u0000"));

    // PostgreSQL has no NUL in text. A 500 would make the warehouse try for ever
    assertThat(result).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
    assertThat(text(result, "$.problems[0].code")).isEqualTo("UNSUPPORTED_CHARACTER");
  }

  @Test
  void refusesWhatIsNotJson() {
    assertThat(report("{ \"number\": ")).hasStatus(HttpStatus.BAD_REQUEST);
  }

  @Test
  void storesNothingIfItsOwnCheckFails() {
    doThrow(mock(InvalidOutputException.class)).when(writer).write(any(), any(), any());

    MvcTestResult failed = report(shipment());

    // Not 422: nothing is wrong with the shipment, and the warehouse shall try it again
    assertThat(failed).hasStatus(HttpStatus.INTERNAL_SERVER_ERROR);
    assertThat(waiting(CARRIER)).isEmpty();

    reset(writer);
    assertThat(report(shipment())).hasStatus(HttpStatus.CREATED);
  }

  @Test
  void neverUsesAControlReferenceTwice() {
    String first = text(report(shipment()), "$.controlReference");
    doThrow(mock(InvalidOutputException.class)).when(writer).write(any(), any(), any());
    report(shipment().replace(number, number + "-FAILED"));
    reset(writer);

    String next = text(report(shipment().replace(number, number + "-NEXT")), "$.controlReference");

    // The one in between was given to the message that failed. It leaves a gap.
    assertThat(number(next)).isEqualTo(number(first) + 2);
  }

  @Test
  void keepsAMessageInTheMailboxUntilTheCarrierConfirmsIt() {
    MvcTestResult first = report(shipment());
    MvcTestResult second = report(shipment().replace(number, number + "-B"));
    String firstReference = text(first, "$.controlReference");
    String secondReference = text(second, "$.controlReference");

    assertThat(mvc.get().uri(location(first)).exchange()).hasStatus(HttpStatus.OK);
    assertThat(waiting(CARRIER)).containsExactly(firstReference, secondReference);

    assertThat(confirm(location(first))).hasStatus(HttpStatus.NO_CONTENT);
    assertThat(waiting(CARRIER)).containsExactly(secondReference);

    // The carrier may have missed the answer: confirming and fetching again both still work
    assertThat(confirm(location(first))).hasStatus(HttpStatus.NO_CONTENT);
    assertThat(mvc.get().uri(location(first)).exchange()).hasStatus(HttpStatus.OK);
  }

  @Test
  void showsACarrierOnlyItsOwnMessages() {
    MvcTestResult reported = report(shipment());
    String elsewhere = location(reported).replace(CARRIER, OTHER_CARRIER);

    assertThat(waiting(OTHER_CARRIER)).isEmpty();
    assertThat(mvc.get().uri(elsewhere).exchange()).hasStatus(HttpStatus.NOT_FOUND);
    assertThat(confirm(elsewhere)).hasStatus(HttpStatus.NOT_FOUND);
    assertThat(waiting(CARRIER)).hasSize(1);
  }

  /** The sample with this test's own shipment number. */
  private String shipment() {
    return sample("wms/shipment-ready.json").replace("SHP-2026-0042", number);
  }

  private MvcTestResult report(String json) {
    return mvc.post()
        .uri("/api/v1/shipments")
        .contentType(MediaType.APPLICATION_JSON)
        .content(json)
        .exchange();
  }

  private MvcTestResult confirm(String message) {
    return mvc.put().uri(message + "/confirmation").exchange();
  }

  private List<String> waiting(String carrier) {
    return JsonPath.read(
        body(mvc.get().uri("/api/v1/carriers/{gln}/messages", carrier).exchange()),
        "$[*].controlReference");
  }

  private static String withoutTimeOfWriting(String edifact) {
    return edifact
        .replace("\n", "")
        .replaceFirst("\\+\\d{6}:\\d{4}\\+", "+TIME+")
        .replaceFirst("DTM\\+137:\\d{12}:203", "DTM+137:TIME:203");
  }

  private static int number(String controlReference) {
    return Integer.parseInt(controlReference.replace("IFT", ""));
  }

  private static String location(MvcTestResult result) {
    return result.getResponse().getHeader("Location");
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
