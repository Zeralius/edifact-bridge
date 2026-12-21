package io.github.zeralius.edibridge.contrl;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.zeralius.edibridge.InboundConverter;
import io.github.zeralius.edibridge.Samples;
import io.github.zeralius.edibridge.edifact.EdifactReader;
import io.github.zeralius.edibridge.edifact.Interchange;
import io.github.zeralius.edibridge.edifact.MessageSchemas;
import io.github.zeralius.edibridge.edifact.Problem;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ContrlWriterTest {

  private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 15, 18, 30);

  private final InboundConverter converter = new InboundConverter();
  private final ContrlWriter writer = new ContrlWriter();

  @Test
  void acceptsAnInterchangeInOneLine() {
    assertThat(acknowledge(Samples.read("desadv/two-pallets.edi")))
        .containsExactly(
            "UNB+UNOC:3+9520000000028:14+9520000000011:14+261215:1830+CTL0000001",
            "UNH+1+CONTRL:D:3:UN",
            "UCI+DSP0000123+9520000000011:14+9520000000028:14+7",
            "UNT+3+1",
            "UNZ+1+CTL0000001");
  }

  @Test
  void namesEveryWrongPlaceInTheContent() {
    assertThat(acknowledge(Samples.read("desadv/broken-content.edi")))
        .containsExactly(
            "UNB+UNOC:3+9520000000028:14+9520000000011:14+261215:1830+CTL0000001",
            "UNH+1+CONTRL:D:3:UN",
            "UCI+DSP0000124+9520000000011:14+9520000000028:14+4",
            "UCM+1+DESADV:D:96A:UN:EAN005+4+12", // unknown parent level, duplicate SSCC
            "UCS+2+13", // BGM: no document number
            "UCS+3", // DTM
            "UCD+12+2:2", // impossible date: element 1 is position 2, after the tag
            "UCS+9", // GIN
            "UCD+12+3:1", // SSCC with a wrong check digit
            "UCS+14", // LIN
            "UCD+12+4:1", // GTIN typo
            "UCS+16+13", // LIN without an article
            "UCS+18+13", // LIN without a quantity
            "UCS+20+12", // CNT: wrong line count
            "UNT+14+1",
            "UNZ+1+CTL0000001");
  }

  @Test
  void namesEveryWrongAmountInAnInvoice() {
    assertThat(acknowledge(Samples.read("invoic/broken-amounts.edi")))
        .containsExactly(
            "UNB+UNOC:3+9520000000028:14+9520000000011:14+261215:1830+CTL0000001",
            "UNH+1+CONTRL:D:3:UN",
            "UCI+INV0000457+9520000000011:14+9520000000028:14+4",
            "UCM+1+INVOIC:D:96A:UN:EAN008+4",
            "UCS+16", // MOA: line amount
            "UCD+12+2:2",
            "UCS+28+13", // LIN without a quantity
            "UCS+35+13", // LIN without a delivery
            "UCS+43+12", // CNT: wrong line count
            "UCS+44", // MOA: total of the lines
            "UCD+12+2:2",
            "UCS+45", // MOA: total of the VAT
            "UCD+12+2:2",
            "UCS+46", // MOA: invoice total
            "UCD+12+2:2",
            "UCS+48", // MOA: taxable amount at 7 %
            "UCD+12+2:2",
            "UCS+49", // MOA: VAT at 7 %
            "UCD+12+2:2",
            "UNT+19+1",
            "UNZ+1+CTL0000001");
  }

  @Test
  void namesEveryWrongPlaceInTheStructure() {
    assertThat(acknowledge(Samples.read("desadv/broken-structure.edi")))
        .contains(
            "UCM+1+DESADV:D:96A:UN+4+29+UNT+2", // the segment count in UNT
            "UCS+3+15", // BGM after DTM
            "UCS+5+15", // NAD in the packing section
            "UCS+7", // QTY
            "UCD+37+2:2"); // letters in a number
  }

  @Test
  void namesANumberWithAnExponentAsTheWrongTypeOfCharacter() {
    String advice =
        Samples.read("desadv/two-pallets.edi").replace("QTY+12:480:PCE'", "QTY+12:1E9:PCE'");

    assertThat(acknowledge(advice)).contains("UCS+20", "UCD+37+2:2");
  }

  @Test
  void refusesAMessageTypeItDoesNotSupport() {
    assertThat(acknowledge(Samples.read("orders-not-supported.edi")))
        .contains(
            "UCI+ORD0000001+9520000000035:14+9520000000011:14+4",
            "UCM+1+ORDERS:D:96A:UN:EAN008+4+17+UNH");
  }

  @Test
  void reportsAnErrorInTheEnvelopeWithTheInterchange() {
    String wrongCount = Samples.read("desadv/two-pallets.edi").replace("UNZ+1", "UNZ+2");

    assertThat(acknowledge(wrongCount))
        .contains("UCI+DSP0000123+9520000000011:14+9520000000028:14+4+29+UNZ+2");
  }

  @Test
  void saysThatTheEndIsMissingRatherThanUnspecified() {
    String cutOff = Samples.read("desadv/two-pallets.edi").replace("UNZ+1+DSP0000123'", "");

    assertThat(acknowledge(cutOff))
        .contains("UCI+DSP0000123+9520000000011:14+9520000000028:14+4+13");
  }

  @Test
  void reportsAReusedControlReferenceAsADuplicate() {
    var interchange = read(Samples.read("desadv/two-pallets.edi"));
    var reused = Problem.general(Problem.CONTROL_REFERENCE_REUSED, "Already used");

    assertThat(segments(writer.write(interchange, List.of(reused), "CTL0000001", NOW)))
        .contains("UCI+DSP0000123+9520000000011:14+9520000000028:14+4+26");
  }

  @Test
  void namesOnlyTheMessagesWithProblems() {
    String sample = Samples.read("desadv/two-pallets.edi");
    String message = sample.substring(sample.indexOf("UNH+1"), sample.indexOf("UNZ+1"));
    String second =
        message
            .replace("UNH+1+", "UNH+2+")
            .replace("UNT+39+1", "UNT+39+2")
            .replace("QTY+12:480", "QTY+12:many");
    String both = sample.replace("UNZ+1", second + "UNZ+2");

    assertThat(acknowledge(both))
        .filteredOn(segment -> segment.startsWith("UCM"))
        .containsExactly("UCM+2+DESADV:D:96A:UN:EAN005+4");
  }

  @Test
  void marksTheAnswerToATestInterchangeAsATest() {
    String test =
        Samples.read("desadv/two-pallets.edi")
            .replace("+DSP0000123++DESADV'", "+DSP0000123++DESADV++++1'");

    assertThat(acknowledge(test).getFirst()).endsWith("+CTL0000001++++++1");
  }

  @Test
  void escapesDelimitersInThePartnersReferences() {
    String odd = Samples.read("desadv/two-pallets.edi").replace("DSP0000123", "A?+B?'C");

    assertThat(writer.write(read(odd), List.of(), "CTL0000001", NOW).orElseThrow())
        .contains("'UCI+A?+B?'C+9520000000011:14+");
  }

  @Test
  void answersEvenIfTheEnvelopeItRepeatsIsWrong() {
    String oddQualifier =
        Samples.read("desadv/two-pallets.edi").replace("+9520000000011:14+", "+9520000000011:999+");

    assertThat(acknowledge(oddQualifier))
        .contains("UCI+DSP0000123+9520000000011:999+9520000000028:14+4+12+UNB+3:2");
  }

  @Test
  void neverAnswersAContrlWithAContrl() {
    String contrl =
        String.join("'", acknowledge(Samples.read("desadv/two-pallets.edi"))).concat("'");

    assertThat(writer.write(read(contrl), List.of(), "CTL0000002", NOW)).isEmpty();
  }

  @Test
  void cannotAnswerWithoutASenderOrAReference() {
    String noSender =
        Samples.read("desadv/two-pallets.edi").replace("+9520000000011:14+9520000000028:14", "++X");

    assertThat(writer.write(read(noSender), List.of(), "CTL0000001", NOW)).isEmpty();
  }

  @Test
  void refusesTwoInterchangesUnderTheReferenceOfTheFirst() {
    String advice = Samples.read("desadv/two-pallets.edi");
    String second = advice.replace("DSP0000123", "DSP0000124");

    // Only the first can be named in UCI. It is refused, so the partner can't take the silence
    // about
    // the second for an acceptance of both.
    assertThat(acknowledge(advice + second))
        .contains("UCI+DSP0000123+9520000000011:14+9520000000028:14+4+18")
        .noneMatch(segment -> segment.contains("DSP0000124"));
  }

  /** The CONTRL for this interchange, one entry per segment, after checking it is valid itself. */
  private List<String> acknowledge(String edifact) {
    var conversion = converter.convert(edifact);
    var contrl =
        writer.write(
            conversion.interchange().orElseThrow(), conversion.problems(), "CTL0000001", NOW);
    // edifact/D3/CONTRL.xml in the test resources: the order of segments, lengths, code values;
    // and the envelope's counts and references
    assertThat(new EdifactReader(new MessageSchemas()).read(contrl.orElseThrow()).problems())
        .filteredOn(problem -> !problem.segmentTag().equals("UNB")) // repeats what the partner sent
        .isEmpty();
    return segments(contrl);
  }

  private Interchange read(String edifact) {
    return converter.convert(edifact).interchange().orElseThrow();
  }

  private static List<String> segments(Optional<String> contrl) {
    return List.of(contrl.orElseThrow().split("'"));
  }
}
