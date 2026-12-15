package io.github.zeralius.edibridge.service;

import io.github.zeralius.edibridge.edifact.Interchange;
import io.github.zeralius.edibridge.edifact.Problem;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * An interchange the bridge has answered.
 *
 * @param contentHash identifies the content, so a resend can be told from a reused reference
 * @param problems why it was refused; empty if it was accepted
 * @param contrl the CONTRL message that answered it, or null if there was none
 */
record StoredInterchange(
    UUID id,
    Status status,
    Interchange.Party sender,
    Interchange.Party recipient,
    String controlReference,
    boolean test,
    String contentHash,
    List<Problem> problems,
    String contrl,
    Instant receivedAt) {

  enum Status {
    ACCEPTED,
    REFUSED
  }
}
