package io.github.zeralius.edibridge.wms;

import io.github.zeralius.edibridge.wms.BridgeClient.Answer;
import io.github.zeralius.edibridge.wms.ShipmentStore.Due;
import io.github.zeralius.edibridge.wms.ShipmentStore.Status;
import java.time.Duration;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Reports shipments to the bridge, one per transaction, the same way the bridge delivers its
 * documents to the warehouse: at least once, with a growing pause while the bridge is down, and
 * without a last attempt. A shipment the bridge refuses waits for someone to correct it.
 */
@Component
class ShipmentRelay {

  private static final Logger log = LoggerFactory.getLogger(ShipmentRelay.class);

  private final ShipmentStore store;
  private final BridgeClient bridge;
  private final TransactionTemplate transaction;
  private final WmsProperties.Bridge settings;

  ShipmentRelay(
      ShipmentStore store,
      BridgeClient bridge,
      TransactionTemplate transaction,
      WmsProperties properties) {
    this.store = store;
    this.bridge = bridge;
    this.transaction = transaction;
    this.settings = properties.bridge();
  }

  @Scheduled(fixedDelayString = "${wms.bridge.poll-interval:500ms}")
  void reportDue() {
    boolean goOn = true;
    while (goOn) {
      goOn = Boolean.TRUE.equals(transaction.execute(status -> reportNext()));
    }
  }

  /** Returns false if there is nothing to do, or the bridge is better left alone for now. */
  private boolean reportNext() {
    Optional<Due> next = store.lockNext();
    if (next.isEmpty()) {
      return false;
    }
    Due shipment = next.get();
    Answer answer = bridge.report(shipment.payload());
    return switch (answer.outcome()) {
      case REPORTED -> {
        store.answered(shipment, Status.REPORTED, answer.text());
        log.info("Reported shipment {} to the bridge", shipment.number());
        yield true;
      }
      case REFUSED -> {
        store.answered(shipment, Status.REFUSED, answer.text());
        log.error("The bridge refused shipment {}: {}", shipment.number(), answer.text());
        yield true;
      }
      case UNAVAILABLE -> {
        Duration pause = pauseAfter(shipment.attempts());
        store.retryLater(shipment, answer.text(), pause);
        log.warn(
            "Could not report shipment {} (attempt {}), next try in {}: {}",
            shipment.number(),
            shipment.attempts() + 1,
            pause,
            answer.text());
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
