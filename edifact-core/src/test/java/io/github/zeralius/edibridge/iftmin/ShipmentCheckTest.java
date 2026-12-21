package io.github.zeralius.edibridge.iftmin;

import static io.github.zeralius.edibridge.iftmin.Shipments.CUSTOMER;
import static io.github.zeralius.edibridge.iftmin.Shipments.OATS;
import static io.github.zeralius.edibridge.iftmin.Shipments.OIL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

import io.github.zeralius.edibridge.iftmin.Shipment.Address;
import io.github.zeralius.edibridge.iftmin.Shipment.Carrier;
import io.github.zeralius.edibridge.iftmin.Shipment.Pallet;
import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class ShipmentCheckTest {

  @Test
  void hasNothingAgainstTheSample() {
    assertThat(ShipmentCheck.check(Shipments.SAMPLE)).isEmpty();
  }

  @Test
  void findsEverythingAtOnce() {
    var shipment =
        new Shipment(
            "",
            "2026-02-30",
            "tomorrow",
            new Carrier("9520000000043", ""),
            null,
            new Address("952", "Demo Handel AG", " ", "54321", "Beispielhausen", "Germany"),
            List.of(
                new Pallet("395200000000000044", "", new BigDecimal(412500), 0, "Haferflocken"),
                OIL,
                OIL));

    assertThat(ShipmentCheck.check(shipment))
        .extracting(ShipmentProblem::code, ShipmentProblem::field)
        .containsExactly(
            tuple("MISSING_VALUE", "number"),
            tuple("INVALID_DATE", "pickupDate"),
            tuple("INVALID_DATE", "deliveryDate"),
            tuple("INVALID_GLN", "carrier.gln"),
            tuple("MISSING_VALUE", "carrier.name"),
            tuple("MISSING_VALUE", "pickup"),
            tuple("INVALID_GLN", "delivery.gln"),
            tuple("MISSING_VALUE", "delivery.street"),
            tuple("INVALID_COUNTRY", "delivery.country"),
            tuple("INVALID_SSCC", "pallets[0].sscc"),
            tuple("MISSING_VALUE", "pallets[0].packageType"),
            tuple("INVALID_WEIGHT", "pallets[0].grossWeightKg"),
            tuple("INVALID_CARTON_COUNT", "pallets[0].cartons"),
            tuple("DUPLICATE_SSCC", "pallets[2].sscc"));
  }

  @Test
  void survivesAnEmptyShipment() {
    var nothing = new Shipment(null, null, null, null, null, null, null);

    assertThat(ShipmentCheck.check(nothing))
        .extracting(ShipmentProblem::code, ShipmentProblem::field)
        .containsExactly(
            tuple("MISSING_VALUE", "number"),
            tuple("MISSING_VALUE", "pickupDate"),
            tuple("MISSING_VALUE", "carrier"),
            tuple("MISSING_VALUE", "pickup"),
            tuple("MISSING_VALUE", "delivery"),
            tuple("NO_PALLETS", "pallets"));
  }

  @Test
  void takesAnAddressWithoutAGln() {
    var customer = new Address(null, "Erika Beispiel", "Hauptstr. 1", "12345", "Musterstadt", "DE");

    assertThat(ShipmentCheck.check(Shipments.to(customer))).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({
    "2026-12-22T08:00, 2026-12-22T07:59, true",
    "2026-12-22T08:00, 2026-12-22T08:00, false",
    "2026-12-22T08:00, 2026-12-22, false", // the same day, some time after eight
    "2026-12-22, 2026-12-21T23:00, true",
    "2020-01-01, 2020-01-02, false" // long ago, but that is not for the check to judge
  })
  void comparesTheDates(String pickup, String delivery, boolean wrong) {
    assertThat(ShipmentCheck.check(Shipments.on(pickup, delivery)))
        .extracting(ShipmentProblem::code)
        .isEqualTo(wrong ? List.of("DELIVERY_BEFORE_PICKUP") : List.of());
  }

  @Test
  void writesAWeightTheWayItWasMeant() {
    var grams = new Pallet(OATS.sscc(), "201", new BigDecimal("412500"), 40, "Haferflocken");

    assertThat(ShipmentCheck.check(Shipments.of(grams)))
        .singleElement()
        .extracting(ShipmentProblem::detail)
        .asString()
        .startsWith("412500 kg is not a possible weight");
  }

  @ParameterizedTest
  @ValueSource(strings = {"0", "-1", "3000.001", "0.0001", "1E+400000000", "1E-400000000"})
  void refusesImpossibleWeights(String kg) {
    var pallet = new Pallet(OATS.sscc(), "201", new BigDecimal(kg), 40, "Haferflocken");

    assertThat(ShipmentCheck.check(Shipments.of(pallet)))
        .extracting(ShipmentProblem::code)
        .containsExactly("INVALID_WEIGHT");
  }

  @ParameterizedTest
  @ValueSource(strings = {"0.001", "3000", "412.50"})
  void takesPossibleWeights(String kg) {
    var pallet = new Pallet(OATS.sscc(), "201", new BigDecimal(kg), 40, "Haferflocken");

    assertThat(ShipmentCheck.check(Shipments.of(pallet))).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"Łódź", "Preis in €", "Lager – Tor 3", "Zeile\nZeile", "Pfeil 🏹"})
  void refusesWhatTheCharacterSetDoesNotHave(String city) {
    assertThat(ShipmentCheck.check(Shipments.to(withCity(city))))
        .extracting(ShipmentProblem::code, ShipmentProblem::field)
        .containsExactly(tuple("UNSUPPORTED_CHARACTER", "delivery.city"));
  }

  @Test
  void namesTheCharacterItCannotSend() {
    assertThat(ShipmentCheck.check(Shipments.to(withCity("Łódź"))).getFirst().detail())
        .isEqualTo(
            "The character 'Ł' (LATIN CAPITAL LETTER L WITH STROKE) doesn't exist in the message's"
                + " character set, ISO-8859-1");
  }

  @Test
  void refusesTextThatDoesNotFit() {
    assertThat(ShipmentCheck.check(Shipments.to(withCity("x".repeat(36)))))
        .extracting(ShipmentProblem::code, ShipmentProblem::detail)
        .containsExactly(
            tuple(
                "TEXT_TOO_LONG",
                "The text has 36 characters; the message has room for 35 characters"));
  }

  @Test
  void refusesMorePalletsThanAMessageCanHold() {
    var tooMany = Shipments.of(Collections.nCopies(1000, OATS).toArray(Pallet[]::new));

    assertThat(ShipmentCheck.check(tooMany))
        .extracting(ShipmentProblem::code)
        .contains("TOO_MANY_PALLETS");
  }

  @Test
  void seesTheSameShipmentInOtherSpelling() {
    var pallet =
        new Pallet(" " + OATS.sscc(), "201", new BigDecimal("412.500"), 40, "Haferflocken 500 g ");

    assertThat(Shipments.of(pallet)).isEqualTo(Shipments.of(OATS));
  }

  private static Address withCity(String city) {
    return new Address(
        "", CUSTOMER.name(), CUSTOMER.street(), CUSTOMER.postcode(), city, CUSTOMER.country());
  }
}
