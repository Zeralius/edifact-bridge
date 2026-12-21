package io.github.zeralius.edibridge.wms;

import jakarta.validation.Valid;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The warehouse's side of goods issue.
 *
 * <ul>
 *   <li>{@code POST /api/v1/shipments}: a shipment is ready. 202: the bridge will hear of it, now
 *       or when it is back. 200 if the same shipment is already known, 409 if its number is taken.
 *       A shipment the bridge refused can be sent again under its number, corrected.
 *   <li>{@code GET /api/v1/shipments}: the shipments, and what the bridge said to them.
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/shipments")
class ShipmentController {

  private static final Logger log = LoggerFactory.getLogger(ShipmentController.class);

  private final ShipmentStore store;

  ShipmentController(ShipmentStore store) {
    this.store = store;
  }

  @PostMapping
  ResponseEntity<?> ready(@Valid @RequestBody ReadyShipment shipment) {
    ShipmentStore.Stored stored = store.store(shipment);
    log.info("Shipment {} is ready: {}", shipment.number(), stored);
    return switch (stored) {
      case ACCEPTED -> ResponseEntity.accepted().build();
      case KNOWN -> ResponseEntity.ok().build();
      case CONFLICT ->
          ResponseEntity.of(
                  ProblemDetail.forStatusAndDetail(
                      HttpStatus.CONFLICT,
                      "Shipment %s is already known with other content"
                          .formatted(shipment.number())))
              .build();
    };
  }

  @GetMapping
  List<ShipmentStore.View> shipments() {
    return store.latest();
  }
}
