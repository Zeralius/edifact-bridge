package io.github.zeralius.edibridge.service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Transactional outbox: documents for the receivers wait here, written in the same transaction as
 * the interchange they came in. {@link DeliveryRelay} delivers them.
 */
@Component
class Outbox {

  private final JdbcClient jdbc;
  private final JsonMapper json;
  private final Receivers receivers;

  Outbox(JdbcClient jdbc, JsonMapper json, Receivers receivers) {
    this.jdbc = jdbc;
    this.json = json;
    this.receivers = receivers;
  }

  /** A delivery that is due, and the interchange it came in (its sender and reference). */
  record Due(
      long id,
      String receiver,
      String partner,
      String controlReference,
      UUID messageId,
      DocumentType documentType,
      String documentNumber,
      String payload,
      int attempts) {}

  enum Status {
    /** Waiting for its first or next attempt. */
    PENDING,
    DELIVERED,
    /** The receiver refused the document; a person has to look at it. */
    PARKED
  }

  /**
   * How a delivery is doing, for the API.
   *
   * @param lastError what went wrong at the last attempt; null if nothing did
   * @param nextAttemptAt null unless it is pending
   * @param deliveredAt null unless it is delivered
   */
  record Delivery(
      UUID messageId,
      String receiver,
      DocumentType documentType,
      String documentNumber,
      Status status,
      int attempts,
      String lastError,
      Instant nextAttemptAt,
      Instant deliveredAt) {}

  /**
   * Queues a document once for each receiver that takes this kind. Must be called inside a
   * transaction: without one, it could not be tied to the interchange.
   *
   * @param orderingKeys documents that share a key reach a receiver in the order they were added
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void add(
      UUID interchange,
      DocumentType type,
      String documentNumber,
      List<String> orderingKeys,
      Object document) {
    String payload = json.writeValueAsString(document);
    for (String receiver : receivers.of(type)) {
      jdbc.sql(
              """
              INSERT INTO outbox_deliveries
                (message_id, interchange_id, receiver, document_type, document_number,
                 ordering_keys, payload)
              VALUES (:messageId, :interchange, :receiver, :type, :documentNumber,
                 :orderingKeys, :payload)
              """)
          .param("messageId", UUID.randomUUID())
          .param("interchange", interchange)
          .param("receiver", receiver)
          .param("type", type.name())
          .param("documentNumber", documentNumber)
          .param("orderingKeys", orderingKeys.toArray(String[]::new))
          .param("payload", payload)
          .update();
    }
  }

  /**
   * Locks the next delivery to this receiver that is due until the transaction ends. Skips those
   * another instance is working on, and those that have to wait for an earlier one to the same
   * receiver that shares an ordering key.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public Optional<Due> lockNext(String receiver) {
    return jdbc.sql(
            """
            SELECT o.id, o.receiver, i.sender_id AS partner, i.control_reference, o.message_id,
                   o.document_type, o.document_number, o.payload, o.attempts
            FROM outbox_deliveries o JOIN interchanges i ON i.id = o.interchange_id
            WHERE o.receiver = :receiver AND o.status = 'PENDING' AND o.next_attempt_at <= now()
              AND NOT EXISTS (
                SELECT 1 FROM outbox_deliveries earlier
                WHERE earlier.receiver = o.receiver AND earlier.status = 'PENDING'
                  AND earlier.ordering_keys && o.ordering_keys AND earlier.id < o.id)
            ORDER BY o.id
            LIMIT 1
            FOR UPDATE OF o SKIP LOCKED
            """)
        .param("receiver", receiver)
        .query(Due.class)
        .optional();
  }

  void markDelivered(Due delivery) {
    jdbc.sql(
            """
            UPDATE outbox_deliveries
            SET status = 'DELIVERED', attempts = attempts + 1, last_error = NULL,
                delivered_at = clock_timestamp()
            WHERE id = :id
            """)
        .param("id", delivery.id())
        .update();
  }

  void retryLater(Due delivery, String error, Duration pause) {
    jdbc.sql(
            """
            UPDATE outbox_deliveries
            SET attempts = attempts + 1, last_error = :error,
                next_attempt_at = clock_timestamp() + make_interval(secs => :seconds)
            WHERE id = :id
            """)
        .param("error", error)
        .param("seconds", pause.toMillis() / 1000.0)
        .param("id", delivery.id())
        .update();
  }

  void park(Due delivery, String error) {
    jdbc.sql(
            """
            UPDATE outbox_deliveries
            SET status = 'PARKED', attempts = attempts + 1, last_error = :error
            WHERE id = :id
            """)
        .param("error", error)
        .param("id", delivery.id())
        .update();
  }

  /**
   * Gives an interchange's parked deliveries another try, unless their receiver is no longer in the
   * settings. Returns how many there were.
   */
  int retryParked(UUID interchange) {
    return jdbc.sql(
            """
            UPDATE outbox_deliveries SET status = 'PENDING', next_attempt_at = now()
            WHERE interchange_id = :interchange AND status = 'PARKED' AND receiver IN (:known)
            """)
        .param("known", receivers.all().stream().map(Receivers.Receiver::name).toList())
        .param("interchange", interchange)
        .update();
  }

  /** Waiting deliveries for receivers that are no longer in the settings, by name. */
  Map<String, Integer> waitingForNobody() {
    return jdbc
        .sql(
            """
            SELECT receiver, count(*) AS waiting FROM outbox_deliveries
            WHERE status = 'PENDING' GROUP BY receiver ORDER BY receiver
            """)
        .query((rs, row) -> Map.entry(rs.getString("receiver"), rs.getInt("waiting")))
        .list()
        .stream()
        .filter(entry ->
            receivers.all().stream().noneMatch(known -> known.name().equals(entry.getKey())))
        .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
  }

  List<Delivery> deliveriesOf(UUID interchange) {
    return jdbc.sql(
            """
            SELECT message_id, receiver, document_type, document_number, status, attempts, last_error,
                   delivered_at,
                   CASE WHEN status = 'PENDING' THEN next_attempt_at END AS next_attempt_at
            FROM outbox_deliveries
            WHERE interchange_id = :interchange
            ORDER BY id
            """)
        .param("interchange", interchange)
        .query((rs, row) ->
            new Delivery(
                rs.getObject("message_id", UUID.class),
                rs.getString("receiver"),
                DocumentType.valueOf(rs.getString("document_type")),
                rs.getString("document_number"),
                Status.valueOf(rs.getString("status")),
                rs.getInt("attempts"),
                rs.getString("last_error"),
                instant(rs, "next_attempt_at"),
                instant(rs, "delivered_at")))
        .list();
  }

  private static Instant instant(ResultSet rs, String column) throws SQLException {
    OffsetDateTime time = rs.getObject(column, OffsetDateTime.class);
    return time == null ? null : time.toInstant();
  }
}
