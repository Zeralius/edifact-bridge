package io.github.zeralius.edibridge.service;

import io.github.zeralius.edibridge.InboundConverter;
import io.github.zeralius.edibridge.InboundConverter.Conversion;
import io.github.zeralius.edibridge.edifact.Problem;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * EDIFACT in, JSON out, and nothing else happens: nothing is stored and nothing goes to the
 * warehouse (that is {@link InterchangeController}). The request body is the interchange as text
 * ({@code application/EDIFACT} or {@code text/plain}; say the character set if it isn't UTF-8, e.g.
 * {@code charset=ISO-8859-1} for UNOC files).
 *
 * <ul>
 *   <li>{@code POST /api/v1/conversions}: a valid interchange gives 200 and the documents; anything
 *       wrong gives 422 with every problem found, so the partner can fix them in one go.
 *   <li>{@code POST /api/v1/validations}: always 200, with {@code valid} and the problems. For
 *       partners testing their messages before they go live.
 * </ul>
 */
@Tag(name = "Try out", description = "Convert and validate interchanges without any effect")
@RestController
@RequestMapping("/api/v1")
class ConversionController {

  static final String APPLICATION_EDIFACT = "application/EDIFACT";

  private static final Logger log = LoggerFactory.getLogger(ConversionController.class);

  private final InboundConverter converter;
  private final BridgeProperties properties;

  ConversionController(InboundConverter converter, BridgeProperties properties) {
    this.converter = converter;
    this.properties = properties;
  }

  @PostMapping(
      path = "/conversions",
      consumes = {APPLICATION_EDIFACT, MediaType.TEXT_PLAIN_VALUE},
      produces = {MediaType.APPLICATION_JSON_VALUE, MediaType.APPLICATION_PROBLEM_JSON_VALUE})
  @Operation(
      summary = "Convert an interchange to JSON (422 with all problems if anything is wrong)",
      requestBody =
          @io.swagger.v3.oas.annotations.parameters.RequestBody(
              content =
                  @Content(
                      mediaType = MediaType.TEXT_PLAIN_VALUE,
                      examples = {
                        @ExampleObject(name = "despatch advice", value = Examples.DESADV),
                        @ExampleObject(name = "invoice", value = Examples.INVOIC)
                      })))
  ResponseEntity<?> convert(@RequestBody String edifact) {
    InterchangeTooLargeException.check(edifact, properties.maxInterchangeSize());
    Conversion conversion = converter.convert(edifact);
    if (!conversion.valid()) {
      log.info(
          "Interchange {} refused: {} problem(s), first: {}",
          conversion.interchange().map(i -> i.controlReference()).orElse("(unreadable)"),
          conversion.problems().size(),
          conversion.problems().getFirst().code());
      return ResponseEntity.unprocessableContent()
          .contentType(MediaType.APPLICATION_PROBLEM_JSON)
          .body(Refusal.of(conversion.problems()));
    }
    var interchange = conversion.interchange().orElseThrow();
    log.info(
        "Interchange {} from {} converted: {} despatch advice(s), {} invoice(s)",
        interchange.controlReference(),
        interchange.sender().id(),
        conversion.despatchAdvices().size(),
        conversion.invoices().size());
    return ResponseEntity.ok(ConversionResponse.of(interchange, conversion));
  }

  @PostMapping(
      path = "/validations",
      consumes = {APPLICATION_EDIFACT, MediaType.TEXT_PLAIN_VALUE},
      produces = MediaType.APPLICATION_JSON_VALUE)
  @Operation(summary = "Check an interchange without converting it (always 200)")
  ValidationResponse validate(@RequestBody String edifact) {
    InterchangeTooLargeException.check(edifact, properties.maxInterchangeSize());
    Conversion conversion = converter.convert(edifact);
    return new ValidationResponse(conversion.valid(), conversion.problems());
  }

  record ValidationResponse(boolean valid, List<Problem> problems) {}
}
