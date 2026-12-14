package io.github.zeralius.edibridge.desadv;

import io.github.zeralius.edibridge.desadv.DespatchAdvice.Line;
import io.github.zeralius.edibridge.desadv.DespatchAdvice.MessageFunction;
import io.github.zeralius.edibridge.desadv.DespatchAdvice.Packaging;
import io.github.zeralius.edibridge.desadv.DespatchAdvice.PackingLevel;
import io.github.zeralius.edibridge.desadv.DespatchAdvice.Party;
import io.github.zeralius.edibridge.desadv.DespatchAdvice.Transport;
import io.github.zeralius.edibridge.edifact.EdifactDates;
import io.github.zeralius.edibridge.edifact.Gs1;
import io.github.zeralius.edibridge.edifact.Message;
import io.github.zeralius.edibridge.edifact.Problem;
import io.github.zeralius.edibridge.edifact.Segment;
import io.github.zeralius.edibridge.edifact.SegmentContainer;
import io.github.zeralius.edibridge.edifact.SegmentGroup;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Turns a DESADV message, already checked against the D.96A schema, into a {@link DespatchAdvice},
 * and checks what the schema can't: that the parts fit together and make sense for a warehouse.
 *
 * <ul>
 *   <li>The advice has a number and at least one line, and every line says what and how much.
 *   <li>GTINs and SSCCs have correct GS1 check digits, and no SSCC appears twice.
 *   <li>Dates are real dates; every packing level's parent exists; the line count in CNT matches.
 * </ul>
 *
 * <p>The group and qualifier codes are D.96A's; the EANCOM 2002 DESADV subset uses the same ones.
 */
public final class DespatchAdviceMapper {

  /** DESADV in D.96A: the message type and directory this mapper reads. */
  public static final String TYPE = "DESADV";

  public static final String DIRECTORY = "D96A";

  /** The result: the advice, and everything wrong with it. Empty problems means usable. */
  public record Mapped(DespatchAdvice advice, List<Problem> problems) {

    public Mapped {
      problems = List.copyOf(problems);
    }
  }

  private DespatchAdviceMapper() {}

  public static Mapped map(Message message) {
    return new Run(message).map();
  }

  /** One mapping, collecting problems as it goes. */
  private static final class Run {

    private final Message message;
    private final List<Problem> problems = new ArrayList<>();

    Run(Message message) {
      this.message = message;
    }

    Mapped map() {
      Segment bgm = message.segment("BGM").orElseThrow(); // the schema makes BGM mandatory
      if (!(message.children().getFirst() instanceof Segment first && first.tag().equals("BGM"))) {
        // StAEDI 1.28 accepts segments before the first mandatory one, so check it here
        problems.add(
            Problem.at(
                bgm, "SEGMENT_NOT_IN_PROPER_SEQUENCE", "BGM must be the first segment after UNH"));
      }
      String number = bgm.value(2);
      if (number.isBlank()) {
        problems.add(
            Problem.at(bgm, "MISSING_DOCUMENT_NUMBER", "The despatch advice has no number"));
      }
      List<PackingLevel> levels = message.groups("SG10").stream().map(this::packingLevel).toList();
      var advice =
          new DespatchAdvice(
              message.reference(),
              number,
              function(bgm),
              date(message, "137"),
              date(message, "11"),
              date(message, "17").isEmpty() ? date(message, "132") : date(message, "17"),
              message.groups("SG1").stream()
                  .map(SegmentGroup::trigger)
                  .filter(rff -> rff.has(1, 1, "ON"))
                  .map(rff -> rff.value(1, 2))
                  .toList(),
              message.groups("SG2").stream().map(group -> party(group.trigger())).toList(),
              message.groups("SG6").stream()
                  .findFirst()
                  .map(group -> transport(group.trigger()))
                  .orElse(null),
              levels);
      checkHierarchy(levels);
      checkLines(advice);
      checkSsccs(advice);
      return new Mapped(
          advice,
          problems.stream().map(problem -> problem.inMessage(message.reference())).toList());
    }

    private MessageFunction function(Segment bgm) {
      return switch (bgm.value(3)) {
        case "9", "" -> MessageFunction.ORIGINAL;
        case "5" -> MessageFunction.REPLACE;
        case "1" -> MessageFunction.CANCEL;
        default -> {
          problems.add(
              Problem.at(
                  bgm,
                  3,
                  0,
                  "UNSUPPORTED_FUNCTION",
                  "Message function '%s' is not supported; use 9 (original), 5 (replace) or 1"
                          .formatted(bgm.value(3))
                      + " (cancel)"));
          yield MessageFunction.ORIGINAL;
        }
      };
    }

    /** The date in the container's DTM with this qualifier, as ISO-8601, or "" if not sent. */
    private String date(SegmentContainer container, String qualifier) {
      return container
          .segment("DTM", dtm -> dtm.has(1, 1, qualifier))
          .map(dtm -> iso(dtm))
          .orElse("");
    }

    private String iso(Segment dtm) {
      Optional<String> iso = EdifactDates.toIso(dtm.value(1, 2), dtm.value(1, 3));
      if (iso.isEmpty()) {
        problems.add(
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

    private Party party(Segment nad) {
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

    private static Transport transport(Segment tdt) {
      return new Transport(
          tdt.value(1), tdt.value(2), tdt.value(3, 1), tdt.value(5, 1), tdt.value(5, 4));
    }

    private PackingLevel packingLevel(SegmentGroup sg10) {
      Segment cps = sg10.trigger();
      return new PackingLevel(
          cps.value(1),
          cps.value(2),
          sg10.groups("SG11").stream().map(this::packaging).toList(),
          sg10.groups("SG15").stream().map(this::line).toList());
    }

    private Packaging packaging(SegmentGroup sg11) {
      Segment pac = sg11.trigger();
      List<String> ssccs = new ArrayList<>();
      for (SegmentGroup sg13 : sg11.groups("SG13")) {
        for (SegmentGroup sg14 : sg13.groups("SG14")) {
          Segment gin = sg14.trigger();
          if (gin.has(1, 1, "BJ")) {
            for (int element = 2; element <= 6; element++) {
              String sscc = gin.value(element, 1);
              if (sscc.isEmpty()) {
                continue;
              }
              if (!Gs1.isSscc(sscc)) {
                problems.add(
                    Problem.at(
                        gin,
                        element,
                        1,
                        "INVALID_SSCC",
                        "'%s' is not a valid SSCC (18 digits with a GS1 check digit)"
                            .formatted(sscc)));
              }
              ssccs.add(sscc);
            }
          }
        }
      }
      return new Packaging(count(pac), pac.value(3, 1), ssccs);
    }

    private int count(Segment pac) {
      String count = pac.value(1);
      try {
        return count.isEmpty() ? 1 : new BigDecimal(count).intValueExact();
      } catch (ArithmeticException | NumberFormatException e) {
        problems.add(
            Problem.at(
                pac,
                1,
                0,
                "INVALID_PACKAGE_COUNT",
                "'%s' is not a whole number of packages".formatted(count)));
        return 0;
      }
    }

    private Line line(SegmentGroup sg15) {
      Segment lin = sg15.trigger();
      String gtin = "";
      if (lin.has(3, 2, "SRV") || lin.has(3, 2, "EN")) {
        gtin = lin.value(3, 1);
        if (!Gs1.isGtin(gtin)) {
          problems.add(
              Problem.at(
                  lin,
                  3,
                  1,
                  "INVALID_GTIN",
                  "'%s' is not a valid GTIN (8, 12, 13 or 14 digits with a GS1 check digit)"
                      .formatted(gtin)));
        }
      }
      Optional<Segment> quantity = sg15.segment("QTY", qty -> qty.has(1, 1, "12"));
      if (quantity.isEmpty()) {
        problems.add(
            Problem.at(
                lin,
                "MISSING_QUANTITY",
                "Line %s has no despatched quantity (QTY+12)".formatted(lin.value(1))));
      }
      Optional<Segment> order =
          sg15.groups("SG16").stream()
              .map(SegmentGroup::trigger)
              .filter(rff -> rff.has(1, 1, "ON"))
              .findFirst();
      var line =
          new Line(
              lineNumber(lin),
              gtin,
              articleNumber(sg15, "SA"),
              articleNumber(sg15, "IN").isEmpty()
                  ? articleNumber(sg15, "BP")
                  : articleNumber(sg15, "IN"),
              articleNumber(sg15, "NB"),
              sg15.segment("IMD").map(imd -> imd.value(3, 4)).orElse(""),
              quantity.map(this::quantity).orElse(BigDecimal.ZERO),
              quantity.map(qty -> qty.value(1, 3)).orElse(""),
              date(sg15, "361"),
              order.map(rff -> rff.value(1, 2)).orElse(""),
              order.map(rff -> rff.value(1, 3)).orElse(""));
      if (line.gtin().isEmpty()
          && line.supplierArticleNumber().isEmpty()
          && line.buyerArticleNumber().isEmpty()) {
        problems.add(
            Problem.at(
                lin,
                "MISSING_ITEM_ID",
                "Line %s doesn't say which article it is (no GTIN, no article number)"
                    .formatted(lin.value(1))));
      }
      return line;
    }

    /** QTY 6060. EDIFACT allows a comma as the decimal mark. */
    private BigDecimal quantity(Segment qty) {
      try {
        return new BigDecimal(qty.value(1, 2).replace(',', '.'));
      } catch (NumberFormatException e) {
        return BigDecimal.ZERO; // the schema already reported a non-numeric quantity
      }
    }

    private int lineNumber(Segment lin) {
      try {
        return new BigDecimal(lin.value(1)).intValueExact();
      } catch (ArithmeticException | NumberFormatException e) {
        return 0; // the schema already reported a missing or non-numeric line number
      }
    }

    /** An article number from the line's PIA segments, by its type (7143), or "". */
    private static String articleNumber(SegmentGroup sg15, String type) {
      for (Segment pia : sg15.segments("PIA")) {
        for (int element = 2; element <= 6; element++) {
          if (pia.has(element, 2, type)) {
            return pia.value(element, 1);
          }
        }
      }
      return "";
    }

    private void checkHierarchy(List<PackingLevel> levels) {
      Set<String> ids = levels.stream().map(PackingLevel::id).collect(Collectors.toSet());
      for (PackingLevel level : levels) {
        if (!level.parentId().isEmpty() && !ids.contains(level.parentId())) {
          problems.add(
              Problem.general(
                  "UNKNOWN_PARENT_LEVEL",
                  "Packing level %s names parent %s, which is not in the message"
                      .formatted(level.id(), level.parentId())));
        }
      }
    }

    private void checkLines(DespatchAdvice advice) {
      int lines = advice.lines().size();
      if (lines == 0) {
        problems.add(Problem.general("NO_LINES", "The despatch advice has no lines (LIN)"));
      }
      message
          .segment("CNT", cnt -> cnt.has(1, 1, "2"))
          .ifPresent(cnt -> {
            String declared = cnt.value(1, 2);
            if (!declared.equals(String.valueOf(lines))) {
              problems.add(
                  Problem.at(
                      cnt,
                      "LINE_COUNT_MISMATCH",
                      "CNT says %s lines, the message has %d".formatted(declared, lines)));
            }
          });
    }

    private void checkSsccs(DespatchAdvice advice) {
      Set<String> seen = new HashSet<>();
      advice.packingLevels().stream()
          .flatMap(level -> level.packages().stream())
          .flatMap(packaging -> packaging.ssccs().stream())
          .filter(sscc -> !seen.add(sscc))
          .distinct()
          .forEach(sscc ->
              problems.add(
                  Problem.general(
                      "DUPLICATE_SSCC",
                      "SSCC %s is on more than one package; labels must be unique"
                          .formatted(sscc))));
    }
  }
}
