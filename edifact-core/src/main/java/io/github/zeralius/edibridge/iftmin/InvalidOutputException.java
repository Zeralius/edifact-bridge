package io.github.zeralius.edibridge.iftmin;

import io.github.zeralius.edibridge.edifact.Problem;
import java.util.List;
import java.util.stream.Collectors;

/**
 * The bridge wrote a message that fails its own check. That is a mistake in the bridge, not in the
 * shipment: the message must not go out, and the shipment can be tried again once it is fixed.
 */
public class InvalidOutputException extends RuntimeException {

  private final transient List<Problem> problems;

  InvalidOutputException(String controlReference, List<Problem> problems) {
    super(
        "The message in interchange %s is not valid: %s"
            .formatted(
                controlReference,
                problems.stream()
                    .map(problem -> problem.detail() + " at " + problem.location())
                    .collect(Collectors.joining("; "))));
    this.problems = List.copyOf(problems);
  }

  public List<Problem> problems() {
    return problems;
  }
}
