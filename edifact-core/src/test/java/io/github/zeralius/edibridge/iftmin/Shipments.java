package io.github.zeralius.edibridge.iftmin;

import io.github.zeralius.edibridge.iftmin.Shipment.Address;
import io.github.zeralius.edibridge.iftmin.Shipment.Carrier;
import io.github.zeralius.edibridge.iftmin.Shipment.Pallet;
import java.math.BigDecimal;
import java.util.List;

/** Shipments for tests. {@link #SAMPLE} is {@code samples/wms/shipment-ready.json}. */
final class Shipments {

  static final Carrier CARRIER = new Carrier("9520000000042", "Spedition Probe KG");

  static final Address WAREHOUSE =
      new Address(
          "9520000000028", "Beispiel Logistik GmbH", "Lagerweg 5", "67890", "Probedorf", "DE");

  static final Address CUSTOMER =
      new Address(
          "9520000000035",
          "Demo Handel AG, Filiale Süd",
          "Königstraße 12-14",
          "54321",
          "Beispielhausen",
          "DE");

  static final Pallet OATS =
      new Pallet("395200000000000043", "201", new BigDecimal("412.5"), 40, "Haferflocken 500 g");

  static final Pallet OIL =
      new Pallet("395200000000000050", "201", new BigDecimal(386), null, "Sonnenblumenöl 1 l");

  static final Shipment SAMPLE =
      new Shipment(
          "SHP-2026-0042",
          "2026-12-22T08:00",
          "2026-12-23",
          CARRIER,
          WAREHOUSE,
          CUSTOMER,
          List.of(OATS, OIL));

  private Shipments() {}

  static Shipment to(Address delivery) {
    return new Shipment("SHP-1", "2026-12-22", "", CARRIER, WAREHOUSE, delivery, List.of(OATS));
  }

  static Shipment of(Pallet... pallets) {
    return new Shipment("SHP-1", "2026-12-22", "", CARRIER, WAREHOUSE, CUSTOMER, List.of(pallets));
  }

  static Shipment on(String pickupDate, String deliveryDate) {
    return new Shipment(
        "SHP-1", pickupDate, deliveryDate, CARRIER, WAREHOUSE, CUSTOMER, List.of(OATS));
  }
}
