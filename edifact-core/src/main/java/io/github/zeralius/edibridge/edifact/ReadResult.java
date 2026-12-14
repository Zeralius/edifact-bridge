package io.github.zeralius.edibridge.edifact;

import java.util.List;
import java.util.Optional;

/**
 * What came out of reading an interchange: the interchange, as far as it could be read, and every
 * problem found on the way. The reader doesn't stop at the first problem, so a partner gets the
 * whole list at once.
 *
 * @param interchange the interchange; empty if the input couldn't be read as EDIFACT at all
 * @param problems everything wrong with it; empty if it is valid
 */
public record ReadResult(Optional<Interchange> interchange, List<Problem> problems) {

  public ReadResult {
    problems = List.copyOf(problems);
  }

  public boolean valid() {
    return interchange.isPresent() && problems.isEmpty();
  }
}
