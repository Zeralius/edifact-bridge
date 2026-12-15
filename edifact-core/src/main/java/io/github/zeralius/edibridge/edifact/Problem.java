package io.github.zeralius.edibridge.edifact;

/**
 * Something wrong with an interchange, with enough of a location for a person to find it.
 *
 * @param code a stable, machine-readable code, e.g. {@code MANDATORY_SEGMENT_MISSING} (StAEDI's
 *     validation codes) or {@code LINE_COUNT_MISMATCH} (the bridge's own checks)
 * @param detail what is wrong, in plain words
 * @param messageReference the message concerned (UNH 0062), or empty for the envelope
 * @param segmentTag the segment concerned, or empty
 * @param segmentPosition the segment's position in its message (UNH = 1), or 0 if unknown
 * @param elementPosition the data element's position in the segment, or 0 if not about an element
 * @param componentPosition the component's position in the element, or 0
 */
public record Problem(
    String code,
    String detail,
    String messageReference,
    String segmentTag,
    int segmentPosition,
    int elementPosition,
    int componentPosition) {

  /** The sender already used this interchange's control reference for a different interchange. */
  public static final String CONTROL_REFERENCE_REUSED = "CONTROL_REFERENCE_REUSED";

  /** A problem not tied to one place, e.g. "the input is not EDIFACT". */
  public static Problem general(String code, String detail) {
    return new Problem(code, detail, "", "", 0, 0, 0);
  }

  /** A problem with a whole segment. */
  public static Problem at(Segment segment, String code, String detail) {
    return new Problem(code, detail, "", segment.tag(), segment.position(), 0, 0);
  }

  /** A problem with one element or component of a segment. */
  public static Problem at(
      Segment segment, int element, int component, String code, String detail) {
    return new Problem(code, detail, "", segment.tag(), segment.position(), element, component);
  }

  /** The same problem, tied to a message. */
  public Problem inMessage(String reference) {
    return new Problem(
        code, detail, reference, segmentTag, segmentPosition, elementPosition, componentPosition);
  }

  /** {@code NAD (segment 7), element 2, component 1}: where to look, for log lines and errors. */
  public String location() {
    var where = new StringBuilder();
    if (!messageReference.isEmpty()) {
      where.append("message ").append(messageReference);
    }
    if (!segmentTag.isEmpty()) {
      if (!where.isEmpty()) {
        where.append(", ");
      }
      where.append(segmentTag);
      if (segmentPosition > 0) {
        where.append(" (segment ").append(segmentPosition).append(')');
      }
      if (elementPosition > 0) {
        where.append(", element ").append(elementPosition);
      }
      if (componentPosition > 0) {
        where.append(", component ").append(componentPosition);
      }
    }
    return where.toString();
  }
}
