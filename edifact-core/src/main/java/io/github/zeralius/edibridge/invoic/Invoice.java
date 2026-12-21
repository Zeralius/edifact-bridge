package io.github.zeralius.edibridge.invoic;

import io.github.zeralius.edibridge.document.Party;
import java.math.BigDecimal;
import java.util.List;

/**
 * An invoice (INVOIC): the supplier bills goods it announced with a despatch advice. The warehouse
 * pays only for deliveries it knows, so the invoice names them.
 *
 * <p>The bridge's own model, like {@code DespatchAdvice}. Every amount is a {@link BigDecimal} with
 * as many decimals as the currency has. An amount or rate the message doesn't have, or has wrong,
 * is null here; there is always a problem about it then, so an invoice without problems has no
 * nulls.
 *
 * @param messageReference the message's reference in its interchange (UNH 0062)
 * @param number the invoice number (BGM 1004)
 * @param invoiceDate when the invoice was written (DTM 137), ISO-8601
 * @param dueDate when it has to be paid (DTM 13 in SG8); empty string if not sent
 * @param currency the currency of every amount (CUX+2), an ISO 4217 code such as {@code EUR}
 * @param deliveryNumbers the despatch advices it bills, each once: those named for the whole
 *     invoice (SG1), then those named by single lines (SG29)
 * @param orderNumbers the buyer's order numbers named for the whole invoice (RFF+ON in SG1)
 * @param supplierVatNumber the supplier's VAT registration number (RFF+VA in SG3); empty string if
 *     not sent
 * @param parties supplier, buyer, invoicee and others (SG2)
 * @param lines what is billed (SG25)
 * @param vatTotals the VAT per rate (SG50)
 * @param linesTotal the sum of the line amounts (MOA+79), without VAT
 * @param total what the invoice comes to (MOA+77), with VAT
 */
public record Invoice(
    String messageReference,
    String number,
    String invoiceDate,
    String dueDate,
    String currency,
    List<String> deliveryNumbers,
    List<String> orderNumbers,
    String supplierVatNumber,
    List<Party> parties,
    List<Line> lines,
    List<VatTotal> vatTotals,
    BigDecimal linesTotal,
    BigDecimal total) {

  public Invoice {
    deliveryNumbers = List.copyOf(deliveryNumbers);
    orderNumbers = List.copyOf(orderNumbers);
    parties = List.copyOf(parties);
    lines = List.copyOf(lines);
    vatTotals = List.copyOf(vatTotals);
  }

  /**
   * One billed article (LIN in SG25).
   *
   * @param lineNumber the line number (1082)
   * @param gtin the article's GTIN; empty if not sent
   * @param supplierArticleNumber the supplier's article number (PIA, type {@code SA})
   * @param buyerArticleNumber the buyer's article number (PIA, type {@code IN} or {@code BP})
   * @param description the article description (IMD, C273 7008)
   * @param quantity the billed quantity (QTY+47)
   * @param unit the unit of measure (6411), e.g. {@code PCE}; empty means pieces
   * @param unitPrice the net price, allowances and charges included (PRI+AAA)
   * @param priceBasis how many units the price is for (5284); 1 if not sent
   * @param amount what the line comes to (MOA+203), without VAT
   * @param vat the VAT rate (TAX in SG33, or the invoice's own rate in SG6)
   * @param deliveryNumbers the despatch advices this line names itself (SG29); usually none, if the
   *     whole invoice is about one delivery
   */
  public record Line(
      int lineNumber,
      String gtin,
      String supplierArticleNumber,
      String buyerArticleNumber,
      String description,
      BigDecimal quantity,
      String unit,
      BigDecimal unitPrice,
      BigDecimal priceBasis,
      BigDecimal amount,
      VatRate vat,
      List<String> deliveryNumbers) {

    public Line {
      deliveryNumbers = List.copyOf(deliveryNumbers);
    }
  }

  /**
   * A VAT rate.
   *
   * @param percent e.g. {@code 19}
   * @param category the kind of rate (5305), e.g. {@code S} for the standard rate or {@code E} for
   *     exempt; empty if not sent
   */
  public record VatRate(BigDecimal percent, String category) {}

  /**
   * The VAT for everything billed at one rate.
   *
   * @param taxable the sum of those line amounts (MOA+125)
   * @param tax the VAT on it (MOA+124)
   */
  public record VatTotal(VatRate rate, BigDecimal taxable, BigDecimal tax) {}
}
