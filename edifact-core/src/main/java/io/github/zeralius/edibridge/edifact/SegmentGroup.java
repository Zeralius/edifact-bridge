package io.github.zeralius.edibridge.edifact;

import java.util.List;

/**
 * A segment group (a "loop" in StAEDI's words), e.g. {@code SG2} = NAD with its LOC, RFF and CTA.
 * Its first child is always the group's trigger segment.
 *
 * @param code the group's code from the message schema, e.g. {@code SG2}
 * @param children the segments and nested groups, in message order
 */
public record SegmentGroup(String code, List<EdiNode> children)
    implements EdiNode, SegmentContainer {

  public SegmentGroup {
    children = List.copyOf(children);
  }

  /** The segment that opens the group, e.g. the NAD of an SG2. */
  public Segment trigger() {
    return (Segment) children.getFirst();
  }
}
