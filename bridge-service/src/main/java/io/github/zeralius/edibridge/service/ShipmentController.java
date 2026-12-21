package io.github.zeralius.edibridge.service;

import io.github.zeralius.edibridge.iftmin.InvalidOutputException;
import io.github.zeralius.edibridge.iftmin.Shipment;
import io.github.zeralius.edibridge.iftmin.ShipmentProblem;
import io.github.zeralius.edibridge.service.ShipmentIntake.Receipt;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Where the warehouse reports shipments that are ready.
 *
 * <p>{@code POST /api/v1/shipments}: 201 if the bridge has written the message for the carrier;
 * {@code Location} says where the carrier can fetch it. 422 with every problem if the shipment is
 * refused. A shipment that was accepted before gets the same answer again, with the header {@code
 * Idempotent-Replayed: true}.
 */
@Tag(name = "Shipments", description = "Turn shipments into instructions for the carrier")
@RestController
@RequestMapping("/api/v1/shipments")
class ShipmentController {

  private static final Logger log = LoggerFactory.getLogger(ShipmentController.class);

  private final ShipmentIntake intake;

  ShipmentController(ShipmentIntake intake) {
    this.intake = intake;
  }

  /** The answer to an accepted shipment. A repeat gets exactly the same one. */
  record Acceptance(
      String shipmentNumber, String carrierGln, String controlReference, Instant createdAt) {}

  @PostMapping(
      consumes = MediaType.APPLICATION_JSON_VALUE,
      produces = {MediaType.APPLICATION_JSON_VALUE, MediaType.APPLICATION_PROBLEM_JSON_VALUE})
  @Operation(
      summary = "Report a shipment that is ready: the bridge writes the carrier's IFTMIN",
      requestBody =
          @io.swagger.v3.oas.annotations.parameters.RequestBody(
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON_VALUE,
                      examples = @ExampleObject(name = "shipment", value = Examples.SHIPMENT))))
  ResponseEntity<?> receive(@RequestBody Shipment shipment) {
    return switch (intake.receive(shipment)) {
      case Receipt.Accepted(CarrierMessage message, boolean repeated) ->
          accepted(message, repeated);
      case Receipt.Refused(List<ShipmentProblem> problems) -> refused(shipment, problems);
    };
  }

  private static ResponseEntity<?> accepted(CarrierMessage message, boolean repeated) {
    Shipment shipment = message.shipment();
    String carrier = shipment.carrier().gln();
    try (var _ = LogContext.of(carrier, message.controlReference())) {
      log.info(
          "Shipment {}: {} for carrier {}{}",
          shipment.number(),
          message.controlReference(),
          carrier,
          repeated ? ", written before, same answer again" : "");
    }
    var response =
        ResponseEntity.created(
            URI.create("/api/v1/carriers/" + carrier + "/messages/" + message.controlReference()));
    if (repeated) {
      response.header(InterchangeController.REPLAYED, "true");
    }
    return response.body(
        new Acceptance(
            shipment.number(), carrier, message.controlReference(), message.createdAt()));
  }

  private static ResponseEntity<?> refused(Shipment shipment, List<ShipmentProblem> problems) {
    log.info(
        "Shipment {} refused, {} problem(s), first: {}",
        shipment.number(),
        problems.size(),
        problems.getFirst().code());
    var detail =
        ProblemDetail.forStatusAndDetail(
            HttpStatus.UNPROCESSABLE_CONTENT,
            problems.size() == 1
                ? "The shipment has 1 problem."
                : "The shipment has %d problems.".formatted(problems.size()));
    detail.setTitle("Shipment not accepted");
    detail.setType(Refusal.TYPE);
    detail.setProperty("problems", problems);
    return ResponseEntity.unprocessableContent()
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(detail);
  }

  /**
   * The bridge's own mistake, so a 500: the warehouse keeps the shipment and tries again, and it
   * goes through once the bridge is fixed. Nothing was stored.
   */
  @ExceptionHandler
  ResponseEntity<ProblemDetail> invalidOutput(InvalidOutputException e) {
    log.error("Nothing sent: {}", e.getMessage());
    var detail =
        ProblemDetail.forStatusAndDetail(
            HttpStatus.INTERNAL_SERVER_ERROR,
            "The bridge could not write a valid message for this shipment. Nothing was sent.");
    return ResponseEntity.internalServerError()
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(detail);
  }
}
