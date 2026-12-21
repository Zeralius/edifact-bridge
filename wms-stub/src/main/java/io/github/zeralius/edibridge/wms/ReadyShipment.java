package io.github.zeralius.edibridge.wms;

import jakarta.validation.constraints.NotBlank;
import java.math.BigDecimal;
import java.util.List;

/**
 * A shipment that stands at the dock: what the warehouse tells the bridge. {@code
 * samples/wms/shipment-ready.json} shows it.
 *
 * <p>The warehouse only insists on a number. Whether the rest is good enough for a carrier is for
 * the bridge to say, and what it says is shown with the shipment.
 */
record ReadyShipment(
    @NotBlank String number,
    String pickupDate,
    String deliveryDate,
    Carrier carrier,
    Address pickup,
    Address delivery,
    List<Pallet> pallets) {

  record Carrier(String gln, String name) {}

  record Address(
      String gln, String name, String street, String postcode, String city, String country) {}

  record Pallet(
      String sscc, String packageType, BigDecimal grossWeightKg, Integer cartons, String goods) {}
}
