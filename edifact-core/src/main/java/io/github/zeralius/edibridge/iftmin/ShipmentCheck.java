package io.github.zeralius.edibridge.iftmin;

import io.github.zeralius.edibridge.edifact.EdifactDates;
import io.github.zeralius.edibridge.edifact.Gs1;
import io.github.zeralius.edibridge.iftmin.Shipment.Address;
import io.github.zeralius.edibridge.iftmin.Shipment.Carrier;
import io.github.zeralius.edibridge.iftmin.Shipment.Pallet;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Checks a shipment before an instruction for transport is made of it, and finds everything that is
 * wrong, not just the first thing.
 *
 * <ul>
 *   <li>Nothing is missing that a carrier needs: two complete addresses, a pick-up date, and for
 *       every pallet its label, type, weight and contents.
 *   <li>GLNs and SSCCs have correct GS1 check digits, and no SSCC appears twice.
 *   <li>Weights and counts are possible.
 *   <li>Every text fits into its field and into the character set of the message.
 * </ul>
 *
 * <p>Nothing here depends on today's date. A shipment that waited out a weekend because the bridge
 * was down has a pick-up date in the past, and must still get through.
 */
public final class ShipmentCheck {

  /** Heavier than any loaded pallet: more is a typo, or a weight in grams. */
  static final BigDecimal MAX_PALLET_KG = new BigDecimal(3000);

  static final int MAX_CARTONS = 9_999;

  /** IFTMIN has room for this many goods items (SG18). */
  static final int MAX_PALLETS = 999;

  private static final Set<String> COUNTRIES = Set.of(Locale.getISOCountries());

  private final List<ShipmentProblem> problems = new ArrayList<>();

  private ShipmentCheck() {}

  /** Everything wrong with the shipment; empty if it can be sent. */
  public static List<ShipmentProblem> check(Shipment shipment) {
    var check = new ShipmentCheck();
    check.shipment(shipment);
    return List.copyOf(check.problems);
  }

  private void shipment(Shipment shipment) {
    text("number", shipment.number(), TextField.NUMBER);
    dates(shipment);
    carrier(shipment.carrier());
    address("pickup", shipment.pickup());
    address("delivery", shipment.delivery());
    pallets(shipment.pallets());
  }

  private void dates(Shipment shipment) {
    String pickup = shipment.pickupDate();
    String delivery = shipment.deliveryDate();
    boolean pickupGiven = present("pickupDate", pickup) && date("pickupDate", pickup);
    boolean deliveryGiven = !delivery.isEmpty() && date("deliveryDate", delivery);
    if (pickupGiven && deliveryGiven) {
      // ISO dates sort as text. If only one of them has a time, the days are compared.
      int common = Math.min(pickup.length(), delivery.length());
      if (delivery.substring(0, common).compareTo(pickup.substring(0, common)) < 0) {
        report(
            "DELIVERY_BEFORE_PICKUP",
            "deliveryDate",
            "The delivery (%s) is before the pick-up (%s)".formatted(delivery, pickup));
      }
    }
  }

  private boolean date(String field, String value) {
    boolean valid = EdifactDates.fromIso(value).isPresent();
    if (!valid) {
      report(
          "INVALID_DATE",
          field,
          "'%s' is not a date like 2026-12-22 or 2026-12-22T08:00".formatted(value));
    }
    return valid;
  }

  private void carrier(Carrier carrier) {
    if (carrier == null) {
      missing("carrier");
      return;
    }
    if (present("carrier.gln", carrier.gln())) {
      gln("carrier.gln", carrier.gln());
    }
    text("carrier.name", carrier.name(), TextField.NAME);
  }

  private void address(String field, Address address) {
    if (address == null) {
      missing(field);
      return;
    }
    if (!address.gln().isEmpty()) {
      gln(field + ".gln", address.gln());
    }
    text(field + ".name", address.name(), TextField.NAME);
    text(field + ".street", address.street(), TextField.STREET);
    text(field + ".postcode", address.postcode(), TextField.POSTCODE);
    text(field + ".city", address.city(), TextField.CITY);
    String country = address.country();
    if (present(field + ".country", country) && !COUNTRIES.contains(country)) {
      report(
          "INVALID_COUNTRY",
          field + ".country",
          "'%s' is not an ISO 3166 country code with two letters".formatted(country));
    }
  }

  private void pallets(List<Pallet> pallets) {
    if (pallets.isEmpty()) {
      report("NO_PALLETS", "pallets", "The shipment has no pallets");
    }
    if (pallets.size() > MAX_PALLETS) {
      report(
          "TOO_MANY_PALLETS",
          "pallets",
          "The shipment has %d pallets; a message has room for %d"
              .formatted(pallets.size(), MAX_PALLETS));
    }
    Set<String> labels = new HashSet<>();
    for (int i = 0; i < pallets.size(); i++) {
      String field = "pallets[" + i + "]";
      pallet(field, pallets.get(i));
      String sscc = pallets.get(i).sscc();
      if (!sscc.isEmpty() && !labels.add(sscc)) {
        report(
            "DUPLICATE_SSCC",
            field + ".sscc",
            "SSCC %s is on more than one pallet; labels must be unique".formatted(sscc));
      }
    }
  }

  private void pallet(String field, Pallet pallet) {
    if (present(field + ".sscc", pallet.sscc()) && !Gs1.isSscc(pallet.sscc())) {
      report(
          "INVALID_SSCC",
          field + ".sscc",
          "'%s' is not a valid SSCC (18 digits with a GS1 check digit)".formatted(pallet.sscc()));
    }
    text(field + ".packageType", pallet.packageType(), TextField.PACKAGE_TYPE);
    weight(field + ".grossWeightKg", pallet.grossWeightKg());
    Integer cartons = pallet.cartons();
    if (cartons != null && (cartons < 1 || cartons > MAX_CARTONS)) {
      report(
          "INVALID_CARTON_COUNT",
          field + ".cartons",
          "%d cartons can't be on a pallet; leave the count out if there are none"
              .formatted(cartons));
    }
    text(field + ".goods", pallet.goods(), TextField.GOODS);
  }

  private void weight(String field, BigDecimal kg) {
    if (kg == null) {
      missing(field);
    } else if (kg.signum() <= 0 || kg.compareTo(MAX_PALLET_KG) > 0 || kg.scale() > 3) {
      report(
          "INVALID_WEIGHT",
          field,
          "%s kg is not a possible weight: more than 0, at most %s, to the gram"
              .formatted(readable(kg), MAX_PALLET_KG));
    }
  }

  /**
   * 412500, not 4.125E+5. But 1E+400000000 stays as it is: written out it would fill the memory.
   */
  private static String readable(BigDecimal number) {
    return Math.abs(number.scale()) <= 20 ? number.toPlainString() : number.toString();
  }

  private void gln(String field, String gln) {
    if (!Gs1.isGln(gln)) {
      report(
          "INVALID_GLN",
          field,
          "'%s' is not a valid GLN (13 digits with a GS1 check digit)".formatted(gln));
    }
  }

  private void text(String field, String value, TextField room) {
    if (!present(field, value)) {
      return;
    }
    if (!room.fits(value)) {
      report(
          "TEXT_TOO_LONG",
          field,
          "The text has %d characters; the message has room for %s"
              .formatted(value.length(), room.limit()));
    }
    value
        .codePoints()
        .filter(character -> !isInCharacterSet(character))
        .findFirst()
        .ifPresent(character ->
            report(
                "UNSUPPORTED_CHARACTER",
                field,
                "The character %s (%s) doesn't exist in the message's character set, %s"
                    .formatted(
                        Character.isISOControl(character)
                            ? "U+%04X".formatted(character)
                            : "'" + Character.toString(character) + "'",
                        Character.getName(character),
                        TransportInstructionWriter.CHARACTER_SET)));
  }

  /** ISO 8859-1 is the first 256 characters of Unicode, and two ranges in it are control codes. */
  private static boolean isInCharacterSet(int character) {
    return character <= 0xFF && !Character.isISOControl(character);
  }

  private boolean present(String field, String value) {
    if (value.isEmpty()) {
      missing(field);
    }
    return !value.isEmpty();
  }

  private void missing(String field) {
    report("MISSING_VALUE", field, "%s is missing".formatted(field));
  }

  private void report(String code, String field, String detail) {
    problems.add(new ShipmentProblem(code, detail, field));
  }
}
