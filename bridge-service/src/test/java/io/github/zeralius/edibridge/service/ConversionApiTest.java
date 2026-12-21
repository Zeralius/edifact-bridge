package io.github.zeralius.edibridge.service;

import static io.github.zeralius.edibridge.service.TestSupport.sample;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@SpringBootTest(properties = "edibridge.max-interchange-size=64KB")
@AutoConfigureMockMvc
@Import(TestSupport.Infrastructure.class)
class ConversionApiTest {

  private static final MediaType EDIFACT = MediaType.parseMediaType("application/EDIFACT");

  @Autowired MockMvcTester mvc;

  @Test
  void convertsADespatchAdviceToJson() {
    var result = convert(sample("desadv/two-pallets.edi"));

    assertThat(result).hasStatus(HttpStatus.OK);
    assertThat(result)
        .bodyJson()
        .isStrictlyEqualTo(new ClassPathResource("expected/two-pallets.json"));
  }

  @Test
  void refusesBrokenContentWithEveryProblem() {
    var result = convert(sample("desadv/broken-content.edi"));

    assertThat(result).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
    assertThat(result).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
    var body = assertThat(result).bodyJson();
    body.extractingPath("$.title").isEqualTo("Interchange not accepted");
    body.extractingPath("$.detail").isEqualTo("The interchange has 9 problems.");
    body.extractingPath("$.problems[*].code")
        .asArray()
        .contains("INVALID_GTIN", "DUPLICATE_SSCC", "LINE_COUNT_MISMATCH");
    body.extractingPath("$.problems[?(@.code == 'INVALID_GTIN')].segmentPosition")
        .asArray()
        .containsExactly(14);
  }

  @Test
  void refusesAnInvoiceThatDoesNotAddUp() {
    var result = convert(sample("invoic/broken-amounts.edi"));

    assertThat(result).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
    assertThat(result)
        .bodyJson()
        .extractingPath("$.problems[?(@.code == 'LINE_AMOUNT_MISMATCH')].detail")
        .asArray()
        .containsExactly("Line 1: 480 x 7.9 per 10 comes to 379.20, but the message says 397.20");
  }

  @Test
  void refusesSomethingThatIsNotEdifact() {
    var result = convert("Hello, this is not a despatch advice.");

    assertThat(result).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
    assertThat(result).bodyJson().extractingPath("$.problems[0].code").isEqualTo("NOT_EDIFACT");
  }

  @Test
  void acceptsPlainTextToo() {
    var result =
        mvc.post()
            .uri("/api/v1/conversions")
            .contentType(MediaType.TEXT_PLAIN)
            .content(sample("desadv/two-pallets.edi"))
            .exchange();

    assertThat(result).hasStatus(HttpStatus.OK);
  }

  @Test
  void readsLatin1WhenTheCharsetSaysSo() {
    String withUmlaut =
        sample("desadv/two-pallets.edi").replace("Sonnenblumenoel 1 l", "Sonnenblumenöl 1 l");

    var result =
        mvc.post()
            .uri("/api/v1/conversions")
            .contentType(MediaType.parseMediaType("application/EDIFACT;charset=ISO-8859-1"))
            .content(withUmlaut.getBytes(StandardCharsets.ISO_8859_1))
            .exchange();

    assertThat(result).hasStatus(HttpStatus.OK);
    assertThat(result)
        .bodyJson()
        .extractingPath("$.despatchAdvices[0].packingLevels[2].lines[0].description")
        .isEqualTo("Sonnenblumenöl 1 l");
  }

  @Test
  void validationAlwaysAnswers200() {
    var valid =
        mvc.post()
            .uri("/api/v1/validations")
            .contentType(EDIFACT)
            .content(sample("desadv/two-pallets.edi"))
            .exchange();
    var invalid =
        mvc.post()
            .uri("/api/v1/validations")
            .contentType(EDIFACT)
            .content(sample("desadv/broken-structure.edi"))
            .exchange();

    assertThat(valid).hasStatus(HttpStatus.OK).bodyJson().extractingPath("$.valid").isEqualTo(true);
    assertThat(invalid).hasStatus(HttpStatus.OK);
    assertThat(invalid).bodyJson().extractingPath("$.valid").isEqualTo(false);
    assertThat(invalid)
        .bodyJson()
        .extractingPath("$.problems[*].code")
        .asArray()
        .contains("UNEXPECTED_SEGMENT", "SEGMENT_NOT_IN_PROPER_SEQUENCE");
  }

  @Test
  void theDocumentedExamplesAreValid() {
    assertThat(convert(Examples.DESADV)).hasStatus(HttpStatus.OK);
    assertThat(convert(Examples.INVOIC)).hasStatus(HttpStatus.OK);
  }

  @Test
  void refusesJson() {
    var result =
        mvc.post()
            .uri("/api/v1/conversions")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{}")
            .exchange();

    assertThat(result).hasStatus(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
  }

  @Test
  void refusesAnInterchangeOverTheSizeLimit() {
    var result = convert("UNB+" + "X".repeat(70_000));

    assertThat(result).hasStatus(HttpStatus.CONTENT_TOO_LARGE);
    assertThat(result).bodyJson().extractingPath("$.title").isEqualTo("Interchange too large");
  }

  @Test
  void describesItsApi() {
    var result = mvc.get().uri("/v3/api-docs").exchange();

    assertThat(result).hasStatus(HttpStatus.OK);
    assertThat(result)
        .bodyJson()
        .extractingPath("$.paths")
        .asMap()
        .containsKeys("/api/v1/interchanges", "/api/v1/conversions", "/api/v1/validations");
  }

  @Test
  void reportsItsHealth() {
    assertThat(mvc.get().uri("/actuator/health").exchange())
        .hasStatus(HttpStatus.OK)
        .bodyJson()
        .extractingPath("$.status")
        .isEqualTo("UP");
  }

  private MvcTestResult convert(String edifact) {
    return mvc.post().uri("/api/v1/conversions").contentType(EDIFACT).content(edifact).exchange();
  }
}
