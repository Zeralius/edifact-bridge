package io.github.zeralius.edibridge.document;

import io.github.zeralius.edibridge.edifact.EdifactDates;
import io.github.zeralius.edibridge.edifact.EdifactNumbers;
import io.github.zeralius.edibridge.edifact.Gs1;
import io.github.zeralius.edibridge.edifact.Message;
import io.github.zeralius.edibridge.edifact.Problem;
import io.github.zeralius.edibridge.edifact.Segment;
import io.github.zeralius.edibridge.edifact.SegmentContainer;
import io.github.zeralius.edibridge.edifact.SegmentGroup;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;

/**
 * Reads what a despatch advice and an invoice have in common: the header, dates, parties, article
 * numbers. Collects what is wrong on the way, so a mapper can go on and find the rest too. One
 * instance per message.
 */
public final class DocumentReader {

  private final Message message;
  private final List<Problem> problems = new ArrayList<>();

  public DocumentReader(Message message) {
    this.message = message;
  }

  public void report(Problem problem) {
    problems.add(problem);
  }

  /** Everything reported so far, tied to the message. */
  public List<Problem> problems() {
    return problems.stream().map(problem -> problem.inMessage(message.reference())).toList();
  }

  /** The BGM segment, which has the document's number. */
  public Segment header() {
    Segment bgm = message.segment("BGM").orElseThrow(); // the schemas make BGM mandatory
    if (!(message.children().getFirst() instanceof Segment first && first.tag().equals("BGM"))) {
      // StAEDI 1.28 accepts segments before the first mandatory one, so check it here
      report(
          Problem.at(
              bgm, "SEGMENT_NOT_IN_PROPER_SEQUENCE", "BGM must be the first segment after UNH"));
    }
    return bgm;
  }

  /** The date in the container's DTM with this qualifier, as ISO-8601, or "" if not sent. */
  public String date(SegmentContainer container, String qualifier) {
    return container
        .segment("DTM", dtm -> dtm.has(1, 1, qualifier))
        .map(dtm -> iso(dtm))
        .orElse("");
  }

  private String iso(Segment dtm) {
    Optional<String> iso = EdifactDates.toIso(dtm.value(1, 2), dtm.value(1, 3));
    if (iso.isEmpty()) {
      report(
          Problem.at(
              dtm,
              1,
              2,
              "INVALID_DATE",
              "'%s' is not a valid date in format %s"
                  .formatted(
                      dtm.value(1, 2), dtm.value(1, 3).isEmpty() ? "102" : dtm.value(1, 3))));
    }
    return iso.orElse("");
  }

  public Party party(Segment nad) {
    return new Party(
        Party.Role.of(nad.value(1)),
        nad.value(1),
        nad.value(2, 1),
        nad.value(2, 3),
        joined(nad, 4, 5),
        joined(nad, 5, 4),
        nad.value(8),
        nad.value(6),
        nad.value(9));
  }

  /** The non-empty components of one element, joined with spaces (name and street lines). */
  private static String joined(Segment segment, int element, int components) {
    List<String> parts = new ArrayList<>();
    for (int component = 1; component <= components; component++) {
      String part = segment.value(element, component);
      if (!part.isBlank()) {
        parts.add(part.strip());
      }
    }
    return String.join(" ", parts);
  }

  public int lineNumber(Segment lin) {
    try {
      return EdifactNumbers.parse(lin.value(1)).orElseThrow().intValueExact();
    } catch (ArithmeticException | NoSuchElementException e) {
      return 0; // the schema already reported a missing or non-numeric line number
    }
  }

  /** The numbers an article goes by; empty strings for those not sent. */
  public record ArticleNumbers(String gtin, String supplier, String buyer) {}

  /** What a line says about its article (LIN and PIA). It needs at least one number. */
  public ArticleNumbers articleNumbers(SegmentGroup line) {
    Segment lin = line.trigger();
    String gtin = "";
    if (lin.has(3, 2, "SRV") || lin.has(3, 2, "EN")) {
      gtin = lin.value(3, 1);
      if (!Gs1.isGtin(gtin)) {
        report(
            Problem.at(
                lin,
                3,
                1,
                "INVALID_GTIN",
                "'%s' is not a valid GTIN (8, 12, 13 or 14 digits with a GS1 check digit)"
                    .formatted(gtin)));
      }
    }
    String supplier = additionalNumber(line, "SA");
    String buyer = additionalNumber(line, "IN");
    if (buyer.isEmpty()) {
      buyer = additionalNumber(line, "BP");
    }
    if (gtin.isEmpty() && supplier.isEmpty() && buyer.isEmpty()) {
      report(
          Problem.at(
              lin,
              "MISSING_ITEM_ID",
              "Line %s doesn't say which article it is (no GTIN, no article number)"
                  .formatted(lin.value(1))));
    }
    return new ArticleNumbers(gtin, supplier, buyer);
  }

  /** A number from the line's PIA segments, by its type (7143), or "". */
  public static String additionalNumber(SegmentGroup line, String type) {
    for (Segment pia : line.segments("PIA")) {
      for (int element = 2; element <= 6; element++) {
        if (pia.has(element, 2, type)) {
          return pia.value(element, 1);
        }
      }
    }
    return "";
  }

  /** The number of lines must be the one in CNT, if it is sent. */
  public void checkLineCount(int lines) {
    message
        .segment("CNT", cnt -> cnt.has(1, 1, "2"))
        .ifPresent(cnt -> {
          String declared = cnt.value(1, 2);
          if (!declared.equals(String.valueOf(lines))) {
            report(
                Problem.at(
                    cnt,
                    "LINE_COUNT_MISMATCH",
                    "CNT says %s lines, the message has %d".formatted(declared, lines)));
          }
        });
  }
}
