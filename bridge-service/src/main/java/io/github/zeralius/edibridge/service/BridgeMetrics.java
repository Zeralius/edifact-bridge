package io.github.zeralius.edibridge.service;

import io.github.zeralius.edibridge.desadv.DespatchAdviceMapper;
import io.github.zeralius.edibridge.edifact.Interchange;
import io.github.zeralius.edibridge.edifact.Message;
import io.github.zeralius.edibridge.invoic.InvoiceMapper;
import io.github.zeralius.edibridge.service.Receivers.Receiver;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * What an operator has to know, for Prometheus.
 *
 * <ul>
 *   <li>{@code edibridge.interchanges}: how many came in, by partner, message type and outcome. A
 *       partner whose refusals go up has changed something.
 *   <li>{@code edibridge.deliveries.waiting.age}: how long the oldest document has been waiting, by
 *       receiver. Goes up while the receiver is down.
 *   <li>{@code edibridge.deliveries.parked}: documents a receiver refused. Each needs a person.
 *   <li>{@code edibridge.carrier.messages.waiting.age}: how long the oldest message has been
 *       waiting for its carrier to confirm it. If it is hours, a truck may not come.
 * </ul>
 *
 * <p>The last three are read from the database whenever they are asked for, so several instances of
 * the bridge all report the same number.
 */
@Component
class BridgeMetrics {

  enum Outcome {
    ACCEPTED,
    REFUSED,
    /** Accepted before; the partner got the same answer again. */
    REPEATED
  }

  /** Every new label value is a new time series, and the sender's id is whatever somebody sent. */
  static final int MAX_PARTNERS = 200;

  private static final Set<String> TYPES = Set.of(DespatchAdviceMapper.TYPE, InvoiceMapper.TYPE);

  private final MeterRegistry registry;
  private final JdbcClient jdbc;
  private final Set<String> partners = ConcurrentHashMap.newKeySet();

  BridgeMetrics(MeterRegistry registry, JdbcClient jdbc, Receivers receivers) {
    this.registry = registry;
    this.jdbc = jdbc;
    for (Receiver receiver : receivers.all()) {
      deliveries(
          "edibridge.deliveries.waiting.age",
          "seconds",
          "Age of the oldest document that waits for a receiver",
          "SELECT extract(epoch FROM now() - min(created_at)) FROM outbox_deliveries"
              + " WHERE status = 'PENDING' AND receiver = :receiver",
          receiver.name());
      deliveries(
          "edibridge.deliveries.parked",
          "documents",
          "Documents a receiver refused",
          "SELECT count(*) FROM outbox_deliveries WHERE status = 'PARKED' AND receiver = :receiver",
          receiver.name());
    }
    gauge(
        "edibridge.carrier.messages.waiting.age",
        "seconds",
        "Age of the oldest message that its carrier has not confirmed",
        "SELECT extract(epoch FROM now() - min(created_at)) FROM carrier_messages"
            + " WHERE confirmed_at IS NULL");
  }

  private void deliveries(
      String name, String unit, String description, String sql, String receiver) {
    Gauge.builder(
            name,
            () ->
                jdbc.sql("SELECT coalesce((" + sql + "), 0)")
                    .param("receiver", receiver)
                    .query(Double.class)
                    .single())
        .baseUnit(unit)
        .description(description)
        .tag("receiver", receiver)
        .register(registry);
  }

  /** Without a database a gauge has no value, and Micrometer logs why. */
  private void gauge(String name, String unit, String description, String sql) {
    Gauge.builder(
            name, () -> jdbc.sql("SELECT coalesce((" + sql + "), 0)").query(Double.class).single())
        .baseUnit(unit)
        .description(description)
        .register(registry);
  }

  /** Counts an interchange. A partner's tests don't count: they are allowed to go wrong. */
  void count(Interchange interchange, Outcome outcome) {
    if (!interchange.test()) {
      count(partner(interchange.sender().id()), type(interchange.messages()), outcome);
    }
  }

  /** Counts something that isn't an interchange at all. */
  void countUnreadable() {
    count("unknown", "unknown", Outcome.REFUSED);
  }

  private void count(String partner, String type, Outcome outcome) {
    Counter.builder("edibridge.interchanges")
        .description("Interchanges received from partners")
        .tag("partner", partner)
        .tag("type", type)
        .tag("outcome", outcome.name().toLowerCase(Locale.ROOT))
        .register(registry)
        .increment();
  }

  private String partner(String id) {
    if (partners.contains(id) || (partners.size() < MAX_PARTNERS && !id.isBlank())) {
      partners.add(id);
      return id;
    }
    return id.isBlank() ? "unknown" : "other";
  }

  private static String type(List<Message> messages) {
    List<String> types = messages.stream().map(Message::type).distinct().toList();
    if (types.size() > 1) {
      return "mixed";
    }
    return types.stream().findFirst().filter(TYPES::contains).orElse("other");
  }
}
