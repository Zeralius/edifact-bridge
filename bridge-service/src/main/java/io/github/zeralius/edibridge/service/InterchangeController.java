package io.github.zeralius.edibridge.service;

import io.github.zeralius.edibridge.edifact.Interchange;
import io.github.zeralius.edibridge.edifact.Problem;
import io.github.zeralius.edibridge.service.Intake.Receipt;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Where partners' interchanges come in for real.
 *
 * <ul>
 *   <li>{@code POST /api/v1/interchanges}: 202 with the CONTRL if the interchange is accepted; its
 *       documents are then on their way to the warehouse. 422 with every problem and the CONTRL if
 *       it is refused. An interchange that was accepted before gets the same answer again, with the
 *       header {@code Idempotent-Replayed: true}.
 *   <li>{@code GET /api/v1/interchanges/{id}}: what became of it, including its deliveries.
 *   <li>{@code GET /api/v1/interchanges/{id}/contrl}: the CONTRL as EDIFACT, to send on.
 *   <li>{@code POST /api/v1/interchanges/{id}/retries}: another try for deliveries the warehouse
 *       refused, once the cause is fixed there.
 * </ul>
 */
@Tag(name = "Interchanges", description = "Receive interchanges and deliver them to the warehouse")
@RestController
@RequestMapping("/api/v1/interchanges")
class InterchangeController {

  static final String REPLAYED = "Idempotent-Replayed";

  private static final Logger log = LoggerFactory.getLogger(InterchangeController.class);

  private final Intake intake;
  private final InterchangeStore store;
  private final Outbox outbox;
  private final BridgeProperties properties;

  InterchangeController(
      Intake intake, InterchangeStore store, Outbox outbox, BridgeProperties properties) {
    this.intake = intake;
    this.store = store;
    this.outbox = outbox;
    this.properties = properties;
  }

  @PostMapping(
      consumes = {ConversionController.APPLICATION_EDIFACT, MediaType.TEXT_PLAIN_VALUE},
      produces = {MediaType.APPLICATION_JSON_VALUE, MediaType.APPLICATION_PROBLEM_JSON_VALUE})
  @Operation(
      summary = "Receive an interchange: acknowledge it and deliver it to the warehouse",
      requestBody =
          @io.swagger.v3.oas.annotations.parameters.RequestBody(
              content =
                  @Content(
                      mediaType = MediaType.TEXT_PLAIN_VALUE,
                      examples = {
                        @ExampleObject(name = "despatch advice", value = Examples.DESADV),
                        @ExampleObject(name = "invoice", value = Examples.INVOIC)
                      })))
  ResponseEntity<?> receive(@RequestBody String edifact) {
    InterchangeTooLargeException.check(edifact, properties.maxInterchangeSize());
    Receipt receipt = intake.receive(edifact);
    Optional<StoredInterchange> stored = receipt.interchange();
    String reference = stored.map(StoredInterchange::controlReference).orElse("(unreadable)");
    String partner = stored.map(interchange -> interchange.sender().id()).orElse("(unknown)");
    try (var _ = LogContext.of(partner, reference)) {
      log.info("Interchange {} from {}: {}", reference, partner, describe(receipt));
    }
    return receipt.problems().isEmpty()
        ? accepted(stored.orElseThrow(), receipt.resend())
        : refused(stored, receipt.problems());
  }

  private static ResponseEntity<?> accepted(StoredInterchange interchange, boolean resend) {
    var response = ResponseEntity.accepted().location(locationOf(interchange));
    if (resend) {
      response.header(REPLAYED, "true");
    }
    return response.body(
        new Acceptance(
            interchange.id(),
            interchange.status(),
            interchange.controlReference(),
            interchange.test(),
            interchange.receivedAt(),
            interchange.contrl()));
  }

  private static ResponseEntity<?> refused(
      Optional<StoredInterchange> stored, List<Problem> problems) {
    var refusal = Refusal.of(problems);
    var response = ResponseEntity.unprocessableContent();
    stored.ifPresent(interchange -> {
      refusal.setProperty("interchangeId", interchange.id());
      refusal.setProperty("contrl", interchange.contrl());
      response.location(locationOf(interchange));
    });
    return response.contentType(MediaType.APPLICATION_PROBLEM_JSON).body(refusal);
  }

  /** The answer to an accepted interchange. A resend gets exactly the same one. */
  record Acceptance(
      UUID id,
      StoredInterchange.Status status,
      String controlReference,
      boolean test,
      Instant receivedAt,
      String contrl) {}

  @GetMapping("/{id}")
  @Operation(summary = "What became of an interchange and its deliveries")
  ResponseEntity<InterchangeView> show(@PathVariable UUID id) {
    return ResponseEntity.of(
        store
            .find(id)
            .map(interchange -> InterchangeView.of(interchange, outbox.deliveriesOf(id))));
  }

  record InterchangeView(
      UUID id,
      StoredInterchange.Status status,
      Interchange.Party sender,
      Interchange.Party recipient,
      String controlReference,
      boolean test,
      Instant receivedAt,
      List<Problem> problems,
      List<Outbox.Delivery> deliveries) {

    static InterchangeView of(StoredInterchange interchange, List<Outbox.Delivery> deliveries) {
      return new InterchangeView(
          interchange.id(),
          interchange.status(),
          interchange.sender(),
          interchange.recipient(),
          interchange.controlReference(),
          interchange.test(),
          interchange.receivedAt(),
          interchange.problems(),
          deliveries);
    }
  }

  @GetMapping("/{id}/contrl")
  @Operation(summary = "The CONTRL message that answered an interchange")
  ResponseEntity<String> contrl(@PathVariable UUID id) {
    return store
        .find(id)
        .map(StoredInterchange::contrl)
        .map(contrl ->
            ResponseEntity.ok()
                .header(
                    HttpHeaders.CONTENT_TYPE,
                    ConversionController.APPLICATION_EDIFACT + ";charset=UTF-8")
                .body(contrl))
        .orElseGet(() -> ResponseEntity.notFound().build());
  }

  @PostMapping("/{id}/retries")
  @Operation(summary = "Try deliveries again that the warehouse refused")
  ResponseEntity<Retries> retry(@PathVariable UUID id) {
    if (store.find(id).isEmpty()) {
      return ResponseEntity.notFound().build();
    }
    return ResponseEntity.accepted().body(new Retries(outbox.retryParked(id)));
  }

  /** How many parked deliveries get another try. */
  record Retries(int deliveries) {}

  private static URI locationOf(StoredInterchange interchange) {
    return URI.create("/api/v1/interchanges/" + interchange.id());
  }

  private static String describe(Receipt receipt) {
    if (receipt.resend()) {
      return "accepted before, same answer again";
    }
    return receipt.problems().isEmpty()
        ? "accepted"
        : "refused, %d problem(s), first: %s"
            .formatted(receipt.problems().size(), receipt.problems().getFirst().code());
  }
}
