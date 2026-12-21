package io.github.zeralius.edibridge.iftmin;

import java.math.BigDecimal;
import java.util.List;

/**
 * A shipment that is ready to be picked up: what the warehouse reports, and what the bridge tells
 * the carrier in an instruction for transport (IFTMIN).
 *
 * <p>Like the despatch advice, this is the bridge's own model in the warehouse's words, and the
 * JSON of the API at the same time. A text that wasn't sent is empty, not null, and spaces around a
 * text are dropped. Two shipments are equal if they say the same.
 *
 * @param number the warehouse's number for the shipment; it uses each number once
 * @param pickupDate when the carrier should pick it up, as ISO-8601: {@code 2026-12-22} or {@code
 *     2026-12-22T08:00}
 * @param deliveryDate when it should arrive, in the same way; empty if it doesn't matter
 * @param carrier who gets the instruction
 * @param pickup where the goods are
 * @param delivery where they go
 */
public record Shipment(
    String number,
    String pickupDate,
    String deliveryDate,
    Carrier carrier,
    Address pickup,
    Address delivery,
    List<Pallet> pallets) {

  public Shipment {
    number = text(number);
    pickupDate = text(pickupDate);
    deliveryDate = text(deliveryDate);
    pallets = pallets == null ? List.of() : List.copyOf(pallets);
  }

  /** What all pallets weigh together. */
  public BigDecimal grossWeightKg() {
    return pallets.stream()
        .map(Pallet::grossWeightKg)
        .reduce(BigDecimal.ZERO, BigDecimal::add)
        .stripTrailingZeros();
  }

  /**
   * The carrier.
   *
   * @param gln its GLN, which is also its address for EDI
   */
  public record Carrier(String gln, String name) {

    public Carrier {
      gln = text(gln);
      name = text(name);
    }
  }

  /**
   * A place with an address.
   *
   * @param gln the place's GLN; empty if it has none, like most customers of a web shop
   * @param street street and number
   * @param country the ISO 3166 code with two letters
   */
  public record Address(
      String gln, String name, String street, String postcode, String city, String country) {

    public Address {
      gln = text(gln);
      name = text(name);
      street = text(street);
      postcode = text(postcode);
      city = text(city);
      country = text(country);
    }
  }

  /**
   * One pallet.
   *
   * @param sscc the number on its label
   * @param packageType the type as a code: GS1's, like {@code 201} for a Euro pallet, or the one
   *     from UN/ECE Rec. 21, like {@code PX}
   * @param grossWeightKg the weight with everything, the pallet itself included
   * @param cartons how many cartons are on it; null if it isn't packed in cartons
   * @param goods what is on it, in a few words
   */
  public record Pallet(
      String sscc, String packageType, BigDecimal grossWeightKg, Integer cartons, String goods) {

    public Pallet {
      sscc = text(sscc);
      packageType = text(packageType);
      // 412.50 and 412.5 are the same weight, but not equal as BigDecimal
      grossWeightKg = grossWeightKg == null ? null : grossWeightKg.stripTrailingZeros();
      goods = text(goods);
    }
  }

  private static String text(String value) {
    return value == null ? "" : value.strip();
  }
}
