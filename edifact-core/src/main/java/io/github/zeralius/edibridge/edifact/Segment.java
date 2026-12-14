package io.github.zeralius.edibridge.edifact;

import java.util.List;

/**
 * One EDIFACT segment, as read: its tag, where it was in the message, and its data elements. Each
 * element is a list of components; a simple element has one component.
 *
 * <p>Positions are 1-based, as in the EDIFACT directories: {@code value(2, 1)} of {@code
 * NAD+SU+4000001000005::9} is {@code 4000001000005}. A missing element or component reads as an
 * empty string, never null, so mapping code doesn't need null checks.
 *
 * @param tag the segment tag, e.g. {@code NAD}
 * @param position the segment's position in the message, counting from UNH as 1
 * @param elements the data elements; each is a list of components
 */
public record Segment(String tag, int position, List<List<String>> elements) implements EdiNode {

  public Segment {
    elements = elements.stream().map(List::copyOf).toList();
  }

  /** The value of one component; empty if the segment doesn't have it. */
  public String value(int element, int component) {
    if (element < 1 || element > elements.size()) {
      return "";
    }
    List<String> components = elements.get(element - 1);
    if (component < 1 || component > components.size()) {
      return "";
    }
    return components.get(component - 1);
  }

  /** The value of a simple element, or the first component of a composite. */
  public String value(int element) {
    return value(element, 1);
  }

  /**
   * True if the given component holds exactly this value (EDIFACT qualifiers are case-sensitive).
   */
  public boolean has(int element, int component, String expected) {
    return value(element, component).equals(expected);
  }
}
