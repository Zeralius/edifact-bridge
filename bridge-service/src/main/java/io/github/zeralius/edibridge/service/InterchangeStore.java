package io.github.zeralius.edibridge.service;

import io.github.zeralius.edibridge.edifact.Interchange;
import io.github.zeralius.edibridge.edifact.Problem;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** The interchanges in PostgreSQL. */
@Component
class InterchangeStore {

  private final JdbcClient jdbc;
  private final JsonMapper json;

  InterchangeStore(JdbcClient jdbc, JsonMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  /** The bridge's next own control reference, e.g. {@code CTL0000001} (at most 14 characters). */
  String nextContrlReference() {
    long number = jdbc.sql("SELECT nextval('contrl_reference')").query(Long.class).single();
    return "CTL%07d".formatted(number);
  }

  /**
   * Stores an interchange with its answer.
   *
   * @return false if the same sender's control reference was accepted before; nothing is stored
   *     then. If another request is just storing it, this waits for that one to finish.
   */
  boolean insert(StoredInterchange interchange, String edifact) {
    return jdbc.sql(
                """
                INSERT INTO interchanges
                  (id, status, sender_id, sender_qualifier, recipient_id, recipient_qualifier,
                   control_reference, test, content, content_hash, problems, contrl, received_at)
                VALUES (:id, :status, :senderId, :senderQualifier, :recipientId,
                   :recipientQualifier, :controlReference, :test, :content, :contentHash,
                   :problems, :contrl, :receivedAt)
                ON CONFLICT (sender_id, sender_qualifier, control_reference, test)
                  WHERE status = 'ACCEPTED' DO NOTHING
                """)
            .param("id", interchange.id())
            .param("status", interchange.status().name())
            .param("senderId", interchange.sender().id())
            .param("senderQualifier", interchange.sender().qualifier())
            .param("recipientId", interchange.recipient().id())
            .param("recipientQualifier", interchange.recipient().qualifier())
            .param("controlReference", interchange.controlReference())
            .param("test", interchange.test())
            .param("content", edifact.getBytes(StandardCharsets.UTF_8))
            .param("contentHash", interchange.contentHash())
            .param("problems", json.writeValueAsString(interchange.problems()))
            .param("contrl", interchange.contrl())
            .param("receivedAt", interchange.receivedAt().atOffset(ZoneOffset.UTC))
            .update()
        == 1;
  }

  /** The accepted interchange with this one's sender and control reference, if there is one. */
  Optional<StoredInterchange> findAccepted(Interchange interchange) {
    return jdbc.sql(
            """
            SELECT * FROM interchanges
            WHERE status = 'ACCEPTED' AND sender_id = :senderId
              AND sender_qualifier = :senderQualifier
              AND control_reference = :controlReference AND test = :test
            """)
        .param("senderId", interchange.sender().id())
        .param("senderQualifier", interchange.sender().qualifier())
        .param("controlReference", interchange.controlReference())
        .param("test", interchange.test())
        .query(this::read)
        .optional();
  }

  Optional<StoredInterchange> find(UUID id) {
    return jdbc.sql("SELECT * FROM interchanges WHERE id = :id")
        .param("id", id)
        .query(this::read)
        .optional();
  }

  private StoredInterchange read(ResultSet rs, int row) throws SQLException {
    return new StoredInterchange(
        rs.getObject("id", UUID.class),
        StoredInterchange.Status.valueOf(rs.getString("status")),
        new Interchange.Party(rs.getString("sender_id"), rs.getString("sender_qualifier")),
        new Interchange.Party(rs.getString("recipient_id"), rs.getString("recipient_qualifier")),
        rs.getString("control_reference"),
        rs.getBoolean("test"),
        rs.getString("content_hash"),
        List.of(json.readValue(rs.getString("problems"), Problem[].class)),
        rs.getString("contrl"),
        rs.getObject("received_at", OffsetDateTime.class).toInstant());
  }
}
