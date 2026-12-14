package io.github.zeralius.edibridge.edifact;

import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/** Something that holds segments and segment groups: a message body or a segment group. */
public interface SegmentContainer {

  List<EdiNode> children();

  /** The segments directly in this container with this tag, in order. */
  default List<Segment> segments(String tag) {
    return children().stream()
        .filter(node -> node instanceof Segment segment && segment.tag().equals(tag))
        .map(Segment.class::cast)
        .toList();
  }

  /** The first segment directly in this container with this tag that matches. */
  default Optional<Segment> segment(String tag, Predicate<Segment> matching) {
    return segments(tag).stream().filter(matching).findFirst();
  }

  /** The first segment directly in this container with this tag. */
  default Optional<Segment> segment(String tag) {
    return segment(tag, segment -> true);
  }

  /** The segment groups directly in this container with this code (e.g. {@code SG15}), in order. */
  default List<SegmentGroup> groups(String code) {
    return children().stream()
        .filter(node -> node instanceof SegmentGroup group && group.code().equals(code))
        .map(SegmentGroup.class::cast)
        .toList();
  }
}
