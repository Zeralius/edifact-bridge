package io.github.zeralius.edibridge.wms;

import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The warehouse's side of goods receipt.
 *
 * <ul>
 *   <li>{@code POST /api/v1/expected-deliveries}: the bridge announces a delivery. 201 if it
 *       changed something, 200 if this {@code Idempotency-Key} was already processed, 409 if it
 *       doesn't fit what is known (a number used twice, a cancellation of nothing).
 *   <li>{@code GET /api/v1/expected-deliveries}: what is on its way.
 *   <li>{@code GET /api/v1/handling-units/{sscc}}: what should be on the pallet just scanned.
 * </ul>
 */
@RestController
@RequestMapping("/api/v1")
class DeliveryController {

  private static final Logger log = LoggerFactory.getLogger(DeliveryController.class);

  private final DeliveryStore store;

  DeliveryController(DeliveryStore store) {
    this.store = store;
  }

  @PostMapping("/expected-deliveries")
  ResponseEntity<Void> announce(
      @RequestHeader("Idempotency-Key") UUID messageId, @Valid @RequestBody DeliveryNotice notice) {
    boolean applied = store.apply(messageId, notice);
    log.info(
        "{} {}: {}",
        notice.despatchAdvice().function(),
        notice.despatchAdvice().number(),
        applied ? "applied" : "already processed, ignored");
    return ResponseEntity.status(applied ? HttpStatus.CREATED : HttpStatus.OK).build();
  }

  @GetMapping("/expected-deliveries")
  List<ExpectedDelivery> deliveries() {
    return store.latest();
  }

  @GetMapping("/handling-units/{sscc}")
  ResponseEntity<HandlingUnit> scan(@PathVariable String sscc) {
    return ResponseEntity.of(store.findBySscc(sscc));
  }
}
