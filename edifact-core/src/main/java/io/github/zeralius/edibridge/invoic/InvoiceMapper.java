package io.github.zeralius.edibridge.invoic;

import io.github.zeralius.edibridge.document.DocumentReader;
import io.github.zeralius.edibridge.document.DocumentReader.ArticleNumbers;
import io.github.zeralius.edibridge.edifact.EdifactNumbers;
import io.github.zeralius.edibridge.edifact.Message;
import io.github.zeralius.edibridge.edifact.Problem;
import io.github.zeralius.edibridge.edifact.Segment;
import io.github.zeralius.edibridge.edifact.SegmentContainer;
import io.github.zeralius.edibridge.edifact.SegmentGroup;
import io.github.zeralius.edibridge.invoic.Invoice.Line;
import io.github.zeralius.edibridge.invoic.Invoice.VatRate;
import io.github.zeralius.edibridge.invoic.Invoice.VatTotal;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Turns an INVOIC message, already checked against the D.96A schema, into an {@link Invoice}, and
 * calculates it again.
 *
 * <ul>
 *   <li>Quantity times price is the line amount. The line amounts add up to their total.
 *   <li>For each VAT rate, the line amounts add up to the taxable amount, and the rate of that is
 *       the VAT.
 *   <li>The lines and the VAT add up to the invoice total.
 *   <li>Every line belongs to a delivery. Whether the warehouse knows it is not checked here.
 * </ul>
 *
 * <p>Sums have to be exact. A product has to be the exact result rounded to a cent, up or down:
 * that is less than one cent away from it.
 */
public final class InvoiceMapper {

  /** INVOIC in D.96A: the message type and directory this mapper reads. */
  public static final String TYPE = "INVOIC";

  public static final String DIRECTORY = "D96A";

  /** Categories (5305) that need no rate because there is no VAT: reverse charge, exempt, ... */
  private static final Set<String> WITHOUT_VAT = Set.of("B", "E", "G", "O", "Z");

  private static final Pattern PERCENT = Pattern.compile("\\d{1,3}([.,]\\d{1,6})?");
  private static final BigDecimal HUNDRED = new BigDecimal(100);

  /** The result: the invoice, and everything wrong with it. Empty problems means usable. */
  public record Mapped(Invoice invoice, List<Problem> problems) {

    public Mapped {
      problems = List.copyOf(problems);
    }
  }

  private InvoiceMapper() {}

  public static Mapped map(Message message) {
    return new Run(message).map();
  }

  /** An amount and the MOA segment it is in. */
  private record Amount(Segment segment, BigDecimal value) {}

  /** One mapping, collecting problems as it goes. */
  private static final class Run {

    private final Message message;
    private final DocumentReader reader;
    private String currency = "";
    private int decimals = 2;

    Run(Message message) {
      this.message = message;
      this.reader = new DocumentReader(message);
    }

    Mapped map() {
      Segment bgm = reader.header();
      checkHeader(bgm);
      readCurrency(bgm);
      List<Segment> references = triggers(message, "SG1");
      List<String> deliveries = deliveryNumbers(references);
      VatRate commonRate =
          once(vatSegments(message, "SG6"), "the VAT rate for every line")
              .map(this::rate)
              .orElse(null);
      List<Line> lines =
          message.groups("SG25").stream()
              .map(sg25 -> line(sg25, commonRate, deliveries.isEmpty()))
              .toList();
      if (lines.isEmpty()) {
        reader.report(Problem.general("NO_LINES", "The invoice has no lines (LIN)"));
      }
      reader.checkLineCount(lines.size());

      List<Segment> totals = triggers(message, "SG48");
      Optional<Amount> linesTotal = required(totals, "79", null, "the total of the lines");
      Optional<Amount> total = required(totals, "77", null, "the invoice total");
      List<VatTotal> vatTotals = checkTotals(lines, totals, linesTotal, total);
      var invoice =
          new Invoice(
              message.reference(),
              bgm.value(2),
              reader.date(message, "137"),
              message.groups("SG8").stream()
                  .map(sg8 -> reader.date(sg8, "13"))
                  .filter(date -> !date.isEmpty())
                  .findFirst()
                  .orElse(""),
              currency,
              Stream.concat(
                      deliveries.stream(),
                      lines.stream().flatMap(line -> line.deliveryNumbers().stream()))
                  .distinct()
                  .toList(),
              numbers(references, "ON"),
              message.groups("SG2").stream()
                  .filter(sg2 -> sg2.trigger().has(1, 1, "SU"))
                  .flatMap(sg2 -> numbers(triggers(sg2, "SG3"), "VA").stream())
                  .findFirst()
                  .orElse(""),
              message.groups("SG2").stream().map(sg2 -> reader.party(sg2.trigger())).toList(),
              lines,
              vatTotals,
              value(linesTotal),
              value(total));
      return new Mapped(invoice, reader.problems());
    }

    private void checkHeader(Segment bgm) {
      if (!bgm.has(1, 1, "380")) {
        reader.report(
            Problem.at(
                bgm,
                1,
                1,
                "UNSUPPORTED_DOCUMENT",
                "Document type '%s' is not supported; use 380 (commercial invoice)"
                    .formatted(bgm.value(1))));
      }
      if (!bgm.value(3).isEmpty() && !bgm.has(3, 1, "9")) {
        reader.report(
            Problem.at(
                bgm,
                3,
                0,
                "UNSUPPORTED_FUNCTION",
                "Message function '%s' is not supported for an invoice; use 9 (original)"
                    .formatted(bgm.value(3))));
      }
      if (bgm.value(2).isBlank()) {
        reader.report(Problem.at(bgm, "MISSING_DOCUMENT_NUMBER", "The invoice has no number"));
      }
      if (message.segment("DTM", dtm -> dtm.has(1, 1, "137")).isEmpty()) {
        reader.report(Problem.at(bgm, "MISSING_DATE", "The invoice has no date (DTM+137)"));
      }
    }

    private void readCurrency(Segment bgm) {
      Optional<Segment> cux =
          once(
              triggers(message, "SG7").stream().filter(segment -> segment.has(1, 1, "2")).toList(),
              "the currency");
      if (cux.isEmpty()) {
        reader.report(
            Problem.at(bgm, "MISSING_CURRENCY", "The invoice doesn't name its currency (CUX+2)"));
        return;
      }
      currency = cux.get().value(1, 2);
      try {
        decimals = Math.max(Currency.getInstance(currency).getDefaultFractionDigits(), 0);
      } catch (IllegalArgumentException e) {
        reader.report(
            Problem.at(
                cux.get(),
                1,
                2,
                "INVALID_CURRENCY",
                "'%s' is not an ISO 4217 currency code".formatted(currency)));
      }
    }

    private Line line(SegmentGroup sg25, VatRate commonRate, boolean mustNameDelivery) {
      Segment lin = sg25.trigger();
      ArticleNumbers article = reader.articleNumbers(sg25);
      Optional<Segment> qty =
          once(
              sg25.segments("QTY").stream().filter(segment -> segment.has(1, 1, "47")).toList(),
              "the billed quantity of line " + lin.value(1));
      if (qty.isEmpty()) {
        reportLine(lin, "MISSING_QUANTITY", "has no billed quantity (QTY+47)");
      }
      Optional<Segment> pri =
          once(
              triggers(sg25, "SG28").stream()
                  .filter(segment -> segment.has(1, 1, "AAA") && !segment.value(1, 2).isEmpty())
                  .toList(),
              "the net price of line " + lin.value(1));
      if (pri.isEmpty()) {
        reportLine(lin, "MISSING_PRICE", "has no net price (PRI+AAA)");
      }
      Optional<Segment> tax =
          once(vatSegments(sg25, "SG33"), "the VAT rate of line " + lin.value(1));
      if (tax.isEmpty() && commonRate == null) {
        reportLine(lin, "MISSING_VAT_RATE", "has no VAT rate (TAX+7+VAT)");
      }
      List<String> deliveries = deliveryNumbers(triggers(sg25, "SG29"));
      if (deliveries.isEmpty() && mustNameDelivery) {
        reportLine(
            lin,
            "MISSING_DELIVERY_REFERENCE",
            "doesn't say which delivery it bills (RFF+AAK or RFF+DQ), and neither does the header");
      }
      Optional<Amount> amount =
          required(triggers(sg25, "SG26"), "203", lin, "the amount of line " + lin.value(1));
      var line =
          new Line(
              reader.lineNumber(lin),
              article.gtin(),
              article.supplier(),
              article.buyer(),
              sg25.segment("IMD").map(imd -> imd.value(3, 4)).orElse(""),
              qty.map(segment -> positive(segment, "INVALID_QUANTITY", "quantity")).orElse(null),
              qty.map(segment -> segment.value(1, 3)).orElse(""),
              pri.map(segment -> positive(segment, "INVALID_PRICE", "price")).orElse(null),
              pri.map(this::priceBasis).orElse(null),
              value(amount),
              tax.isPresent() ? rate(tax.get()) : commonRate,
              deliveries);
      amount.ifPresent(sent -> checkAmount(line, sent));
      return line;
    }

    private void checkAmount(Line line, Amount amount) {
      if (line.quantity() == null || line.unitPrice() == null || line.priceBasis() == null) {
        return; // reported already
      }
      checkProduct(
          amount,
          line.quantity().multiply(line.unitPrice()),
          line.priceBasis(),
          "LINE_AMOUNT_MISMATCH",
          "Line %d: %s x %s per %s"
              .formatted(
                  line.lineNumber(),
                  line.quantity().toPlainString(),
                  line.unitPrice().toPlainString(),
                  line.priceBasis().toPlainString()));
    }

    /** Checks everything below the lines, and returns the VAT per rate. */
    private List<VatTotal> checkTotals(
        List<Line> lines,
        List<Segment> totals,
        Optional<Amount> linesTotal,
        Optional<Amount> total) {
      for (Segment alc : triggers(message, "SG15")) {
        reader.report(
            Problem.at(
                alc,
                "UNSUPPORTED_ALLOWANCE",
                "An allowance or charge on the whole invoice is not supported; send it as a line"));
      }
      boolean complete =
          message.groups("SG15").isEmpty()
              && lines.stream().allMatch(line -> line.amount() != null && line.vat() != null);
      if (complete) {
        BigDecimal sum = sum(lines.stream().map(Line::amount));
        linesTotal.ifPresent(
            sent -> checkSum(sent, sum, "LINES_TOTAL_MISMATCH", "The line amounts"));
      }

      List<SegmentGroup> vatGroups =
          message.groups("SG50").stream().filter(sg50 -> sg50.trigger().has(2, 1, "VAT")).toList();
      List<VatTotal> vatTotals =
          vatGroups.stream().map(sg50 -> vatTotal(sg50, complete ? lines : List.of())).toList();
      if (vatTotals.stream()
          .anyMatch(vat -> vat.rate() == null || vat.taxable() == null || vat.tax() == null)) {
        return vatTotals; // reported already
      }
      if (hasDuplicateRates(vatGroups, vatTotals)) {
        return vatTotals; // the sums of the rates would count one of them twice
      }
      lines.stream()
          .map(Line::vat)
          .filter(Objects::nonNull)
          .distinct()
          .filter(rate -> vatTotals.stream().noneMatch(vat -> vat.rate().equals(rate)))
          .forEach(rate ->
              reader.report(
                  Problem.general(
                      "MISSING_VAT_TOTAL",
                      "There are lines with %s, but no VAT total for it (TAX after UNS)"
                          .formatted(text(rate)))));
      BigDecimal taxable = sum(vatTotals.stream().map(VatTotal::taxable));
      BigDecimal tax = sum(vatTotals.stream().map(VatTotal::tax));
      optional(totals, "125")
          .ifPresent(sent ->
              checkSum(sent, taxable, "VAT_TOTAL_MISMATCH", "The taxable amounts per rate"));
      optional(totals, "124")
          .ifPresent(sent -> checkSum(sent, tax, "VAT_TOTAL_MISMATCH", "The VAT amounts per rate"));
      if (complete && linesTotal.isPresent() && total.isPresent()) {
        checkSum(
            total.get(),
            linesTotal.get().value().add(tax),
            "INVOICE_TOTAL_MISMATCH",
            "The lines and the VAT");
        optional(totals, "9")
            .ifPresent(sent ->
                checkSum(
                    sent,
                    total.get().value(),
                    "UNSUPPORTED_PREPAYMENT",
                    "Prepaid amounts are not supported. The lines and the VAT"));
      }
      return vatTotals;
    }

    /**
     * Each rate's group is compared with the lines at that rate, so a group that is there twice
     * passes that check twice. Only counting finds it.
     *
     * @param vatGroups the groups the totals were read from, in the same order
     */
    private boolean hasDuplicateRates(List<SegmentGroup> vatGroups, List<VatTotal> vatTotals) {
      Set<VatRate> seen = new HashSet<>();
      boolean duplicate = false;
      for (int i = 0; i < vatTotals.size(); i++) {
        VatRate rate = vatTotals.get(i).rate();
        if (!seen.add(rate)) {
          duplicate = true;
          reader.report(
              Problem.at(
                  vatGroups.get(i).trigger(),
                  "DUPLICATE_VAT_TOTAL",
                  "There is more than one VAT total for %s; send one per rate"
                      .formatted(text(rate))));
        }
      }
      return duplicate;
    }

    /** One rate's totals, compared with the lines at that rate. No lines means: don't compare. */
    private VatTotal vatTotal(SegmentGroup sg50, List<Line> lines) {
      Segment tax = sg50.trigger();
      VatRate rate = rate(tax);
      Optional<Amount> taxable =
          required(sg50.segments("MOA"), "125", tax, "the taxable amount of a VAT rate");
      Optional<Amount> vat = required(sg50.segments("MOA"), "124", tax, "the VAT of a VAT rate");
      if (rate != null && taxable.isPresent()) {
        if (!lines.isEmpty()) {
          checkSum(
              taxable.get(),
              sum(lines.stream().filter(line -> line.vat().equals(rate)).map(Line::amount)),
              "TAXABLE_AMOUNT_MISMATCH",
              "The lines with " + text(rate));
        }
        vat.ifPresent(sent ->
            checkProduct(
                sent,
                taxable.get().value().multiply(rate.percent()),
                HUNDRED,
                "VAT_AMOUNT_MISMATCH",
                "%s of %s".formatted(text(rate), taxable.get().value().toPlainString())));
      }
      return new VatTotal(rate, value(taxable), value(vat));
    }

    private void checkSum(Amount sent, BigDecimal sum, String code, String what) {
      if (sent.value().compareTo(sum) != 0) {
        reportMismatch(sent, code, what + " come to " + sum.toPlainString());
      }
    }

    /**
     * An amount that comes from a multiplication must be less than one cent away from the exact
     * result, whichever way it was rounded. Multiplying both sides avoids a division, which might
     * not have an exact result.
     */
    private void checkProduct(
        Amount sent, BigDecimal product, BigDecimal divisor, String code, String what) {
      BigDecimal cent = BigDecimal.ONE.movePointLeft(decimals);
      BigDecimal difference = sent.value().multiply(divisor).subtract(product).abs();
      if (difference.compareTo(cent.multiply(divisor)) >= 0) {
        BigDecimal rounded = product.divide(divisor, decimals, RoundingMode.HALF_UP);
        reportMismatch(sent, code, what + " comes to " + rounded.toPlainString());
      }
    }

    private void reportMismatch(Amount sent, String code, String expected) {
      reader.report(
          Problem.at(
              sent.segment(),
              1,
              2,
              code,
              "%s, but the message says %s".formatted(expected, sent.value().toPlainString())));
    }

    private void reportLine(Segment lin, String code, String detail) {
      reader.report(Problem.at(lin, code, "Line %s %s".formatted(lin.value(1), detail)));
    }

    /** The amount with this qualifier; reports it if there is none. */
    private Optional<Amount> required(
        List<Segment> amounts, String qualifier, Segment owner, String what) {
      if (amounts.stream().noneMatch(moa -> isAmount(moa, qualifier))) {
        String detail = "The message doesn't have %s (MOA+%s)".formatted(what, qualifier);
        reader.report(
            owner == null
                ? Problem.general("MISSING_AMOUNT", detail)
                : Problem.at(owner, "MISSING_AMOUNT", detail));
      }
      return optional(amounts, qualifier);
    }

    private Optional<Amount> optional(List<Segment> amounts, String qualifier) {
      return once(
              amounts.stream().filter(moa -> isAmount(moa, qualifier)).toList(), "MOA+" + qualifier)
          .flatMap(this::amount);
    }

    /**
     * The one segment of these; reports every further one. Only one of them could count, and the
     * partner may have meant another.
     */
    private Optional<Segment> once(List<Segment> found, String what) {
      for (Segment more : found.stream().skip(1).toList()) {
        reader.report(
            Problem.at(
                more,
                "DUPLICATE_VALUE",
                "The message has %s more than once; send it once".formatted(what)));
      }
      return found.stream().findFirst();
    }

    /** A quantity or a price; an invoice with negative ones would be a credit note. */
    private BigDecimal positive(Segment segment, String code, String what) {
      BigDecimal value = number(segment.value(1, 2));
      if (value != null && value.signum() < 0) {
        reader.report(
            Problem.at(
                segment,
                1,
                2,
                code,
                "A %s can't be negative in an invoice: %s".formatted(what, value.toPlainString())));
        return null;
      }
      return value;
    }

    private static boolean isAmount(Segment moa, String qualifier) {
      return moa.has(1, 1, qualifier) && !moa.value(1, 2).isEmpty();
    }

    private Optional<Amount> amount(Segment moa) {
      String own = moa.value(1, 3);
      if (!own.isEmpty() && !own.equals(currency)) {
        reader.report(
            Problem.at(
                moa,
                1,
                3,
                "CURRENCY_MISMATCH",
                "The amount is in %s, the invoice in %s"
                    .formatted(own, currency.isEmpty() ? "no currency" : currency)));
        return Optional.empty();
      }
      BigDecimal value = number(moa.value(1, 2));
      if (value == null) {
        return Optional.empty();
      }
      try {
        return Optional.of(new Amount(moa, value.setScale(decimals, RoundingMode.UNNECESSARY)));
      } catch (ArithmeticException e) {
        reader.report(
            Problem.at(
                moa,
                1,
                2,
                "INVALID_AMOUNT",
                "%s has more than %d decimals".formatted(value.toPlainString(), decimals)));
        return Optional.empty();
      }
    }

    private BigDecimal priceBasis(Segment pri) {
      String basis = pri.value(1, 5);
      if (basis.isEmpty()) {
        return BigDecimal.ONE;
      }
      BigDecimal value = number(basis);
      if (value != null && value.signum() <= 0) {
        reader.report(
            Problem.at(
                pri,
                1,
                5,
                "INVALID_PRICE_BASIS",
                "A price can't be for %s units".formatted(basis)));
        return null;
      }
      return value;
    }

    private VatRate rate(Segment tax) {
      String percent = tax.value(5, 4);
      String category = tax.value(6);
      if (percent.isEmpty() && WITHOUT_VAT.contains(category)) {
        return new VatRate(BigDecimal.ZERO, category);
      }
      if (!PERCENT.matcher(percent).matches()) {
        reader.report(
            Problem.at(tax, 5, 4, "INVALID_VAT_RATE", "'%s' is not a VAT rate".formatted(percent)));
        return null;
      }
      return new VatRate(normalised(number(percent)), category);
    }

    /** 19, 19.0 and 19.00 are the same rate, but only equal once they are written the same. */
    private static BigDecimal normalised(BigDecimal value) {
      BigDecimal stripped = value.stripTrailingZeros();
      return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
    }

    private static String text(VatRate rate) {
      String percent = rate.percent().toPlainString() + " % VAT";
      return rate.category().isEmpty() ? percent : percent + " (category " + rate.category() + ")";
    }
  }

  /** Null if it isn't a number. The reader has reported that already. */
  private static BigDecimal number(String value) {
    return EdifactNumbers.parse(value).orElse(null);
  }

  private static BigDecimal sum(Stream<BigDecimal> amounts) {
    return amounts.reduce(BigDecimal.ZERO, BigDecimal::add);
  }

  private static BigDecimal value(Optional<Amount> amount) {
    return amount.map(Amount::value).orElse(null);
  }

  /** The first segment of each group with this code. */
  private static List<Segment> triggers(SegmentContainer container, String group) {
    return container.groups(group).stream().map(SegmentGroup::trigger).toList();
  }

  private static List<Segment> vatSegments(SegmentContainer container, String group) {
    return triggers(container, group).stream()
        .filter(tax -> tax.has(1, 1, "7") && tax.has(2, 1, "VAT"))
        .toList();
  }

  private static List<String> numbers(List<Segment> references, String type) {
    return references.stream()
        .filter(rff -> rff.has(1, 1, type) && !rff.value(1, 2).isBlank())
        .map(rff -> rff.value(1, 2))
        .distinct()
        .toList();
  }

  /**
   * The despatch advices named here. Some suppliers have only one number for both papers and send
   * it as the delivery note's, so that one counts if there is no despatch advice number.
   */
  private static List<String> deliveryNumbers(List<Segment> references) {
    List<String> advices = numbers(references, "AAK");
    return advices.isEmpty() ? numbers(references, "DQ") : advices;
  }
}
