package io.github.zeralius.edibridge.edifact;

import io.xlate.edi.schema.EDIReference;
import io.xlate.edi.schema.EDISimpleType;
import io.xlate.edi.stream.EDIInputFactory;
import io.xlate.edi.stream.EDIStreamEvent;
import io.xlate.edi.stream.EDIStreamException;
import io.xlate.edi.stream.EDIStreamReader;
import io.xlate.edi.stream.Location;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Reads an EDIFACT interchange into an {@link Interchange}: envelope, messages, and each message as
 * a tree of segments and segment groups.
 *
 * <p>StAEDI does the hard part. It finds the delimiters (from UNA, or the defaults), checks the
 * envelope (UNB/UNZ and UNH/UNT: control references and counts), and, with a message schema from
 * {@link MessageSchemas}, checks every segment's place, every element's length, type and presence,
 * and reports the segment groups. This class turns StAEDI's stream of events into the tree, and its
 * validation events into {@link Problem}s.
 *
 * <p>Reading never stops at the first problem: everything StAEDI can still make sense of is read,
 * so a partner gets the full list of what is wrong. Only input that isn't EDIFACT at all ends the
 * read early.
 *
 * <p>Thread-safe: one instance can serve any number of requests.
 */
public class EdifactReader {

  private final EDIInputFactory factory;
  private final MessageSchemas schemas;

  public EdifactReader(MessageSchemas schemas) {
    this.schemas = schemas;
    this.factory = EDIInputFactory.newFactory();
    // Line breaks between segments are common in files and harmless; don't count them as data
    factory.setProperty(EDIInputFactory.EDI_IGNORE_EXTRANEOUS_CHARACTERS, true);
  }

  /** Reads an interchange given as text (the API's case: HTTP already decoded the characters). */
  public ReadResult read(String edifact) {
    return read(new ByteArrayInputStream(edifact.getBytes(StandardCharsets.UTF_8)));
  }

  /** Reads an interchange from UTF-8 bytes. */
  public ReadResult read(InputStream utf8) {
    var events = new EventHandler();
    try (EDIStreamReader reader = factory.createEDIStreamReader(utf8)) {
      while (reader.hasNext()) {
        events.on(reader.next(), reader);
      }
    } catch (EDIStreamException e) {
      if (events.header == null) {
        events.problems.add(Problem.general("NOT_EDIFACT", unreadable(e)));
        return new ReadResult(Optional.empty(), events.problems);
      }
      // The envelope was readable: keep what was read, and say where it broke off
      events.problems.add(Problem.general("SYNTAX_ERROR", reason(e)));
    } catch (IOException e) {
      events.problems.add(Problem.general("READ_FAILED", "Could not read the input: " + e));
      return new ReadResult(Optional.empty(), events.problems);
    }
    return new ReadResult(events.interchange(), events.problems);
  }

  private static String unreadable(EDIStreamException e) {
    return "The input can't be read as an EDIFACT interchange: " + reason(e);
  }

  private static String reason(EDIStreamException e) {
    return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
  }

  /** Builds the tree from StAEDI's events. One instance per read. */
  private final class EventHandler {

    final List<Problem> problems = new ArrayList<>();

    // the interchange
    Segment header;
    final List<Message> messages = new ArrayList<>();
    boolean sawTrailer;
    final List<String> extraInterchanges = new ArrayList<>(); // their references; all are refused

    // the last element StAEDI found wrong, so that it isn't reported twice
    Location reported;

    // the message being read
    Segment messageHeader;
    int messageStart; // StAEDI's segment position of the UNH, to number segments from UNH = 1
    final Deque<List<EdiNode>> open = new ArrayDeque<>(); // the body, then one list per open group
    final Deque<String> openGroups = new ArrayDeque<>();

    // the segment being read
    String tag;
    int position;
    List<List<String>> elements;

    void on(EDIStreamEvent event, EDIStreamReader reader) {
      switch (event) {
        case START_SEGMENT -> {
          tag = reader.getText();
          position = positionInMessage(reader.getLocation());
          elements = new ArrayList<>();
        }
        case ELEMENT_DATA -> {
          addElementData(reader.getLocation(), reader.getText());
          checkNumber(reader);
        }
        case END_SEGMENT -> endSegment(reader);
        case START_LOOP -> {
          open.push(new ArrayList<>());
          openGroups.push(reader.getReferenceCode());
        }
        case END_LOOP -> {
          List<EdiNode> children = open.pop();
          open.peek().add(new SegmentGroup(openGroups.pop(), children));
        }
        case SEGMENT_ERROR, ELEMENT_DATA_ERROR, ELEMENT_OCCURRENCE_ERROR -> {
          if (extraInterchanges.isEmpty()) {
            Problem problem = problem(event, reader);
            problems.add(
                messageHeader == null ? problem : problem.inMessage(messageHeader.value(1)));
            if (event == EDIStreamEvent.ELEMENT_DATA_ERROR) {
              reported = reader.getLocation().copy();
            }
          }
        }
        default -> {
          // interchange, group and transaction boundaries are seen as UNB/UNH/UNT/UNZ segments
        }
      }
    }

    private void addElementData(Location location, String value) {
      if (location.getElementOccurrence() > 1) {
        return; // repetitions (syntax 4 only) aren't used by the supported messages
      }
      int element = location.getElementPosition();
      int component = Math.max(location.getComponentPosition(), 1);
      while (elements.size() < element) {
        elements.add(new ArrayList<>());
      }
      List<String> components = elements.get(element - 1);
      while (components.size() < component) {
        components.add("");
      }
      components.set(component - 1, value);
    }

    private void endSegment(EDIStreamReader reader) {
      var segment = new Segment(tag, position, elements);
      switch (tag) {
        case "UNB" -> {
          if (header == null) {
            header = segment;
          } else {
            extraInterchanges.add(segment.value(5));
          }
        }
        case "UNZ" -> sawTrailer = true;
        case "UNG", "UNE" -> {
          // functional groups are rare in EDIFACT and carry nothing the bridge needs
        }
        case "UNH" -> {
          if (extraInterchanges.isEmpty()) {
            startMessage(segment, reader);
          }
        }
        case "UNT" -> endMessage();
        default -> {
          if (messageHeader != null) {
            open.peek().add(segment);
          }
        }
      }
    }

    private void startMessage(Segment header, EDIStreamReader reader) {
      var unh = new Segment(header.tag(), 1, header.elements());
      messageHeader = unh;
      messageStart = reader.getLocation().getSegmentPosition();
      open.clear();
      openGroups.clear();
      open.push(new ArrayList<>());
      String type = unh.value(2, 1);
      String directory = unh.value(2, 2) + unh.value(2, 3);
      schemas
          .find(directory, type)
          .ifPresentOrElse(
              reader::setTransactionSchema,
              () ->
                  problems.add(
                      Problem.at(
                              unh,
                              "UNSUPPORTED_MESSAGE",
                              "Message type %s %s:%s is not supported; only its envelope was checked"
                                  .formatted(type, unh.value(2, 2), unh.value(2, 3)))
                          .inMessage(unh.value(1))));
    }

    private void endMessage() {
      if (messageHeader == null) {
        return;
      }
      Segment unh = messageHeader;
      messages.add(
          new Message(
              unh.value(1),
              unh.value(2, 1),
              unh.value(2, 2),
              unh.value(2, 3),
              unh.value(2, 4),
              unh.value(2, 5),
              open.peekLast()));
      messageHeader = null;
    }

    /**
     * StAEDI accepts {@code 1E9} as a number, and the mappers would calculate with it. Anything
     * else that isn't a plain number StAEDI reports itself.
     */
    private void checkNumber(EDIStreamReader reader) {
      String value = reader.getText();
      if (value.isEmpty()
          || !extraInterchanges.isEmpty()
          || !isNumeric(reader.getSchemaTypeReference())
          || EdifactNumbers.isPlain(value)
          || sameElement(reader.getLocation(), reported)) {
        return;
      }
      Location location = reader.getLocation();
      var problem =
          new Problem(
              "INVALID_NUMBER",
              "'%s' is not a number as EDIFACT writes it: digits, a decimal mark, a minus sign"
                  .formatted(value),
              "",
              location.getSegmentTag(),
              positionInMessage(location),
              location.getElementPosition(),
              Math.max(location.getComponentPosition(), 1));
      problems.add(messageHeader == null ? problem : problem.inMessage(messageHeader.value(1)));
    }

    private static boolean isNumeric(EDIReference reference) {
      return reference != null
          && reference.getReferencedType() instanceof EDISimpleType type
          && (type.getBase() == EDISimpleType.Base.DECIMAL
              || type.getBase() == EDISimpleType.Base.NUMERIC);
    }

    private static boolean sameElement(Location a, Location b) {
      return b != null
          && a.getSegmentPosition() == b.getSegmentPosition()
          && a.getElementPosition() == b.getElementPosition()
          && a.getComponentPosition() == b.getComponentPosition();
    }

    private Problem problem(EDIStreamEvent event, EDIStreamReader reader) {
      Location location = reader.getLocation();
      String code = reader.getErrorType().name();
      String segmentTag =
          event == EDIStreamEvent.SEGMENT_ERROR ? reader.getText() : location.getSegmentTag();
      int segment = positionInMessage(location);
      int element = event == EDIStreamEvent.SEGMENT_ERROR ? 0 : location.getElementPosition();
      int component =
          event == EDIStreamEvent.SEGMENT_ERROR ? 0 : Math.max(location.getComponentPosition(), 0);
      String text = code.toLowerCase(Locale.ROOT).replace('_', ' ');
      String message = Character.toUpperCase(text.charAt(0)) + text.substring(1);
      if (event != EDIStreamEvent.SEGMENT_ERROR) {
        String reference = reader.getReferenceCode();
        if (reference != null && !reference.isEmpty()) {
          message += " (data element " + elementNumber(reference) + ")";
        }
        if (event == EDIStreamEvent.ELEMENT_DATA_ERROR && reader.getText() != null) {
          message += ": '" + reader.getText() + "'";
        }
      }
      return new Problem(code, message, "", segmentTag, segment, element, component);
    }

    /**
     * {@code DE1004} (message schemas) or {@code 74} (StAEDI's envelope schema) to {@code 0074}.
     */
    private static String elementNumber(String reference) {
      String digits = reference.startsWith("DE") ? reference.substring(2) : reference;
      return digits.matches("\\d{1,4}") ? "0".repeat(4 - digits.length()) + digits : reference;
    }

    /** Segments are numbered from UNH = 1 inside a message, as partners count them. */
    private int positionInMessage(Location location) {
      return messageHeader == null ? 0 : location.getSegmentPosition() - messageStart + 1;
    }

    Optional<Interchange> interchange() {
      if (header == null) {
        problems.add(Problem.general("NO_INTERCHANGE", "No UNB segment: not an interchange"));
        return Optional.empty();
      }
      if (!extraInterchanges.isEmpty()) {
        problems.add(
            Problem.general(
                "MORE_THAN_ONE_INTERCHANGE",
                "The input holds %d interchanges (%s, %s); send each in a request of its own. None of them was accepted"
                    .formatted(
                        extraInterchanges.size() + 1,
                        header.value(5),
                        String.join(", ", extraInterchanges))));
      }
      if (!sawTrailer) {
        problems.add(Problem.general("NO_TRAILER", "The interchange ends without its UNZ segment"));
      }
      return Optional.of(
          new Interchange(
              header.value(1, 1) + ":" + header.value(1, 2),
              new Interchange.Party(header.value(2, 1), header.value(2, 2)),
              new Interchange.Party(header.value(3, 1), header.value(3, 2)),
              preparedAt(header),
              header.value(5),
              header.value(11).equals("1"),
              messages));
    }

    /** UNB 0017 is YYMMDD in syntax version 3 and CCYYMMDD in version 4; 0019 is HHMM. */
    private LocalDateTime preparedAt(Segment unb) {
      String date = unb.value(4, 1);
      String time = unb.value(4, 2);
      String pattern = date.length() == 6 ? "yyMMddHHmm" : "yyyyMMddHHmm";
      try {
        return LocalDateTime.parse(date + time, DateTimeFormatter.ofPattern(pattern));
      } catch (DateTimeParseException e) {
        problems.add(
            Problem.at(
                unb,
                4,
                1,
                "INVALID_DATE",
                "Preparation date and time '%s:%s' is not a valid date".formatted(date, time)));
        return null;
      }
    }
  }
}
