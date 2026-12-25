package io.github.zeralius.edibridge.service;

import io.github.zeralius.edibridge.service.Outbox.Due;
import io.github.zeralius.edibridge.service.Receivers.Receiver;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Delivers the outbox to its receivers, one document per transaction.
 *
 * <ul>
 *   <li>At least once: a crash after the receiver said yes but before the commit delivers the
 *       document again, with the same message id. The receiver recognises it by that.
 *   <li>A receiver that can't be reached gets another try after a pause that doubles up to a limit.
 *       There is no last attempt: a weekend of downtime must not lose a delivery.
 *   <li>A document the receiver refuses is parked and logged as an error. Trying again would not
 *       help, and the documents after it must not wait for it. An invoice for a delivery the
 *       warehouse doesn't know is such a case.
 *   <li>Each receiver has a thread of its own. One that is down, slow or refuses documents doesn't
 *       hold up the others, and none of them gets a document again because of another.
 *   <li>Several instances of the bridge can run: each locks the row it is working on.
 * </ul>
 */
@Component
class DeliveryRelay {

  private static final Logger log = LoggerFactory.getLogger(DeliveryRelay.class);

  private final Outbox outbox;
  private final Receivers receivers;
  private final ReceiverClient client;
  private final TransactionTemplate transaction;
  private final BridgeProperties.Wms settings;

  private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
  private final Set<String> busy = ConcurrentHashMap.newKeySet();
  private volatile boolean stopping;

  DeliveryRelay(
      Outbox outbox,
      Receivers receivers,
      ReceiverClient client,
      TransactionTemplate transaction,
      BridgeProperties properties) {
    this.outbox = outbox;
    this.receivers = receivers;
    this.client = client;
    this.transaction = transaction;
    this.settings = properties.wms();
  }

  /** Starts a round for every receiver whose last one is over, and waits for none of them. */
  @Scheduled(fixedDelayString = "${edibridge.wms.poll-interval:500ms}")
  void poll() {
    for (Receiver receiver : receivers.all()) {
      if (!stopping && busy.add(receiver.name())) {
        try {
          threads.execute(() -> round(receiver.name()));
        } catch (RuntimeException e) { // it is shutting down
          busy.remove(receiver.name());
          throw e;
        }
      }
    }
  }

  private void round(String receiver) {
    try {
      deliverDue(receiver);
    } catch (RuntimeException e) { // no database, for example; the next round tries again
      log.error("Could not look for deliveries to {}", receiver, e);
    } finally {
      busy.remove(receiver);
    }
  }

  /** Delivers what is due for this receiver. */
  void deliverDue(String receiver) {
    boolean goOn = true;
    while (goOn && !stopping) {
      goOn = Boolean.TRUE.equals(transaction.execute(status -> deliverNext(receiver)));
    }
  }

  /** Lets the requests that are on their way finish. */
  @PreDestroy
  void stop() {
    stopping = true;
    threads.close();
  }

  /** What waits for a receiver that somebody has removed or renamed would wait without a word. */
  @EventListener(ApplicationReadyEvent.class)
  void reportWhatNobodyFetches() {
    outbox
        .waitingForNobody()
        .forEach((receiver, waiting) ->
            log.warn(
                "{} deliveries wait for \"{}\", which is not in the settings", waiting, receiver));
  }

  /** Returns false if there is nothing to do, or the receiver is better left alone for now. */
  private boolean deliverNext(String receiver) {
    Optional<Due> next = outbox.lockNext(receiver);
    if (next.isEmpty()) {
      return false;
    }
    Due delivery = next.get();
    try (var _ = LogContext.of(delivery.partner(), delivery.controlReference())) {
      return deliver(delivery);
    }
  }

  private boolean deliver(Due delivery) {
    return switch (client.deliver(
        delivery.receiver(), delivery.documentType(), delivery.messageId(), delivery.payload())) {
      case ReceiverClient.Outcome.Delivered() -> {
        outbox.markDelivered(delivery);
        log.info("Delivered {} to {}", delivery.documentNumber(), delivery.receiver());
        yield true;
      }
      case ReceiverClient.Outcome.Refused(String error) -> {
        outbox.park(delivery, error);
        log.error(
            "{} refused {}, parked: {}", delivery.receiver(), delivery.documentNumber(), error);
        yield true;
      }
      case ReceiverClient.Outcome.Unavailable(String error) -> {
        Duration pause = pauseAfter(delivery.attempts());
        outbox.retryLater(delivery, error, pause);
        log.warn(
            "Could not deliver {} to {} (attempt {}), next try in {}: {}",
            delivery.documentNumber(),
            delivery.receiver(),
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
