package io.github.zeralius.edibridge.desadv;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.zeralius.edibridge.InboundConverter;
import io.github.zeralius.edibridge.InboundConverter.Conversion;
import io.github.zeralius.edibridge.Samples;
import io.github.zeralius.edibridge.desadv.DespatchAdvice.Line;
import io.github.zeralius.edibridge.desadv.DespatchAdvice.MessageFunction;
import io.github.zeralius.edibridge.desadv.DespatchAdvice.PackingLevel;
import io.github.zeralius.edibridge.desadv.DespatchAdvice.Transport;
import io.github.zeralius.edibridge.document.Party;
import io.github.zeralius.edibridge.edifact.Problem;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DespatchAdviceMapperTest {

  private final InboundConverter converter = new InboundConverter();

  @Test
  void mapsTheHeader() {
    DespatchAdvice advice = valid("desadv/two-pallets.edi");

    assertThat(advice.messageReference()).isEqualTo("1");
    assertThat(advice.number()).isEqualTo("DES-2026-0815");
    assertThat(advice.function()).isEqualTo(MessageFunction.ORIGINAL);
    assertThat(advice.documentDate()).isEqualTo("2026-12-14");
    assertThat(advice.despatchDate()).isEqualTo("2026-12-14T08:00");
    assertThat(advice.estimatedDelivery()).isEqualTo("2026-12-15");
    assertThat(advice.orderNumbers()).containsExactly("PO-77812");
  }

  @Test
  void mapsThePartiesAndTheCarrier() {
    DespatchAdvice advice = valid("desadv/two-pallets.edi");

    assertThat(advice.parties())
        .extracting(Party::role)
        .containsExactly(Party.Role.SUPPLIER, Party.Role.BUYER, Party.Role.DELIVERY_PARTY);
    assertThat(advice.parties().getLast())
        .isEqualTo(
            new Party(
                Party.Role.DELIVERY_PARTY,
                "DP",
                "9520000000028",
                "9",
                "Beispiel Logistik GmbH",
                "Lagerweg 5",
                "67890",
                "Probedorf",
                "DE"));
    assertThat(advice.transport())
        .isEqualTo(new Transport("12", "TRIP-4471", "30", "9520000000042", "Spedition Probe KG"));
  }

  @Test
  void mapsThePackingHierarchyWithItsLabels() {
    DespatchAdvice advice = valid("desadv/two-pallets.edi");

    assertThat(advice.packingLevels())
        .extracting(PackingLevel::id, PackingLevel::parentId)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("1", ""),
            org.assertj.core.groups.Tuple.tuple("2", "1"),
            org.assertj.core.groups.Tuple.tuple("3", "1"));
    PackingLevel shipment = advice.packingLevels().getFirst();
    assertThat(shipment.packages().getFirst().count()).isEqualTo(2);
    assertThat(shipment.packages().getFirst().typeCode()).isEqualTo("201");
    assertThat(advice.packingLevels().get(1).packages().getFirst().ssccs())
        .containsExactly("395200000000000012");
    assertThat(advice.packingLevels().get(2).packages().getFirst().ssccs())
        .containsExactly("395200000000000029");
  }

  @Test
  void mapsTheLines() {
    DespatchAdvice advice = valid("desadv/two-pallets.edi");

    assertThat(advice.lines()).hasSize(3);
    assertThat(advice.lines().getFirst())
        .isEqualTo(
            new Line(
                1,
                "9521234000105",
                "ART-1001",
                "",
                "B26-117",
                "Haferflocken 500 g",
                new BigDecimal("480"),
                "PCE",
                "2027-06-30",
                "PO-77812",
                "10"));
    assertThat(advice.packingLevels().get(2).lines())
        .extracting(Line::description)
        .containsExactly("Sonnenblumenoel 1 l");
  }

  @Test
  void readsReplacementsAndCancellations() {
    String sample = Samples.read("desadv/two-pallets.edi");

    assertThat(
            valid(sample.replace("BGM+351+DES-2026-0815+9'", "BGM+351+DES-2026-0815+5'"), true)
                .function())
        .isEqualTo(MessageFunction.REPLACE);
    assertThat(
            valid(sample.replace("BGM+351+DES-2026-0815+9'", "BGM+351+DES-2026-0815+1'"), true)
                .function())
        .isEqualTo(MessageFunction.CANCEL);
  }

  @Test
  void findsWhatIsWrongWithTheContent() {
    Conversion conversion = converter.convert(Samples.read("desadv/broken-content.edi"));

    assertThat(conversion.valid()).isFalse();
    assertThat(conversion.problems())
        .extracting(Problem::code)
        .containsExactlyInAnyOrder(
            "MISSING_DOCUMENT_NUMBER",
            "INVALID_DATE",
            "INVALID_SSCC",
            "DUPLICATE_SSCC",
            "UNKNOWN_PARENT_LEVEL",
            "INVALID_GTIN",
            "MISSING_ITEM_ID",
            "MISSING_QUANTITY",
            "LINE_COUNT_MISMATCH");
    assertThat(conversion.problems()).allMatch(problem -> problem.messageReference().equals("1"));
  }

  @Test
  void pointsAtTheSegmentAndElement() {
    Conversion conversion = converter.convert(Samples.read("desadv/broken-content.edi"));

    assertThat(conversion.problems())
        .filteredOn(problem -> problem.code().equals("INVALID_GTIN"))
        .singleElement()
        .satisfies(problem -> {
          assertThat(problem.segmentTag()).isEqualTo("LIN");
          assertThat(problem.segmentPosition()).isEqualTo(14);
          assertThat(problem.elementPosition()).isEqualTo(3);
          assertThat(problem.detail()).contains("9521234000106");
        });
    assertThat(conversion.problems())
        .filteredOn(problem -> problem.code().equals("LINE_COUNT_MISMATCH"))
        .singleElement()
        .extracting(Problem::detail)
        .isEqualTo("CNT says 5 lines, the message has 3");
  }

  @Test
  void wantsBgmRightAfterUnh() {
    Conversion conversion = converter.convert(Samples.read("desadv/broken-structure.edi"));

    assertThat(conversion.problems())
        .extracting(Problem::code)
        .contains("SEGMENT_NOT_IN_PROPER_SEQUENCE");
  }

  @Test
  void refusesAnUnsupportedMessageFunction() {
    String sample =
        Samples.read("desadv/two-pallets.edi")
            .replace("BGM+351+DES-2026-0815+9'", "BGM+351+DES-2026-0815+7'");

    assertThat(converter.convert(sample).problems())
        .extracting(Problem::code)
        .containsExactly("UNSUPPORTED_FUNCTION");
  }

  @Test
  void acceptsACommaAsTheDecimalMark() {
    String sample =
        Samples.read("desadv/two-pallets.edi")
            .replace("UNA:+.? '", "UNA:+,? '")
            .replace("QTY+12:480:PCE'", "QTY+12:12,5:KGM'");

    assertThat(valid(sample, true).lines().getFirst().quantity()).isEqualByComparingTo("12.5");
  }

  @ParameterizedTest
  @ValueSource(strings = {"1E9", "1E999999", "48E1", "4800E-1"})
  @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  void refusesAQuantityWithAnExponent(String quantity) {
    String sample =
        Samples.read("desadv/two-pallets.edi")
            .replace("QTY+12:480:PCE'", "QTY+12:" + quantity + ":PCE'");

    assertThat(converter.convert(sample).problems())
        .extracting(Problem::code)
        .containsExactly("INVALID_NUMBER");
  }

  @ParameterizedTest
  @ValueSource(strings = {"-480", "-0.5"})
  void refusesANegativeQuantity(String quantity) {
    String sample =
        Samples.read("desadv/two-pallets.edi")
            .replace("QTY+12:480:PCE'", "QTY+12:" + quantity + ":PCE'");

    assertThat(converter.convert(sample).problems())
        .extracting(Problem::code)
        .containsExactly("INVALID_QUANTITY");
  }

  @Test
  @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  void refusesAPackageCountWithAnExponent() {
    String sample =
        Samples.read("desadv/two-pallets.edi").replace("PAC+2++201'", "PAC+2E999999++201'");

    assertThat(converter.convert(sample).problems())
        .extracting(Problem::code)
        .contains("INVALID_NUMBER");
  }

  private DespatchAdvice valid(String sampleName) {
    return valid(Samples.read(sampleName), true);
  }

  private DespatchAdvice valid(String edifact, boolean expectValid) {
    Conversion conversion = converter.convert(edifact);
    if (expectValid) {
      assertThat(conversion.problems()).isEmpty();
    }
    return conversion.despatchAdvices().getFirst();
  }
}
