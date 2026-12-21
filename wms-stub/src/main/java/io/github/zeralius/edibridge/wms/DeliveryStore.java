package io.github.zeralius.edibridge.wms;

import io.github.zeralius.edibridge.wms.DeliveryNotice.Advice;
import io.github.zeralius.edibridge.wms.DeliveryNotice.Line;
import io.github.zeralius.edibridge.wms.DeliveryNotice.Packaging;
import io.github.zeralius.edibridge.wms.DeliveryNotice.PackingLevel;
import io.github.zeralius.edibridge.wms.DeliveryNotice.Party;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** The expected deliveries in PostgreSQL. */
@Component
class DeliveryStore {

  private final JdbcClient jdbc;

  DeliveryStore(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Applies a notice once. The sender may deliver the same message again (it can't know whether a
   * lost answer meant "done"), so the message id is stored in the same transaction as the change.
   *
   * @return false if this message was already processed; nothing has changed then
   */
  @Transactional
  boolean apply(UUID messageId, DeliveryNotice notice) {
    int first =
        jdbc.sql("INSERT INTO processed_messages (message_id) VALUES (:id) ON CONFLICT DO NOTHING")
            .param("id", messageId)
            .update();
    if (first == 0) {
      return false;
    }
    Advice advice = notice.despatchAdvice();
    Party supplier = notice.supplier();
    switch (advice.function()) {
      case ORIGINAL -> {
        if (!insert(supplier, advice)) {
          throw new ConflictException(
              "Delivery notice refused",
              "Delivery %s from supplier %s is already known; a change must be sent as a replacement"
                  .formatted(advice.number(), supplier.id()));
        }
      }
      case REPLACE -> {
        jdbc.sql(
                "DELETE FROM expected_deliveries WHERE supplier_id = :supplier AND number = :number")
            .param("supplier", supplier.id())
            .param("number", advice.number())
            .update();
        insert(supplier, advice);
      }
      case CANCEL -> {
        if (!cancel(supplier, advice)) {
          throw new ConflictException(
              "Delivery notice refused",
              "Delivery %s from supplier %s can't be cancelled: it is not known"
                  .formatted(advice.number(), supplier.id()));
        }
      }
    }
    return true;
  }

  private boolean insert(Party supplier, Advice advice) {
    UUID id = UUID.randomUUID();
    int inserted =
        jdbc.sql(
                """
                INSERT INTO expected_deliveries
                  (id, supplier_id, supplier_name, number, status, despatch_date,
                   estimated_delivery)
                VALUES (:id, :supplierId, :supplierName, :number, 'EXPECTED', :despatchDate,
                   :estimatedDelivery)
                ON CONFLICT (supplier_id, number) DO NOTHING
                """)
            .param("id", id)
            .param("supplierId", supplier.id())
            .param("supplierName", supplier.name())
            .param("number", advice.number())
            .param("despatchDate", advice.despatchDate())
            .param("estimatedDelivery", advice.estimatedDelivery())
            .update();
    if (inserted == 0) {
      return false;
    }
    advice.packingLevels().forEach(level -> insertLevel(id, level));
    return true;
  }

  private void insertLevel(UUID delivery, PackingLevel level) {
    jdbc.sql("INSERT INTO packing_levels (delivery_id, level_id, parent_id) VALUES (?, ?, ?)")
        .params(delivery, level.id(), level.parentId())
        .update();
    for (Packaging packaging : level.packages()) {
      for (String sscc : packaging.ssccs()) {
        jdbc.sql(
                "INSERT INTO handling_units (delivery_id, level_id, sscc, package_type)"
                    + " VALUES (?, ?, ?, ?)")
            .params(delivery, level.id(), sscc, packaging.typeCode())
            .update();
      }
    }
    for (Line line : level.lines()) {
      jdbc.sql(
              """
              INSERT INTO delivery_lines
                (delivery_id, level_id, line_number, gtin, description, quantity, unit,
                 batch_number, best_before, order_number)
              VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
              """)
          .params(
              delivery,
              level.id(),
              line.lineNumber(),
              line.gtin(),
              line.description(),
              line.quantity(),
              line.unit(),
              line.batchNumber(),
              line.bestBefore(),
              line.orderNumber())
          .update();
    }
  }

  private boolean cancel(Party supplier, Advice advice) {
    return jdbc.sql(
                """
                UPDATE expected_deliveries SET status = 'CANCELLED', updated_at = now()
                WHERE supplier_id = :supplier AND number = :number
                """)
            .param("supplier", supplier.id())
            .param("number", advice.number())
            .update()
        == 1;
  }

  /** The latest 100 deliveries; plenty for a stub. */
  List<ExpectedDelivery> latest() {
    return jdbc.sql(
            """
            SELECT d.number, d.supplier_id, d.supplier_name, d.status, d.despatch_date,
                   d.estimated_delivery,
                   (SELECT count(*) FROM handling_units h WHERE h.delivery_id = d.id) AS ssccs,
                   (SELECT count(*) FROM delivery_lines l WHERE l.delivery_id = d.id) AS lines
            FROM expected_deliveries d
            ORDER BY d.updated_at DESC
            LIMIT 100
            """)
        .query(ExpectedDelivery.class)
        .list();
  }

  /**
   * What belongs to a scanned label. Suppliers may reuse an SSCC after a year, so if several
   * deliveries announced it, the latest that isn't cancelled counts.
   */
  Optional<HandlingUnit> findBySscc(String sscc) {
    return jdbc.sql(
            """
            SELECT h.delivery_id, h.level_id, h.package_type, d.number, d.supplier_id,
                   d.supplier_name, d.status, d.estimated_delivery
            FROM handling_units h JOIN expected_deliveries d ON d.id = h.delivery_id
            WHERE h.sscc = :sscc
            ORDER BY (d.status = 'EXPECTED') DESC, d.updated_at DESC
            LIMIT 1
            """)
        .param("sscc", sscc)
        .query((rs, n) -> {
          UUID delivery = rs.getObject("delivery_id", UUID.class);
          String level = rs.getString("level_id");
          return new HandlingUnit(
              sscc,
              rs.getString("package_type"),
              rs.getString("number"),
              rs.getString("supplier_id"),
              rs.getString("supplier_name"),
              ExpectedDelivery.Status.valueOf(rs.getString("status")),
              rs.getString("estimated_delivery"),
              linesOn(delivery, level),
              othersOn(delivery, level, sscc));
        })
        .optional();
  }

  /** The lines at this packing level and everything packed below it. */
  private List<HandlingUnit.Line> linesOn(UUID delivery, String level) {
    return jdbc.sql(
            """
            WITH RECURSIVE contents (level_id) AS (
              SELECT :level
              UNION -- not UNION ALL: levels that name each other as parents must not loop
              SELECT p.level_id
              FROM packing_levels p JOIN contents c ON p.parent_id = c.level_id
              WHERE p.delivery_id = :delivery
            )
            SELECT line_number, gtin, description, quantity, unit, batch_number, best_before,
                   order_number
            FROM delivery_lines
            WHERE delivery_id = :delivery AND level_id IN (SELECT level_id FROM contents)
            ORDER BY line_number
            """)
        .param("delivery", delivery)
        .param("level", level)
        .query(HandlingUnit.Line.class)
        .list();
  }

  private List<String> othersOn(UUID delivery, String level, String sscc) {
    return jdbc.sql(
            """
            SELECT sscc FROM handling_units
            WHERE delivery_id = :delivery AND level_id = :level AND sscc <> :sscc
            ORDER BY sscc
            """)
        .param("delivery", delivery)
        .param("level", level)
        .param("sscc", sscc)
        .query(String.class)
        .list();
  }
}
