package io.github.zeralius.edibridge.service;

import org.slf4j.MDC;

/**
 * Says which interchange the log lines are about, as fields of their own in structured logs. With
 * them, one search finds everything that happened to an interchange, from its receipt to its
 * delivery:
 *
 * <pre>{@code
 * try (var _ = LogContext.of(partner, reference)) {
 *   log.info(...);
 * }
 * }</pre>
 */
final class LogContext implements AutoCloseable {

  /** The GLN of whoever sent the interchange, or of the carrier it is for. */
  static final String PARTNER = "partner";

  /** The interchange's control reference. */
  static final String INTERCHANGE = "interchange";

  private LogContext() {}

  static LogContext of(String partner, String controlReference) {
    MDC.put(PARTNER, partner);
    MDC.put(INTERCHANGE, controlReference);
    return new LogContext();
  }

  @Override
  public void close() {
    MDC.remove(PARTNER);
    MDC.remove(INTERCHANGE);
  }
}
