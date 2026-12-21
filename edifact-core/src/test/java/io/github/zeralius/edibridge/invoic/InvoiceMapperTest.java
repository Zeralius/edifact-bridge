package io.github.zeralius.edibridge.invoic;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.zeralius.edibridge.InboundConverter;
import io.github.zeralius.edibridge.InboundConverter.Conversion;
import io.github.zeralius.edibridge.Samples;
import io.github.zeralius.edibridge.document.Party;
import io.github.zeralius.edibridge.edifact.Problem;
import io.github.zeralius.edibridge.invoic.Invoice.Line;
import io.github.zeralius.edibridge.invoic.Invoice.VatRate;
import io.github.zeralius.edibridge.invoic.Invoice.VatTotal;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class InvoiceMapperTest {

  private static final String SAMPLE = Samples.read("invoic/two-rates.edi");

  private final InboundConverter converter = new InboundConverter();

  @Test
  void mapsTheHeader() {
    Invoice invoice = valid(SAMPLE);

    assertThat(invoice.messageReference()).isEqualTo("1");
    assertThat(invoice.number()).isEqualTo("INV-2026-0456");
    assertThat(invoice.invoiceDate()).isEqualTo("2026-12-16");
    assertThat(invoice.dueDate()).isEqualTo("2027-01-15");
    assertThat(invoice.currency()).isEqualTo("EUR");
    assertThat(invoice.deliveryNumbers()).containsExactly("DES-2026-0815");
    assertThat(invoice.orderNumbers()).containsExactly("PO-77812");
    assertThat(invoice.supplierVatNumber()).isEqualTo("DE000000000");
    assertThat(invoice.parties())
        .extracting(Party::role)
        .containsExactly(Party.Role.SUPPLIER, Party.Role.BUYER, Party.Role.INVOICEE);
  }

  @Test
  void mapsTheLines() {
    Invoice invoice = valid(SAMPLE);

    assertThat(invoice.lines()).hasSize(4);
    assertThat(invoice.lines().getFirst())
        .isEqualTo(
            new Line(
                1,
                "9521234000105",
                "ART-1001",
                "",
                "Haferflocken 500 g",
                new BigDecimal("480"),
                "PCE",
                new BigDecimal("7.9"),
                new BigDecimal("10"),
                new BigDecimal("379.20"),
                new VatRate(new BigDecimal("7"), "S"),
                List.of()));
    assertThat(invoice.lines().getLast().priceBasis()).isEqualTo("1");
  }

  @Test
  void mapsTheTotalsWithTheDecimalsOfTheCurrency() {
    Invoice invoice = valid(SAMPLE);

    assertThat(invoice.linesTotal()).isEqualTo("1580.60");
    assertThat(invoice.total()).isEqualTo("1694.72");
    assertThat(invoice.vatTotals())
        .containsExactly(
            new VatTotal(
                new VatRate(new BigDecimal("7"), "S"),
                new BigDecimal("1551.60"),
                new BigDecimal("108.61")),
            new VatTotal(
                new VatRate(new BigDecimal("19"), "S"),
                new BigDecimal("29.00"),
                new BigDecimal("5.51")));
  }

  @Test
  void findsEverythingThatDoesNotAddUp() {
    Conversion conversion = converter.convert(Samples.read("invoic/broken-amounts.edi"));

    assertThat(conversion.problems())
        .extracting(Problem::code, Problem::segmentTag, Problem::segmentPosition)
        .containsExactlyInAnyOrder(
            problem("LINE_AMOUNT_MISMATCH", "MOA", 16),
            problem("MISSING_QUANTITY", "LIN", 28),
            problem("MISSING_DELIVERY_REFERENCE", "LIN", 35),
            problem("LINE_COUNT_MISMATCH", "CNT", 43),
            problem("LINES_TOTAL_MISMATCH", "MOA", 44),
            problem("VAT_TOTAL_MISMATCH", "MOA", 45),
            problem("INVOICE_TOTAL_MISMATCH", "MOA", 46),
            problem("TAXABLE_AMOUNT_MISMATCH", "MOA", 48),
            problem("VAT_AMOUNT_MISMATCH", "MOA", 49));
    assertThat(conversion.problems())
        .filteredOn(problem -> problem.code().equals("LINE_AMOUNT_MISMATCH"))
        .singleElement()
        .satisfies(problem -> {
          assertThat(problem.detail())
              .isEqualTo("Line 1: 480 x 7.9 per 10 comes to 379.20, but the message says 397.20");
          assertThat(problem.location())
              .isEqualTo("message 1, MOA (segment 16), element 1, component 2");
        });
  }

  /** 3 x 0.335 is 1.005: 1.00 and 1.01 are both that amount, rounded. */
  @ParameterizedTest
  @CsvSource({"0.99,false", "1.00,true", "1.01,true", "1.02,false"})
  void takesAnAmountRoundedEitherWay(String amount, boolean accepted) {
    String vat = "0.07"; // 7 % of any of them
    String invoice = oneLine("3", "0.335", "1", amount, "7", "S", vat, total(amount, vat));

    assertThat(converter.convert(invoice).valid()).isEqualTo(accepted);
  }

  @Test
  void doesNotTurnPricesIntoBinaryFractions() {
    // With double, 3 x 1.1 is 3.3000000000000003 and 0.1 + 0.2 is not 0.3
    assertThat(valid(oneLine("3", "1.1", "1", "3.30", "19", "S", "0.63", "3.93")).total())
        .isEqualTo("3.93");
    // A price per 3 has no finite decimal result: 100 x 1 / 3
    assertThat(valid(oneLine("100", "1", "3", "33.33", "19", "S", "6.33", "39.66")).total())
        .isEqualTo("39.66");
  }

  @Test
  void readsACommaAsTheDecimalMark() {
    String withCommas =
        SAMPLE.replace("UNA:+.? '", "UNA:+,? '").replaceAll("(?<=[0-9])\\.(?=[0-9])", ",");

    assertThat(valid(withCommas).total()).isEqualTo("1694.72");
  }

  @Test
  void treatsARateTheSameHoweverItIsWritten() {
    Invoice invoice = valid(SAMPLE.replaceFirst(":::19\\+S", ":::19.00+S"));

    assertThat(invoice.lines().getLast().vat().percent()).isEqualTo("19");
  }

  @Test
  void takesOneRateForTheWholeInvoiceFromTheHeader() {
    String invoice =
        oneLine("2", "5", "1", "10", "19", "S", "1.9", "11.9")
            .replaceFirst("TAX\\+7\\+VAT\\+\\+\\+:::19\\+S'\n", "")
            .replace("CUX+", "TAX+7+VAT+++:::19+S'\nCUX+");

    assertThat(valid(invoice).lines().getFirst().vat())
        .isEqualTo(new VatRate(new BigDecimal("19"), "S"));
  }

  @Test
  void needsNoRateWhereThereIsNoVat() {
    assertThat(valid(oneLine("2", "5", "1", "10", "", "E", "0", "10")).vatTotals().getFirst().tax())
        .isEqualTo("0.00");
    assertThat(codes(oneLine("2", "5", "1", "10", "", "S", "0", "10")))
        .containsOnly("INVALID_VAT_RATE");
  }

  @Test
  void collectsTheDeliveriesOfSeveralLinesOnce() {
    String invoice =
        SAMPLE
            .replace("RFF+AAK:DES-2026-0815'\n", "")
            .replace("PRI+AAA:7.9::NTP:10:PCE'", "PRI+AAA:7.9::NTP:10:PCE'\nRFF+AAK:DES-1'")
            .replace("PRI+AAA:1.15::NTP'", "PRI+AAA:1.15::NTP'\nRFF+DQ:DES-2'")
            .replace("PRI+AAA:2.49::NTP'", "PRI+AAA:2.49::NTP'\nRFF+AAK:DES-1'\nRFF+DQ:PAPER-9'")
            .replace("PRI+AAA:14.5::NTP'", "PRI+AAA:14.5::NTP'\nRFF+DQ:DES-2'")
            .replace("UNT+52+1'", "UNT+56+1'");

    assertThat(valid(invoice).deliveryNumbers()).containsExactly("DES-1", "DES-2");
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      quoteCharacter = '"',
      value = {
        "BGM+380+|BGM+381+|UNSUPPORTED_DOCUMENT",
        "INV-2026-0456+9'|INV-2026-0456+5'|UNSUPPORTED_FUNCTION",
        "INV-2026-0456+9'|+9'|MISSING_DOCUMENT_NUMBER",
        "DTM+137:|DTM+35:|MISSING_DATE",
        "DTM+13:20270115|DTM+13:20270230|INVALID_DATE",
        "CUX+2:EUR|CUX+3:EUR|MISSING_CURRENCY",
        "CUX+2:EUR|CUX+2:EUX|INVALID_CURRENCY",
        "MOA+203:276'|MOA+203:276:USD'|CURRENCY_MISMATCH",
        "MOA+203:276'|MOA+203:276.001'|INVALID_AMOUNT",
        "MOA+203:276'|MOA+66:276'|MISSING_AMOUNT",
        "MOA+79:1580.6'|MOA+86:1580.6'|MISSING_AMOUNT",
        "PRI+AAA:1.15|PRI+AAB:1.15|MISSING_PRICE",
        ":10:PCE'|:0:PCE'|INVALID_PRICE_BASIS",
        "RFF+AAK:DES-2026-0815'|RFF+IV:DES-2026-0815'|MISSING_DELIVERY_REFERENCE",
        "MOA+124:114.12'|MOA+9:1000'|UNSUPPORTED_PREPAYMENT",
        "MOA+124:114.12'|MOA+124:114.13'|VAT_TOTAL_MISMATCH",
      })
  void refusesWhatItCannotTake(String original, String changed, String code) {
    assertThat(SAMPLE).contains(original);

    assertThat(codes(SAMPLE.replace(original, changed))).containsOnly(code);
  }

  @Test
  void refusesAnAllowanceOnTheWholeInvoiceInsteadOfIgnoringIt() {
    String invoice =
        SAMPLE.replace("LIN+1+", "ALC+A'\nMOA+204:10'\nLIN+1+").replace("UNT+52+1'", "UNT+54+1'");

    assertThat(codes(invoice)).containsExactly("UNSUPPORTED_ALLOWANCE");
  }

  @Test
  void missesTheVatTotalOfARate() {
    String invoice =
        SAMPLE
            .replace("TAX+7+VAT+++:::19+S'\nMOA+125:29'\nMOA+124:5.51'\n", "")
            .replace("MOA+124:114.12'\n", "")
            .replace("MOA+77:1694.72'", "MOA+77:1689.21'")
            .replace("UNT+52+1'", "UNT+48+1'");

    assertThat(codes(invoice)).containsExactly("MISSING_VAT_TOTAL");
  }

  @ParameterizedTest
  @ValueSource(strings = {"1E3", "-7", "seven", "1000"})
  void refusesARateThatIsNone(String rate) {
    assertThat(codes(oneLine("2", "5", "1", "10", rate, "S", "0.7", "10.7")))
        .contains("INVALID_VAT_RATE");
  }

  @Test
  void countsInTheCurrencysOwnSmallestUnit() {
    // Yen have no decimals: 3 x 33.5 is 100.5, and the VAT 10.1
    String yen = oneLine("3", "33.5", "1", "101", "10", "S", "10", "111").replace("EUR", "JPY");

    assertThat(valid(yen).total()).isEqualTo("111");
    assertThat(codes(yen.replace("MOA+203:101'", "MOA+203:101.5'")))
        .containsExactly("INVALID_AMOUNT");
  }

  @Test
  void refusesAVatRateThatIsSummedUpTwice() {
    // The 7 % group twice: each copy matches the lines, so only counting them shows the mistake
    String twice =
        SAMPLE
            .replace("MOA+124:114.12'\n", "")
            .replace("MOA+77:1694.72'", "MOA+77:1803.33'")
            .replace(
                "MOA+124:5.51'",
                "MOA+124:5.51'\nTAX+7+VAT+++:::7+S'\nMOA+125:1551.6'\nMOA+124:108.61'")
            .replace("UNT+52+1'", "UNT+54+1'");

    assertThat(codes(twice)).containsExactly("DUPLICATE_VAT_TOTAL");
    assertThat(
            codes(
                twice
                    .replace("MOA+79:1580.6'", "MOA+79:1580.6'\nMOA+124:222.73'")
                    .replace("UNT+54+1'", "UNT+55+1'")))
        .containsExactly("DUPLICATE_VAT_TOTAL");
  }

  @ParameterizedTest
  @CsvSource({
    "MOA+77:1694.72', MOA+77:1694.72'|MOA+77:1.00'",
    "MOA+79:1580.6', MOA+79:1580.6'|MOA+79:1.00'",
    "MOA+125:29', MOA+125:29'|MOA+125:1.00'",
    "MOA+203:276', MOA+203:276'|MOA+203:1.00'",
    "QTY+47:240:PCE', QTY+47:240:PCE'|QTY+47:1:PCE'",
    "PRI+AAA:1.15::NTP', PRI+AAA:1.15::NTP'|PRI+AAA:9.99::NTP'",
    "MOA+124:5.51', MOA+124:5.51'|MOA+124:1.00'",
    "CUX+2:EUR:4', CUX+2:EUR:4'|CUX+2:USD:4'"
  })
  void refusesWhatOnlyCountsOnceButIsSentTwice(String once, String twice) {
    String sent = SAMPLE.replace(once, twice.replace("|", "\n")).replace("UNT+52+1'", "UNT+53+1'");

    assertThat(codes(sent)).contains("DUPLICATE_VALUE");
  }

  @ParameterizedTest
  @ValueSource(strings = {"MOA+203:1E999999999'", "MOA+203:3792E-1'", "MOA+203:379.2E0'"})
  @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  void refusesAnAmountWithAnExponent(String amount) {
    assertThat(codes(SAMPLE.replace("MOA+203:379.2'", amount))).contains("INVALID_NUMBER");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "QTY+47:1E99999999:PCE'",
        "PRI+AAA:7.9::NTP:1E9:PCE'",
        "PRI+AAA:79E-1::NTP:10:PCE'"
      })
  @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  void refusesAQuantityOrPriceWithAnExponent(String segment) {
    String sent =
        segment.startsWith("QTY")
            ? SAMPLE.replace("QTY+47:480:PCE'", segment)
            : SAMPLE.replace("PRI+AAA:7.9::NTP:10:PCE'", segment);

    assertThat(codes(sent)).contains("INVALID_NUMBER");
  }

  @ParameterizedTest
  @CsvSource({
    "QTY+47:480:PCE', QTY+47:-480:PCE', INVALID_QUANTITY",
    "PRI+AAA:7.9::NTP:10:PCE', PRI+AAA:-7.9::NTP:10:PCE', INVALID_PRICE"
  })
  void refusesANegativeQuantityOrPrice(String original, String negative, String code) {
    // -480 x -7.9 per 10 would still come to 379.20
    assertThat(codes(SAMPLE.replace(original, negative))).contains(code);
  }

  /** The smallest invoice: one line at one rate. */
  private static String oneLine(
      String quantity,
      String price,
      String basis,
      String amount,
      String rate,
      String category,
      String vat,
      String total) {
    return """
    UNA:+.? '
    UNB+UNOC:3+9520000000011:14+9520000000028:14+261216:0730+INV0000900++INVOIC'
    UNH+1+INVOIC:D:96A:UN'
    BGM+380+INV-2026-0900+9'
    DTM+137:20261216:102'
    RFF+AAK:DES-2026-0900'
    CUX+2:EUR:4'
    LIN+1++9521234000105:SRV'
    QTY+47:%s:PCE'
    MOA+203:%s'
    PRI+AAA:%s::NTP:%s'
    TAX+7+VAT+++:::%s+%s'
    UNS+S'
    MOA+79:%s'
    MOA+77:%s'
    TAX+7+VAT+++:::%s+%s'
    MOA+125:%s'
    MOA+124:%s'
    UNT+17+1'
    UNZ+1+INV0000900'
    """
        .formatted(
            quantity, amount, price, basis, rate, category, amount, total, rate, category, amount,
            vat);
  }

  private static String total(String amount, String vat) {
    return new BigDecimal(amount).add(new BigDecimal(vat)).toPlainString();
  }

  private static org.assertj.core.groups.Tuple problem(String code, String tag, int position) {
    return org.assertj.core.groups.Tuple.tuple(code, tag, position);
  }

  private List<String> codes(String edifact) {
    return converter.convert(edifact).problems().stream().map(Problem::code).toList();
  }

  private Invoice valid(String edifact) {
    Conversion conversion = converter.convert(edifact);
    assertThat(conversion.problems()).isEmpty();
    assertThat(conversion.invoices()).hasSize(1);
    return conversion.invoices().getFirst();
  }
}
