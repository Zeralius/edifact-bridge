package io.github.zeralius.edibridge.wms;

import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The warehouse's side of invoices.
 *
 * <ul>
 *   <li>{@code POST /api/v1/invoices}: the bridge delivers an invoice. 201 if it is new, 200 if
 *       this {@code Idempotency-Key} was already processed, 409 if it is about a delivery the
 *       warehouse doesn't know, or if its number is taken.
 *   <li>{@code GET /api/v1/invoices}: what there is to pay.
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/invoices")
class InvoiceController {

  private static final Logger log = LoggerFactory.getLogger(InvoiceController.class);

  private final InvoiceStore store;

  InvoiceController(InvoiceStore store) {
    this.store = store;
  }

  @PostMapping
  ResponseEntity<Void> receive(
      @RequestHeader("Idempotency-Key") UUID messageId, @Valid @RequestBody InvoiceNotice notice) {
    boolean applied = store.apply(messageId, notice);
    log.info(
        "Invoice {}: {}",
        notice.invoice().number(),
        applied ? "received" : "already processed, ignored");
    return ResponseEntity.status(applied ? HttpStatus.CREATED : HttpStatus.OK).build();
  }

  @GetMapping
  List<ReceivedInvoice> invoices() {
    return store.latest();
  }
}
