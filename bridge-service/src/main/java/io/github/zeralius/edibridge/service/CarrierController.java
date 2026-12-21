package io.github.zeralius.edibridge.service;

import io.github.zeralius.edibridge.iftmin.TransportInstructionWriter;
import io.github.zeralius.edibridge.service.CarrierMessageStore.Waiting;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * A carrier's mailbox. The carrier, or the AS2 or SFTP gateway in front of the bridge, collects the
 * messages here.
 *
 * <ul>
 *   <li>{@code GET /api/v1/carriers/{gln}/messages}: what is waiting, the oldest first.
 *   <li>{@code GET /api/v1/carriers/{gln}/messages/{reference}}: one message as an EDIFACT file. It
 *       can be fetched any number of times.
 *   <li>{@code PUT /api/v1/carriers/{gln}/messages/{reference}/confirmation}: "I have it". Only
 *       this takes the message off the list, so a download that broke off loses nothing.
 * </ul>
 */
@Tag(name = "Carriers", description = "Fetch the instructions for a carrier")
@RestController
@RequestMapping("/api/v1/carriers/{gln}/messages")
class CarrierController {

  private static final Logger log = LoggerFactory.getLogger(CarrierController.class);

  private static final String CONTENT_TYPE =
      ConversionController.APPLICATION_EDIFACT
          + ";charset="
          + TransportInstructionWriter.CHARACTER_SET;

  private final CarrierMessageStore store;

  CarrierController(CarrierMessageStore store) {
    this.store = store;
  }

  @GetMapping
  @Operation(summary = "The messages this carrier has not confirmed yet, the oldest 100")
  List<Waiting> waiting(@PathVariable String gln) {
    return store.waitingFor(gln);
  }

  @GetMapping("/{reference}")
  @Operation(summary = "One message as an EDIFACT file")
  ResponseEntity<byte[]> fetch(@PathVariable String gln, @PathVariable String reference) {
    return store
        .find(gln, reference)
        .map(message ->
            ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, CONTENT_TYPE)
                .header(
                    HttpHeaders.CONTENT_DISPOSITION,
                    ContentDisposition.attachment()
                        .filename(message.controlReference() + ".edi")
                        .build()
                        .toString())
                .body(message.content()))
        .orElseGet(() -> ResponseEntity.notFound().build());
  }

  @PutMapping("/{reference}/confirmation")
  @Operation(summary = "Confirm that the carrier has a message; it leaves the list")
  ResponseEntity<Void> confirm(@PathVariable String gln, @PathVariable String reference) {
    if (!store.confirm(gln, reference)) {
      return ResponseEntity.notFound().build();
    }
    try (var _ = LogContext.of(gln, reference)) {
      log.info("Carrier {} has {}", gln, reference);
    }
    return ResponseEntity.noContent().build();
  }
}
