package io.github.zeralius.edibridge.service;

import io.github.zeralius.edibridge.iftmin.Shipment;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** The messages to carriers in PostgreSQL. */
@Component
class CarrierMessageStore {

  private final JdbcClient jdbc;
  private final JsonMapper json;

  CarrierMessageStore(JdbcClient jdbc, JsonMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  /** A new control reference, e.g. {@code IFT0000001} (at most 14 characters). */
  String nextControlReference() {
    long number = jdbc.sql("SELECT nextval('iftmin_reference')").query(Long.class).single();
    return "IFT%07d".formatted(number);
  }

  /**
   * Stores a message.
   *
   * @return false if there is already one for this shipment number; nothing is stored then. If
   *     another request is just storing it, this waits for that one to finish.
   */
  boolean insert(CarrierMessage message) {
    return jdbc.sql(
                """
                INSERT INTO carrier_messages
                  (control_reference, shipment_number, shipment, carrier_gln, content, created_at)
                VALUES (:controlReference, :shipmentNumber, :shipment, :carrierGln, :content,
                   :createdAt)
                ON CONFLICT (shipment_number) DO NOTHING
                """)
            .param("controlReference", message.controlReference())
            .param("shipmentNumber", message.shipment().number())
            .param("shipment", json.writeValueAsString(message.shipment()))
            .param("carrierGln", message.shipment().carrier().gln())
            .param("content", message.content())
            .param("createdAt", message.createdAt().atOffset(ZoneOffset.UTC))
            .update()
        == 1;
  }

  Optional<CarrierMessage> findByShipment(String shipmentNumber) {
    return jdbc.sql("SELECT * FROM carrier_messages WHERE shipment_number = :number")
        .param("number", shipmentNumber)
        .query(this::read)
        .optional();
  }

  /** One carrier's message. Another carrier's is not found. */
  Optional<CarrierMessage> find(String carrierGln, String controlReference) {
    return jdbc.sql(
            """
            SELECT * FROM carrier_messages
            WHERE control_reference = :controlReference AND carrier_gln = :carrierGln
            """)
        .param("controlReference", controlReference)
        .param("carrierGln", carrierGln)
        .query(this::read)
        .optional();
  }

  /** A message that waits for its carrier, for the API. */
  record Waiting(String controlReference, String shipmentNumber, Instant createdAt) {}

  /** The oldest 100 messages this carrier has not confirmed. The next ones follow once it does. */
  List<Waiting> waitingFor(String carrierGln) {
    return jdbc.sql(
            """
            SELECT control_reference, shipment_number, created_at FROM carrier_messages
            WHERE carrier_gln = :carrierGln AND confirmed_at IS NULL
            ORDER BY created_at, control_reference
            LIMIT 100
            """)
        .param("carrierGln", carrierGln)
        .query((rs, row) ->
            new Waiting(
                rs.getString("control_reference"),
                rs.getString("shipment_number"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant()))
        .list();
  }

  /**
   * Notes that the carrier has the message. Doing it again changes nothing.
   *
   * @return false if this carrier has no such message
   */
  boolean confirm(String carrierGln, String controlReference) {
    return jdbc.sql(
                """
                UPDATE carrier_messages SET confirmed_at = coalesce(confirmed_at, now())
                WHERE control_reference = :controlReference AND carrier_gln = :carrierGln
                """)
            .param("controlReference", controlReference)
            .param("carrierGln", carrierGln)
            .update()
        == 1;
  }

  private CarrierMessage read(ResultSet rs, int row) throws SQLException {
    return new CarrierMessage(
        rs.getString("control_reference"),
        json.readValue(rs.getString("shipment"), Shipment.class),
        rs.getBytes("content"),
        rs.getObject("created_at", OffsetDateTime.class).toInstant());
  }
}
