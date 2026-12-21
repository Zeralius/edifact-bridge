package io.github.zeralius.edibridge.service;

import io.github.zeralius.edibridge.iftmin.Shipment;
import io.github.zeralius.edibridge.iftmin.ShipmentCheck;
import io.github.zeralius.edibridge.iftmin.ShipmentProblem;
import io.github.zeralius.edibridge.iftmin.TransportInstructionWriter;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Takes shipments that are ready and turns each one into a message for its carrier. The warehouse
 * hears "accepted" once the message is written, has passed its own check, and is stored.
 *
 * <p>A shipment is identified by its number, and gets one message:
 *
 * <ul>
 *   <li>The same shipment again gets the same answer. The message, with its control reference, is
 *       the one from the first time.
 *   <li>Another shipment under a used number is refused. The carrier may already have the message.
 *   <li>A refused shipment doesn't use up its number.
 * </ul>
 */
@Component
class ShipmentIntake {

  private final TransportInstructionWriter writer;
  private final CarrierMessageStore store;
  private final TransactionTemplate transaction;

  ShipmentIntake(
      TransportInstructionWriter writer,
      CarrierMessageStore store,
      TransactionTemplate transaction) {
    this.writer = writer;
    this.store = store;
    this.transaction = transaction;
  }

  /** The answer to a shipment. */
  sealed interface Receipt {

    /**
     * @param repeated true if the shipment was accepted before, and this is the message from then
     */
    record Accepted(CarrierMessage message, boolean repeated) implements Receipt {}

    record Refused(List<ShipmentProblem> problems) implements Receipt {}
  }

  Receipt receive(Shipment shipment) {
    List<ShipmentProblem> problems = ShipmentCheck.check(shipment);
    if (problems.stream().anyMatch(problem -> problem.field().equals("number"))) {
      return new Receipt.Refused(problems); // no message can exist under a number like this
    }
    return transaction.execute(status -> receive(shipment, problems));
  }

  private Receipt receive(Shipment shipment, List<ShipmentProblem> problems) {
    Optional<CarrierMessage> earlier = store.findByShipment(shipment.number());
    if (earlier.isEmpty() && problems.isEmpty()) {
      CarrierMessage message = write(shipment);
      if (store.insert(message)) {
        return new Receipt.Accepted(message, false);
      }
      earlier = store.findByShipment(shipment.number()); // another request was faster
    }
    if (earlier.isPresent() && earlier.get().shipment().equals(shipment)) {
      return new Receipt.Accepted(earlier.get(), true);
    }
    List<ShipmentProblem> all = new ArrayList<>(problems);
    earlier.ifPresent(other -> all.add(reused(other)));
    return new Receipt.Refused(all);
  }

  private CarrierMessage write(Shipment shipment) {
    String controlReference = store.nextControlReference();
    return new CarrierMessage(
        controlReference,
        shipment,
        writer.write(shipment, controlReference, LocalDateTime.now()),
        Instant.now().truncatedTo(ChronoUnit.MICROS)); // as precise as PostgreSQL stores it
  }

  private static ShipmentProblem reused(CarrierMessage other) {
    return new ShipmentProblem(
        "SHIPMENT_NUMBER_REUSED",
        "Shipment %s was already written for carrier %s with other content, in interchange %s"
            .formatted(
                other.shipment().number(),
                other.shipment().carrier().gln(),
                other.controlReference()),
        "number");
  }
}
