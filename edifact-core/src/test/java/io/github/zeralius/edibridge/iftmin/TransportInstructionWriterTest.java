package io.github.zeralius.edibridge.iftmin;

import static io.github.zeralius.edibridge.iftmin.Shipments.CARRIER;
import static io.github.zeralius.edibridge.iftmin.Shipments.OATS;
import static io.github.zeralius.edibridge.iftmin.Shipments.OIL;
import static io.github.zeralius.edibridge.iftmin.Shipments.WAREHOUSE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.groups.Tuple.tuple;

import io.github.zeralius.edibridge.InboundConverter;
import io.github.zeralius.edibridge.Samples;
import io.github.zeralius.edibridge.edifact.Problem;
import io.github.zeralius.edibridge.iftmin.Shipment.Address;
import io.github.zeralius.edibridge.iftmin.Shipment.Pallet;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The generated EDIFACT against files written by hand. The files have line breaks, to be readable;
 * the messages have none.
 */
class TransportInstructionWriterTest {

  private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 21, 14, 30);

  private final TransportInstructionWriter writer = new TransportInstructionWriter("9520000000028");

  @Test
  void writesTheSample() {
    assertThat(write(Shipments.SAMPLE)).isEqualTo(golden("two-pallets.edi"));
  }

  @Test
  void escapesDelimitersInNamesAndAddresses() {
    var customer =
        new Address("", "O'Beispiel + Söhne: Wer? Wir!", "Straße 'A' 1+2", "12345", "Neu?", "DE");
    var pallet =
        new Pallet(OATS.sscc(), "PX", new BigDecimal(100), null, "Größe: 1,5 l + Pfand '25?");
    var shipment =
        new Shipment("SHP+1'A:B?", "2026-12-22", "", CARRIER, WAREHOUSE, customer, List.of(pallet));

    assertThat(ShipmentCheck.check(shipment)).isEmpty();
    assertThat(write(shipment)).isEqualTo(golden("delimiters.edi"));
  }

  @Test
  void breaksLongTextsIntoLines() {
    var customer =
        new Address(
            "",
            "Genossenschaft der Beispielbauern im Landkreis Musterstadt und Umgebung eG",
            "Gewerbegebiet Musterstadt Nord, Halle 17, Einfahrt über Tor 3",
            "12345",
            "Musterstadt",
            "DE");
    var pallet =
        new Pallet(
            OATS.sscc(),
            "201",
            new BigDecimal(500),
            48,
            "Haferflocken 500 g, Dinkelmehl Type 630 1 kg, Sonnenblumenöl 1 l, Weizengrieß 1 kg");
    var shipment =
        new Shipment("SHP-1", "2026-12-22", "", CARRIER, WAREHOUSE, customer, List.of(pallet, OIL));

    assertThat(ShipmentCheck.check(shipment)).isEmpty();
    assertThat(write(shipment)).isEqualTo(golden("long-texts.edi"));
  }

  @Test
  void writesUmlautsAsOneByteEach() {
    byte[] content = writer.write(Shipments.SAMPLE, "IFT0000001", NOW);

    // UNOC means ISO 8859-1: ü is FC, not C3 BC as in UTF-8
    assertThat(HexFormat.of().formatHex(content))
        .contains(HexFormat.of().formatHex("Filiale S".getBytes(StandardCharsets.US_ASCII)) + "fc")
        .doesNotContain("c3bc");
  }

  @Test
  void fillsAMessageToTheLastPallet() {
    // The same label 999 times; only the room for them matters here
    var full = Shipments.of(Collections.nCopies(999, OATS).toArray(Pallet[]::new));

    assertThat(write(full)).contains("CNT+11:999'", "GID+999+", "UNT+5005+1'");
  }

  @Test
  void neverReturnsAMessageThatFailsItsOwnCheck() {
    var customer = new Address("", "Demo Handel AG", "Marktplatz 1", "1234567890", "X", "DE");

    assertThatExceptionOfType(InvalidOutputException.class)
        .isThrownBy(() -> writer.write(Shipments.to(customer), "IFT0000001", NOW))
        .satisfies(e ->
            assertThat(e.problems())
                .extracting(Problem::code, Problem::segmentTag, Problem::elementPosition)
                .containsExactly(tuple("DATA_ELEMENT_TOO_LONG", "NAD", 8)));
  }

  @Test
  void neverWritesTooManyPallets() {
    var tooMany = Shipments.of(Collections.nCopies(1000, OATS).toArray(Pallet[]::new));

    assertThatExceptionOfType(InvalidOutputException.class)
        .isThrownBy(() -> writer.write(tooMany, "IFT0000001", NOW));
  }

  @Test
  void refusesACharacterInsteadOfReplacingIt() {
    // As a question mark it would release the plus sign after it, and the city would be gone
    var customer = new Address("", "Demo Handel AG", "Marktplatz 1", "12345", "Hel Ł", "PL");

    assertThatExceptionOfType(InvalidOutputException.class)
        .isThrownBy(() -> writer.write(Shipments.to(customer), "IFT0000001", NOW))
        .withMessageContaining("ISO-8859-1");
  }

  @Test
  void needsAValidSender() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new TransportInstructionWriter("9520000000029"));
  }

  @Test
  void isStillNotAMessageTheBridgeAccepts() {
    var conversion = new InboundConverter().convert(Samples.read("iftmin/two-pallets.edi"));

    assertThat(conversion.problems())
        .extracting(Problem::code)
        .containsExactly("UNSUPPORTED_MESSAGE");
  }

  private String write(Shipment shipment) {
    return new String(
        writer.write(shipment, "IFT0000001", NOW), TransportInstructionWriter.CHARACTER_SET);
  }

  private static String golden(String name) {
    return Samples.read("iftmin/" + name).replace("\n", "");
  }
}
