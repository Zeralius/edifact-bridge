package io.github.zeralius.edibridge.wms;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** The shipments in PostgreSQL, and what the bridge knows of them. */
@Component
class ShipmentStore {

  private final JdbcClient jdbc;
  private final JsonMapper json;

  ShipmentStore(JdbcClient jdbc, JsonMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  enum Status {
    /** The bridge doesn't know of it yet. */
    PENDING,
    /** The bridge has it; the carrier's message is written. */
    REPORTED,
    /** The bridge refused it. It has to be corrected and stored again. */
    REFUSED
  }

  enum Stored {
    /** New, or corrected after the bridge refused it: it will be reported. */
    ACCEPTED,
    /** Already known exactly like this. Nothing has changed. */
    KNOWN,
    /** The number is taken by another shipment. Nothing has changed. */
    CONFLICT
  }

  /** Stores a shipment. The insert also puts it in line for the bridge. */
  @Transactional
  public Stored store(ReadyShipment shipment) {
    String payload = json.writeValueAsString(shipment);
    int stored =
        jdbc.sql(
                """
                INSERT INTO shipments (number, payload) VALUES (:number, :payload)
                ON CONFLICT (number) DO UPDATE
                SET payload = excluded.payload, status = 'PENDING', attempts = 0,
                    next_attempt_at = now(), last_answer = NULL
                WHERE shipments.status = 'REFUSED'
                """)
            .param("number", shipment.number())
            .param("payload", payload)
            .update();
    if (stored == 1) {
      return Stored.ACCEPTED;
    }
    String known =
        jdbc.sql("SELECT payload FROM shipments WHERE number = :number")
            .param("number", shipment.number())
            .query(String.class)
            .single();
    return known.equals(payload) ? Stored.KNOWN : Stored.CONFLICT;
  }

  /** A shipment the bridge has to hear of now. */
  record Due(String number, String payload, int attempts) {}

  /** Locks the next shipment until the transaction ends. Skips what another instance works on. */
  @Transactional(propagation = Propagation.MANDATORY)
  public Optional<Due> lockNext() {
    return jdbc.sql(
            """
            SELECT number, payload, attempts FROM shipments
            WHERE status = 'PENDING' AND next_attempt_at <= now()
            ORDER BY next_attempt_at, number
            LIMIT 1
            FOR UPDATE SKIP LOCKED
            """)
        .query(Due.class)
        .optional();
  }

  /** The bridge has answered: it took the shipment, or it refused it. */
  void answered(Due shipment, Status status, String answer) {
    jdbc.sql(
            """
            UPDATE shipments
            SET status = :status, attempts = attempts + 1, last_answer = :answer
            WHERE number = :number
            """)
        .param("status", status.name())
        .param("answer", answer)
        .param("number", shipment.number())
        .update();
  }

  void retryLater(Due shipment, String error, Duration pause) {
    jdbc.sql(
            """
            UPDATE shipments
            SET attempts = attempts + 1, last_answer = :error,
                next_attempt_at = clock_timestamp() + make_interval(secs => :seconds)
            WHERE number = :number
            """)
        .param("error", error)
        .param("seconds", pause.toMillis() / 1000.0)
        .param("number", shipment.number())
        .update();
  }

  /**
   * How a shipment is doing, for the API.
   *
   * @param lastAnswer what the bridge said last, or why it could not be reached; null before the
   *     first attempt
   * @param nextAttemptAt null unless it is pending
   */
  record View(
      String number, Status status, int attempts, String lastAnswer, Instant nextAttemptAt) {}

  private static final String VIEW =
      """
      SELECT number, status, attempts, last_answer,
             CASE WHEN status = 'PENDING' THEN next_attempt_at END AS next_attempt_at
      FROM shipments
      """;

  /** The latest 100 shipments; plenty for a stub. */
  List<View> latest() {
    return jdbc.sql(VIEW + "ORDER BY created_at DESC LIMIT 100").query(ShipmentStore::view).list();
  }

  private static View view(ResultSet rs, int row) throws SQLException {
    OffsetDateTime next = rs.getObject("next_attempt_at", OffsetDateTime.class);
    return new View(
        rs.getString("number"),
        Status.valueOf(rs.getString("status")),
        rs.getInt("attempts"),
        rs.getString("last_answer"),
        next == null ? null : next.toInstant());
  }
}
