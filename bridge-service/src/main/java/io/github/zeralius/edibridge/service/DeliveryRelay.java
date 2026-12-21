package io.github.zeralius.edibridge.service;

import io.github.zeralius.edibridge.service.Outbox.Due;
import java.time.Duration;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Delivers the outbox to the warehouse, one document per transaction.
 *
 * <ul>
 *   <li>At least once: a crash after the warehouse said yes but before the commit delivers the
 *       document again, with the same message id. The warehouse recognises it by that.
 *   <li>A warehouse that can't be reached gets another try after a pause that doubles up to a
 *       limit. There is no last attempt: a weekend of downtime must not lose a delivery.
 *   <li>A document the warehouse refuses is parked and logged as an error. Trying again would not
 *       help, and the documents after it must not wait for it. An invoice for a delivery the
 *       warehouse doesn't know is such a case.
 *   <li>Several instances of the bridge can run: each locks the row it is working on.
 * </ul>
 */
@Component
class DeliveryRelay {

  private static final Logger log = LoggerFactory.getLogger(DeliveryRelay.class);

  private final Outbox outbox;
  private final WmsClient wms;
  private final TransactionTemplate transaction;
  private final BridgeProperties.Wms settings;

  DeliveryRelay(
      Outbox outbox, WmsClient wms, TransactionTemplate transaction, BridgeProperties properties) {
    this.outbox = outbox;
    this.wms = wms;
    this.transaction = transaction;
    this.settings = properties.wms();
  }

  @Scheduled(fixedDelayString = "${edibridge.wms.poll-interval:500ms}")
  void deliverDue() {
    boolean goOn = true;
    while (goOn) {
      goOn = Boolean.TRUE.equals(transaction.execute(status -> deliverNext()));
    }
  }

  /** Returns false if there is nothing to do, or the warehouse is better left alone for now. */
  private boolean deliverNext() {
    Optional<Due> next = outbox.lockNext();
    if (next.isEmpty()) {
      return false;
    }
    Due delivery = next.get();
    try (var _ = LogContext.of(delivery.partner(), delivery.controlReference())) {
      return deliver(delivery);
    }
  }

  private boolean deliver(Due delivery) {
    return switch (wms.deliver(delivery.documentType(), delivery.messageId(), delivery.payload())) {
      case WmsClient.Outcome.Delivered() -> {
        outbox.markDelivered(delivery);
        log.info("Delivered {} to the warehouse", delivery.documentNumber());
        yield true;
      }
      case WmsClient.Outcome.Refused(String error) -> {
        outbox.park(delivery, error);
        log.error("The warehouse refused {}, parked: {}", delivery.documentNumber(), error);
        yield true;
      }
      case WmsClient.Outcome.Unavailable(String error) -> {
        Duration pause = pauseAfter(delivery.attempts());
        outbox.retryLater(delivery, error, pause);
        log.warn(
            "Could not deliver {} (attempt {}), next try in {}: {}",
            delivery.documentNumber(),
            delivery.attempts() + 1,
            pause,
            error);
        yield false;
      }
    };
  }

  private Duration pauseAfter(int earlierAttempts) {
    // 20 doublings turn even a millisecond into a quarter of an hour; more could overflow
    Duration pause = settings.firstRetryAfter().multipliedBy(1L << Math.min(earlierAttempts, 20));
    return pause.compareTo(settings.maxRetryAfter()) < 0 ? pause : settings.maxRetryAfter();
  }
}
