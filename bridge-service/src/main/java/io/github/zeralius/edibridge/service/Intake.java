package io.github.zeralius.edibridge.service;

import io.github.zeralius.edibridge.InboundConverter;
import io.github.zeralius.edibridge.InboundConverter.Conversion;
import io.github.zeralius.edibridge.contrl.ContrlWriter;
import io.github.zeralius.edibridge.desadv.DespatchAdvice;
import io.github.zeralius.edibridge.edifact.Interchange;
import io.github.zeralius.edibridge.edifact.Problem;
import io.github.zeralius.edibridge.invoic.Invoice;
import io.github.zeralius.edibridge.service.BridgeMetrics.Outcome;
import io.github.zeralius.edibridge.service.StoredInterchange.Status;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Takes interchanges in: checks each one, recognises resends, and stores it with its CONTRL answer
 * and the deliveries to the warehouse, all in one transaction. Once a partner has the answer
 * "accepted", the delivery can't get lost any more.
 *
 * <p>An interchange is identified by its sender and control reference:
 *
 * <ul>
 *   <li>The same content again is a resend. It gets the same answer and is not delivered again.
 *   <li>Other content under a reference that was already accepted is refused. Treating it as a
 *       resend would silently drop a delivery.
 *   <li>A refused interchange doesn't use up its reference: the partner fixes it and sends it
 *       again.
 * </ul>
 *
 * <p>A test interchange (UNB 0035) is checked and answered like any other, but not delivered.
 */
@Component
class Intake {

  private final InboundConverter converter;
  private final ContrlWriter contrlWriter;
  private final InterchangeStore store;
  private final Outbox outbox;
  private final TransactionTemplate transaction;
  private final BridgeMetrics metrics;

  Intake(
      InboundConverter converter,
      ContrlWriter contrlWriter,
      InterchangeStore store,
      Outbox outbox,
      TransactionTemplate transaction,
      BridgeMetrics metrics) {
    this.converter = converter;
    this.contrlWriter = contrlWriter;
    this.store = store;
    this.outbox = outbox;
    this.transaction = transaction;
    this.metrics = metrics;
  }

  /**
   * The answer to an interchange.
   *
   * @param interchange what was stored, or empty if the input isn't an interchange at all: then
   *     there is nobody to acknowledge it to
   * @param problems why it was refused; empty if it was accepted
   * @param resend true if it was accepted before, and this is the answer from then
   */
  record Receipt(Optional<StoredInterchange> interchange, List<Problem> problems, boolean resend) {

    private static Receipt of(StoredInterchange interchange, boolean resend) {
      return new Receipt(Optional.of(interchange), interchange.problems(), resend);
    }

    private Outcome outcome() {
      if (resend) {
        return Outcome.REPEATED;
      }
      return problems.isEmpty() ? Outcome.ACCEPTED : Outcome.REFUSED;
    }
  }

  Receipt receive(String edifact) {
    Conversion conversion = converter.convert(edifact);
    if (conversion.interchange().isEmpty()) {
      metrics.countUnreadable();
      return new Receipt(Optional.empty(), conversion.problems(), false);
    }
    Interchange interchange = conversion.interchange().get();
    Receipt receipt = transaction.execute(status -> receive(edifact, interchange, conversion));
    metrics.count(interchange, receipt.outcome());
    return receipt;
  }

  private Receipt receive(String edifact, Interchange interchange, Conversion conversion) {
    String hash = contentHash(edifact);
    Optional<StoredInterchange> earlier = store.findAccepted(interchange);
    if (earlier.isEmpty() && conversion.valid()) {
      var accepted = answer(interchange, hash, List.of());
      if (store.insert(accepted, edifact)) {
        if (!interchange.test()) {
          deliver(accepted, interchange, conversion);
        }
        return Receipt.of(accepted, false);
      }
      earlier = store.findAccepted(interchange); // another request with this reference was faster
    }
    if (earlier.isPresent() && earlier.get().contentHash().equals(hash)) {
      return Receipt.of(earlier.get(), true);
    }
    List<Problem> problems = new ArrayList<>(conversion.problems());
    earlier.ifPresent(other -> problems.add(reused(other)));
    var refused = answer(interchange, hash, problems);
    store.insert(refused, edifact);
    return Receipt.of(refused, false);
  }

  private StoredInterchange answer(Interchange interchange, String hash, List<Problem> problems) {
    String contrl =
        contrlWriter
            .write(interchange, problems, store.nextContrlReference(), LocalDateTime.now())
            .orElse(null);
    return new StoredInterchange(
        UUID.randomUUID(),
        problems.isEmpty() ? Status.ACCEPTED : Status.REFUSED,
        interchange.sender(),
        interchange.recipient(),
        interchange.controlReference(),
        interchange.test(),
        hash,
        List.copyOf(problems),
        contrl,
        Instant.now().truncatedTo(ChronoUnit.MICROS)); // as precise as PostgreSQL stores it
  }

  private void deliver(StoredInterchange stored, Interchange interchange, Conversion conversion) {
    var envelope = ConversionResponse.Envelope.of(interchange);
    // A replacement or cancellation must not overtake the advice it is about
    for (DespatchAdvice advice : conversion.despatchAdvices()) {
      outbox.add(
          stored.id(),
          DocumentType.DESPATCH_ADVICE,
          advice.number(),
          List.of(orderingKey(interchange, advice.number())),
          new DeliveryNotice(envelope, advice));
    }
    // Nor must an invoice: the warehouse refuses one for a delivery it doesn't know (yet)
    for (Invoice invoice : conversion.invoices()) {
      outbox.add(
          stored.id(),
          DocumentType.INVOICE,
          invoice.number(),
          invoice.deliveryNumbers().stream()
              .map(delivery -> orderingKey(interchange, delivery))
              .toList(),
          new InvoiceNotice(envelope, invoice));
    }
  }

  private static String orderingKey(Interchange interchange, String deliveryNumber) {
    return interchange.sender().id() + "/" + deliveryNumber;
  }

  private static Problem reused(StoredInterchange other) {
    return Problem.general(
        Problem.CONTROL_REFERENCE_REUSED,
        "Control reference %s was already used for a different interchange, accepted on %s"
            .formatted(
                other.controlReference(), other.receivedAt().truncatedTo(ChronoUnit.SECONDS)));
  }

  /** Line breaks don't count: they mean nothing in EDIFACT, and gateways add and remove them. */
  private static String contentHash(String edifact) {
    String content = edifact.replace("\r", "").replace("\n", "");
    try {
      byte[] hash =
          MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(hash);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e); // every Java has SHA-256
    }
  }
}
