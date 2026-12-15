package io.github.zeralius.edibridge.contrl;

import io.github.zeralius.edibridge.edifact.Interchange;
import io.github.zeralius.edibridge.edifact.Message;
import io.github.zeralius.edibridge.edifact.Problem;
import io.xlate.edi.schema.EDISchemaException;
import io.xlate.edi.schema.Schema;
import io.xlate.edi.schema.SchemaFactory;
import io.xlate.edi.stream.EDIOutputFactory;
import io.xlate.edi.stream.EDIStreamException;
import io.xlate.edi.stream.EDIStreamWriter;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Writes the answer to an interchange: a CONTRL message (version D, release 3, the one for syntax
 * version 3), which tells the partner's EDI system that its interchange was accepted or refused.
 *
 * <p>An accepted interchange gets one line, {@code UCI+<reference>+<sender>+<recipient>+7}. A
 * refused one gets action code 4 and the places that are wrong:
 *
 * <ul>
 *   <li>{@code UCI}: the interchange, with an error in its envelope (UNB, UNZ) if there is one
 *   <li>{@code UCM}: each message with problems, with an error in UNH or UNT, or about the message
 *       as a whole
 *   <li>{@code UCS}: each segment with problems, by its position in the message (UNH = 1)
 *   <li>{@code UCD}: each data element with problems, by its position in the segment
 * </ul>
 *
 * <p>UCI and UCM have room for one error each, so CONTRL can say less than the list of {@link
 * Problem}s it is made from.
 *
 * <p>Thread-safe: one instance can serve any number of requests.
 */
public class ContrlWriter {

  private static final String ACKNOWLEDGED = "7";
  private static final String REJECTED = "4";

  private static final int MAX_SEGMENTS = 999; // SG2 in CONTRL
  private static final int MAX_ELEMENTS = 99; // UCD in SG2

  private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyMMdd");
  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HHmm");

  private final EDIOutputFactory factory;
  private final Schema envelope;

  public ContrlWriter() {
    factory = EDIOutputFactory.newFactory();
    factory.setProperty(EDIOutputFactory.TRUNCATE_EMPTY_ELEMENTS, true);
    // CONTRL repeats the partner's own references, and those may be what was wrong with the
    // interchange (too long, an unknown qualifier). That must not stop the answer.
    factory.setErrorReporter((error, writer, location, data, typeReference) -> {});
    try {
      envelope = SchemaFactory.newFactory().getControlSchema("EDIFACT", new String[] {"UNOC", "3"});
    } catch (EDISchemaException e) {
      throw new IllegalStateException("StAEDI has no envelope schema for UNOC:3", e);
    }
  }

  /**
   * Acknowledges an interchange.
   *
   * @param received the interchange, as far as it could be read
   * @param problems everything wrong with it; empty means it is accepted
   * @param controlReference the bridge's own unique reference for this answer (at most 14
   *     characters)
   * @param preparedAt the time to put on the answer
   * @return the CONTRL interchange, or empty if there must not or cannot be one: a CONTRL is never
   *     answered with a CONTRL, and an interchange without sender, recipient or control reference
   *     can't be answered
   */
  public Optional<String> write(
      Interchange received,
      List<Problem> problems,
      String controlReference,
      LocalDateTime preparedAt) {
    if (isAcknowledgement(received) || !isAddressable(received)) {
      return Optional.empty();
    }
    List<Part> body = new ArrayList<>();
    body.add(part("UNH", "1", List.of("CONTRL", "D", "3", "UN")));
    body.addAll(problems.isEmpty() ? List.of(accepted(received)) : refused(received, problems));
    body.add(part("UNT", String.valueOf(body.size() + 1), "1"));

    List<Part> interchange = new ArrayList<>();
    interchange.add(
        part(
            "UNB",
            List.of("UNOC", "3"),
            party(received.recipient()), // the answer goes back: their recipient is the sender
            party(received.sender()),
            List.of(DATE.format(preparedAt), TIME.format(preparedAt)),
            controlReference,
            "",
            "",
            "",
            "",
            "",
            received.test() ? "1" : ""));
    interchange.addAll(body);
    interchange.add(part("UNZ", "1", controlReference));
    return Optional.of(serialize(interchange));
  }

  private static boolean isAcknowledgement(Interchange received) {
    return !received.messages().isEmpty()
        && received.messages().stream().allMatch(message -> message.type().equals("CONTRL"));
  }

  private static boolean isAddressable(Interchange received) {
    return !received.sender().id().isBlank()
        && !received.recipient().id().isBlank()
        && !received.controlReference().isBlank();
  }

  private static Part accepted(Interchange received) {
    return part(
        "UCI",
        received.controlReference(),
        party(received.sender()),
        party(received.recipient()),
        ACKNOWLEDGED);
  }

  private static List<Part> refused(Interchange received, List<Problem> problems) {
    List<Part> messages = new ArrayList<>();
    for (Message message : received.messages()) {
      List<Problem> inMessage =
          problems.stream()
              .filter(problem -> problem.messageReference().equals(message.reference()))
              .toList();
      if (!message.reference().isEmpty() && !inMessage.isEmpty()) {
        messages.addAll(refusedMessage(message, inMessage));
      }
    }

    // One error fits: take the first that says more than "unspecified"
    Optional<Problem> inEnvelope =
        problems.stream()
            .filter(problem -> problem.messageReference().isEmpty())
            .min(Comparator.comparing(ContrlWriter::isUnspecified));
    Object error = "";
    Object segment = "";
    Object element = "";
    if (inEnvelope.isPresent()) {
      Problem problem = inEnvelope.get();
      error = SyntaxErrorCode.of(problem).code();
      if (problem.segmentTag().equals("UNB") || problem.segmentTag().equals("UNZ")) {
        segment = problem.segmentTag();
        element = elementPosition(problem);
      }
    } else if (messages.isEmpty()) {
      error = SyntaxErrorCode.UNSPECIFIED.code(); // a refusal always gives a reason
    }
    List<Part> parts = new ArrayList<>();
    parts.add(
        part(
            "UCI",
            received.controlReference(),
            party(received.sender()),
            party(received.recipient()),
            REJECTED,
            error,
            segment,
            element));
    parts.addAll(messages);
    return parts;
  }

  private static boolean isUnspecified(Problem problem) {
    return SyntaxErrorCode.of(problem) == SyntaxErrorCode.UNSPECIFIED;
  }

  private static List<Part> refusedMessage(Message message, List<Problem> problems) {
    // Errors in UNH and UNT, and about the message as a whole, belong in UCM, not in UCS
    Optional<Problem> inHeaderOrTrailer =
        problems.stream().filter(ContrlWriter::isInHeaderOrTrailer).findFirst();
    Optional<Problem> aboutMessage =
        inHeaderOrTrailer.or(
            () -> problems.stream().filter(problem -> problem.segmentPosition() < 1).findFirst());

    List<Part> parts = new ArrayList<>();
    parts.add(
        part(
            "UCM",
            message.reference(),
            List.of(
                message.type(),
                message.version(),
                message.release(),
                message.agency(),
                message.associationCode()),
            REJECTED,
            aboutMessage.map(problem -> SyntaxErrorCode.of(problem).code()).orElse(""),
            inHeaderOrTrailer.map(Problem::segmentTag).orElse(""),
            inHeaderOrTrailer.map(ContrlWriter::elementPosition).orElse(List.of())));

    problems.stream()
        .filter(problem -> problem.segmentPosition() >= 1 && !isInHeaderOrTrailer(problem))
        .collect(
            Collectors.groupingBy(ContrlWriter::segmentPosition, TreeMap::new, Collectors.toList()))
        .entrySet()
        .stream()
        .limit(MAX_SEGMENTS)
        .forEach(entry -> parts.addAll(refusedSegment(entry.getKey(), entry.getValue())));
    return parts;
  }

  private static List<Part> refusedSegment(int position, List<Problem> problems) {
    List<Part> parts = new ArrayList<>();
    String error =
        problems.stream()
            .filter(problem -> problem.elementPosition() < 1)
            .findFirst()
            .map(problem -> SyntaxErrorCode.of(problem).code())
            .orElse("");
    parts.add(part("UCS", String.valueOf(position), error));
    problems.stream()
        .filter(problem -> problem.elementPosition() >= 1)
        .map(problem -> part("UCD", SyntaxErrorCode.of(problem).code(), elementPosition(problem)))
        .distinct()
        .limit(MAX_ELEMENTS)
        .forEach(parts::add);
    return parts;
  }

  private static boolean isInHeaderOrTrailer(Problem problem) {
    return problem.segmentTag().equals("UNH") || problem.segmentTag().equals("UNT");
  }

  /** 0096: UNH is 1. A missing segment is reported at the last segment before the gap. */
  private static int segmentPosition(Problem problem) {
    boolean missing = problem.code().equals("MANDATORY_SEGMENT_MISSING");
    return missing ? Math.max(problem.segmentPosition() - 1, 1) : problem.segmentPosition();
  }

  /**
   * S011: CONTRL counts the segment tag as position 1, so the first data element is 2. Components
   * count from 1.
   */
  private static List<String> elementPosition(Problem problem) {
    if (problem.elementPosition() < 1) {
      return List.of();
    }
    return List.of(
        String.valueOf(problem.elementPosition() + 1),
        problem.componentPosition() < 1 ? "" : String.valueOf(problem.componentPosition()));
  }

  private static List<String> party(Interchange.Party party) {
    return List.of(party.id(), party.qualifier());
  }

  /** A segment to write: each element is a list of components. */
  private record Part(String tag, List<List<String>> elements) {}

  /** An element is a string, or a list of strings if it is a composite. */
  @SuppressWarnings("unchecked")
  private static Part part(String tag, Object... elements) {
    List<List<String>> all = new ArrayList<>();
    for (Object element : elements) {
      all.add(element instanceof List<?> list ? (List<String>) list : List.of((String) element));
    }
    return new Part(tag, all);
  }

  private String serialize(List<Part> segments) {
    var out = new ByteArrayOutputStream();
    try (EDIStreamWriter writer = factory.createEDIStreamWriter(out, "UTF-8")) {
      writer.setControlSchema(envelope);
      writer.startInterchange();
      for (Part segment : segments) {
        writer.writeStartSegment(segment.tag());
        for (List<String> components : segment.elements()) {
          writer.writeStartElement();
          if (components.size() == 1) {
            writer.writeElementData(components.getFirst());
          } else {
            for (String component : components) {
              writer.writeComponent(component);
            }
          }
          writer.endElement();
        }
        writer.writeEndSegment();
      }
      writer.endInterchange();
    } catch (EDIStreamException e) {
      throw new IllegalStateException("Could not write the CONTRL message", e);
    }
    return out.toString(StandardCharsets.UTF_8);
  }
}
