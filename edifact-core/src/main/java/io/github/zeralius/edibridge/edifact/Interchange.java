package io.github.zeralius.edibridge.edifact;

import java.time.LocalDateTime;
import java.util.List;

/**
 * An EDIFACT interchange: the envelope (UNB ... UNZ) one partner sends to another, with its
 * messages.
 *
 * @param syntax the syntax identifier and version, e.g. {@code UNOC:3}
 * @param sender who sent it (UNB 0004), with its code qualifier, e.g. {@code 14} for a GLN
 * @param recipient who it is for (UNB 0010)
 * @param preparedAt when the sender prepared it (UNB 0017 and 0019)
 * @param controlReference the sender's unique number for this interchange (UNB 0020); a partner
 *     resending the same interchange uses the same number
 * @param test true if the test indicator (UNB 0035) is set
 * @param messages the messages, in order
 */
public record Interchange(
    String syntax,
    Party sender,
    Party recipient,
    LocalDateTime preparedAt,
    String controlReference,
    boolean test,
    List<Message> messages) {

  public Interchange {
    messages = List.copyOf(messages);
  }

  /** An interchange partner: an identification and what kind of code it is. */
  public record Party(String id, String qualifier) {}
}
