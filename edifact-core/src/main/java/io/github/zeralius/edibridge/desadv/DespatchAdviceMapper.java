package io.github.zeralius.edibridge.desadv;

import io.github.zeralius.edibridge.desadv.DespatchAdvice.Line;
import io.github.zeralius.edibridge.desadv.DespatchAdvice.MessageFunction;
import io.github.zeralius.edibridge.desadv.DespatchAdvice.Packaging;
import io.github.zeralius.edibridge.desadv.DespatchAdvice.PackingLevel;
import io.github.zeralius.edibridge.desadv.DespatchAdvice.Transport;
import io.github.zeralius.edibridge.document.DocumentReader;
import io.github.zeralius.edibridge.document.DocumentReader.ArticleNumbers;
import io.github.zeralius.edibridge.edifact.EdifactNumbers;
import io.github.zeralius.edibridge.edifact.Gs1;
import io.github.zeralius.edibridge.edifact.Message;
import io.github.zeralius.edibridge.edifact.Problem;
import io.github.zeralius.edibridge.edifact.Segment;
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
    private final DocumentReader reader;

    Run(Message message) {
      this.message = message;
      this.reader = new DocumentReader(message);
    }

    Mapped map() {
      Segment bgm = reader.header();
      String number = bgm.value(2);
      if (number.isBlank()) {
        reader.report(
            Problem.at(bgm, "MISSING_DOCUMENT_NUMBER", "The despatch advice has no number"));
      }
      List<PackingLevel> levels = message.groups("SG10").stream().map(this::packingLevel).toList();
      var advice =
          new DespatchAdvice(
              message.reference(),
              number,
              function(bgm),
              reader.date(message, "137"),
              reader.date(message, "11"),
              reader.date(message, "17").isEmpty()
                  ? reader.date(message, "132")
                  : reader.date(message, "17"),
              message.groups("SG1").stream()
                  .map(SegmentGroup::trigger)
                  .filter(rff -> rff.has(1, 1, "ON"))
                  .map(rff -> rff.value(1, 2))
                  .toList(),
              message.groups("SG2").stream().map(group -> reader.party(group.trigger())).toList(),
              message.groups("SG6").stream()
                  .findFirst()
                  .map(group -> transport(group.trigger()))
                  .orElse(null),
              levels);
      checkHierarchy(levels);
      checkLines(advice);
      checkSsccs(advice);
      return new Mapped(advice, reader.problems());
    }

    private MessageFunction function(Segment bgm) {
      return switch (bgm.value(3)) {
        case "9", "" -> MessageFunction.ORIGINAL;
        case "5" -> MessageFunction.REPLACE;
        case "1" -> MessageFunction.CANCEL;
        default -> {
          reader.report(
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
                reader.report(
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
      Optional<BigDecimal> number = EdifactNumbers.parse(count);
      if (count.isEmpty() || number.isEmpty()) {
        return 1; // the reader reported a count that isn't a number
      }
      try {
        return number.get().intValueExact();
      } catch (ArithmeticException e) {
        reader.report(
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
      ArticleNumbers article = reader.articleNumbers(sg15);
      Optional<Segment> quantity = sg15.segment("QTY", qty -> qty.has(1, 1, "12"));
      if (quantity.isEmpty()) {
        reader.report(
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
      return new Line(
          reader.lineNumber(lin),
          article.gtin(),
          article.supplier(),
          article.buyer(),
          DocumentReader.additionalNumber(sg15, "NB"),
          sg15.segment("IMD").map(imd -> imd.value(3, 4)).orElse(""),
          quantity.map(this::quantity).orElse(BigDecimal.ZERO),
          quantity.map(qty -> qty.value(1, 3)).orElse(""),
          reader.date(sg15, "361"),
          order.map(rff -> rff.value(1, 2)).orElse(""),
          order.map(rff -> rff.value(1, 3)).orElse(""));
    }

    /** QTY 6060. Nothing can be shipped less than nothing: a negative quantity is refused. */
    private BigDecimal quantity(Segment qty) {
      Optional<BigDecimal> quantity = EdifactNumbers.parse(qty.value(1, 2));
      if (quantity.isPresent() && quantity.get().signum() < 0) {
        reader.report(
            Problem.at(
                qty,
                1,
                2,
                "INVALID_QUANTITY",
                "A quantity can't be negative: %s".formatted(quantity.get().toPlainString())));
      }
      return quantity.orElse(BigDecimal.ZERO); // the reader reported anything that isn't a number
    }

    private void checkHierarchy(List<PackingLevel> levels) {
      Set<String> ids = levels.stream().map(PackingLevel::id).collect(Collectors.toSet());
      for (PackingLevel level : levels) {
        if (!level.parentId().isEmpty() && !ids.contains(level.parentId())) {
          reader.report(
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
        reader.report(Problem.general("NO_LINES", "The despatch advice has no lines (LIN)"));
      }
      reader.checkLineCount(lines);
    }

    private void checkSsccs(DespatchAdvice advice) {
      Set<String> seen = new HashSet<>();
      advice.packingLevels().stream()
          .flatMap(level -> level.packages().stream())
          .flatMap(packaging -> packaging.ssccs().stream())
          .filter(sscc -> !seen.add(sscc))
          .distinct()
          .forEach(sscc ->
              reader.report(
                  Problem.general(
                      "DUPLICATE_SSCC",
                      "SSCC %s is on more than one package; labels must be unique"
                          .formatted(sscc))));
    }
  }
}
