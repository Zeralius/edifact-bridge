package io.github.zeralius.edibridge.edifact;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.zeralius.edibridge.Samples;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class EdifactReaderTest {

  private final EdifactReader reader = new EdifactReader(new MessageSchemas());

  private static final String ADVICE = Samples.read("desadv/two-pallets.edi");

  @Test
  void refusesTwoInterchangesInOneInput() {
    String second = ADVICE.replace("DSP0000123", "DSP0000124").replace("DES-2026-0815", "DES-2");

    ReadResult result = reader.read(ADVICE + second);

    assertThat(result.problems())
        .extracting(Problem::code)
        .containsExactly("MORE_THAN_ONE_INTERCHANGE");
    assertThat(result.problems().getFirst().detail()).contains("DSP0000123", "DSP0000124");
    Interchange interchange = result.interchange().orElseThrow();
    assertThat(interchange.controlReference()).isEqualTo("DSP0000123"); // the first one
  }

  @Test
  void doesNotLetASecondTestInterchangeMakeTheFirstOneATest() {
    String test = ADVICE.replace("DSP0000123", "DSP0000124").replace("++DESADV'", "++DESADV++++1'");

    ReadResult result = reader.read(ADVICE + test);

    assertThat(result.interchange().orElseThrow().test()).isFalse();
    assertThat(result.problems()).extracting(Problem::code).contains("MORE_THAN_ONE_INTERCHANGE");
  }

  @ParameterizedTest
  @ValueSource(strings = {"1E9", "1E-9", "48E1"})
  void reportsANumberWithAnExponent(String quantity) {
    ReadResult result =
        reader.read(ADVICE.replace("QTY+12:480:PCE'", "QTY+12:" + quantity + ":PCE'"));

    assertThat(result.problems())
        .singleElement()
        .satisfies(problem -> {
          assertThat(problem.code()).isEqualTo("INVALID_NUMBER");
          assertThat(problem.segmentTag()).isEqualTo("QTY");
          assertThat(problem.elementPosition()).isEqualTo(1);
          assertThat(problem.componentPosition()).isEqualTo(2);
        });
  }

  @Test
  void readsTheEnvelope() {
    ReadResult result = reader.read(Samples.read("desadv/two-pallets.edi"));

    assertThat(result.problems()).isEmpty();
    Interchange interchange = result.interchange().orElseThrow();
    assertThat(interchange.syntax()).isEqualTo("UNOC:3");
    assertThat(interchange.sender()).isEqualTo(new Interchange.Party("9520000000011", "14"));
    assertThat(interchange.recipient()).isEqualTo(new Interchange.Party("9520000000028", "14"));
    assertThat(interchange.preparedAt()).isEqualTo(LocalDateTime.of(2026, 12, 14, 9, 15));
    assertThat(interchange.controlReference()).isEqualTo("DSP0000123");
    assertThat(interchange.test()).isFalse();

    Message message = interchange.messages().getFirst();
    assertThat(message.reference()).isEqualTo("1");
    assertThat(message.type()).isEqualTo("DESADV");
    assertThat(message.directory()).isEqualTo("D96A");
    assertThat(message.agency()).isEqualTo("UN");
    assertThat(message.associationCode()).isEqualTo("EAN005");
  }

  @Test
  void buildsTheSegmentGroupsFromTheSchema() {
    Message message =
        reader
            .read(Samples.read("desadv/two-pallets.edi"))
            .interchange()
            .orElseThrow()
            .messages()
            .getFirst();

    assertThat(message.segment("BGM").orElseThrow().value(2)).isEqualTo("DES-2026-0815");
    assertThat(message.segments("DTM")).hasSize(3);
    assertThat(message.groups("SG2")).hasSize(3);
    // three packing levels: the shipment and two pallets
    assertThat(message.groups("SG10")).hasSize(3);
    SegmentGroup firstPallet = message.groups("SG10").get(1);
    assertThat(firstPallet.trigger().value(1)).isEqualTo("2");
    assertThat(firstPallet.trigger().value(2)).isEqualTo("1");
    assertThat(firstPallet.groups("SG15")).hasSize(2);
    assertThat(firstPallet.groups("SG11").getFirst().groups("SG13").getFirst().groups("SG14"))
        .hasSize(1);
  }

  @Test
  void numbersSegmentsFromTheMessageHeader() {
    Message message =
        reader
            .read(Samples.read("desadv/two-pallets.edi"))
            .interchange()
            .orElseThrow()
            .messages()
            .getFirst();

    assertThat(message.segment("BGM").orElseThrow().position()).isEqualTo(2);
    assertThat(message.segment("CNT").orElseThrow().position()).isEqualTo(38);
  }

  @Test
  void readsComponentsAndMissingValues() {
    Message message =
        reader
            .read(Samples.read("desadv/two-pallets.edi"))
            .interchange()
            .orElseThrow()
            .messages()
            .getFirst();
    Segment supplier = message.groups("SG2").getFirst().trigger();

    assertThat(supplier.value(1)).isEqualTo("SU");
    assertThat(supplier.value(2, 1)).isEqualTo("9520000000011");
    assertThat(supplier.value(2, 2)).isEmpty();
    assertThat(supplier.value(2, 3)).isEqualTo("9");
    assertThat(supplier.value(4)).isEqualTo("Musterwerk Lebensmittel GmbH");
    assertThat(supplier.value(42, 7)).isEmpty();
  }

  @Test
  void reportsStructureAndDataErrorsWithTheirPlace() {
    ReadResult result = reader.read(Samples.read("desadv/broken-structure.edi"));

    assertThat(result.valid()).isFalse();
    assertThat(result.problems())
        .extracting(Problem::code)
        .contains("CONTROL_COUNT_DOES_NOT_MATCH_ACTUAL_COUNT", "INVALID_CHARACTER_DATA");
    assertThat(result.problems())
        .filteredOn(problem -> problem.code().equals("INVALID_CHARACTER_DATA"))
        .singleElement()
        .satisfies(problem -> {
          assertThat(problem.messageReference()).isEqualTo("1");
          assertThat(problem.segmentTag()).isEqualTo("QTY");
          assertThat(problem.segmentPosition()).isEqualTo(7);
          assertThat(problem.elementPosition()).isEqualTo(1);
          assertThat(problem.componentPosition()).isEqualTo(2);
          assertThat(problem.location())
              .isEqualTo("message 1, QTY (segment 7), element 1, component 2");
          assertThat(problem.detail())
              .isEqualTo("Invalid character data (data element 6060): 'ABC'");
        });
  }

  @Test
  void reportsASegmentOutOfSequence() {
    ReadResult result = reader.read(Samples.read("desadv/broken-structure.edi"));

    assertThat(result.problems())
        .filteredOn(problem -> problem.segmentTag().equals("NAD"))
        .singleElement()
        .satisfies(problem -> {
          assertThat(problem.code()).isEqualTo("UNEXPECTED_SEGMENT");
          assertThat(problem.segmentPosition()).isEqualTo(5);
        });
  }

  @Test
  void reportsAMissingMandatorySegmentAndAnUnknownOne() {
    String sample =
        Samples.read("desadv/two-pallets.edi")
            .replace("BGM+351+DES-2026-0815+9'", "")
            .replace("CNT+2:3'", "XYZ+1'\nCNT+2:3'");

    assertThat(reader.read(sample).problems())
        .extracting(Problem::code, Problem::segmentTag)
        .containsExactlyInAnyOrder(
            org.assertj.core.groups.Tuple.tuple("SEGMENT_NOT_IN_DEFINED_TRANSACTION_SET", "XYZ"),
            org.assertj.core.groups.Tuple.tuple("MANDATORY_SEGMENT_MISSING", "BGM"));
  }

  @Test
  void reportsAnElementThatIsTooLong() {
    String sample = Samples.read("desadv/two-pallets.edi").replace("DES-2026-0815", "X".repeat(36));

    assertThat(reader.read(sample).problems())
        .singleElement()
        .satisfies(problem -> {
          assertThat(problem.code()).isEqualTo("DATA_ELEMENT_TOO_LONG");
          assertThat(problem.location()).isEqualTo("message 1, BGM (segment 2), element 2");
        });
  }

  @Test
  void checksTheEnvelopeOfAMessageItDoesNotSupport() {
    ReadResult result = reader.read(Samples.read("orders-not-supported.edi"));

    assertThat(result.interchange()).isPresent();
    assertThat(result.problems())
        .singleElement()
        .satisfies(problem -> {
          assertThat(problem.code()).isEqualTo("UNSUPPORTED_MESSAGE");
          assertThat(problem.detail()).contains("ORDERS");
        });
  }

  @Test
  void refusesInputThatIsNotEdifact() {
    ReadResult result = reader.read("Dear supplier, please find our delivery attached.");

    assertThat(result.interchange()).isEmpty();
    assertThat(result.problems()).extracting(Problem::code).containsExactly("NOT_EDIFACT");
  }

  @Test
  void reportsAMissingInterchangeTrailer() {
    String withoutTrailer = Samples.read("desadv/two-pallets.edi").replace("UNZ+1+DSP0000123'", "");

    ReadResult result = reader.read(withoutTrailer);

    assertThat(result.interchange()).isPresent();
    assertThat(result.problems()).extracting(Problem::code).contains("NO_TRAILER");
  }

  @Test
  void readsWithoutAServiceStringAdvice() {
    String withoutUna = Samples.read("desadv/two-pallets.edi").replace("UNA:+.? '", "").strip();

    assertThat(reader.read(withoutUna).valid()).isTrue();
  }

  @Test
  void keepsDelimitersThatAreEscapedWithTheReleaseCharacter() {
    String escaped =
        Samples.read("desadv/two-pallets.edi")
            .replace("Musterwerk Lebensmittel GmbH", "Muster?+Werk?'s Lebensmittel?: 50?? off");

    Interchange interchange = reader.read(escaped).interchange().orElseThrow();
    Segment supplier = interchange.messages().getFirst().groups("SG2").getFirst().trigger();

    assertThat(supplier.value(4)).isEqualTo("Muster+Werk's Lebensmittel: 50? off");
  }

  @Test
  void usesTheDelimitersFromTheServiceStringAdvice() {
    // Same interchange with other delimiters: component *, element |, segment terminator !
    String other =
        Samples.read("desadv/two-pallets.edi")
            .replace("UNA:+.? '", "UNA*|.? !")
            .replace(':', '*')
            .replace('+', '|')
            .replace('\'', '!');

    ReadResult result = reader.read(other);

    assertThat(result.problems()).isEmpty();
    Segment supplier =
        result.interchange().orElseThrow().messages().getFirst().groups("SG2").getFirst().trigger();
    assertThat(supplier.value(2, 1)).isEqualTo("9520000000011");
  }
}
