package io.github.zeralius.edibridge.wms;

import io.github.zeralius.edibridge.wms.InvoiceNotice.Invoice;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** The invoices in PostgreSQL. */
@Component
class InvoiceStore {

  private final JdbcClient jdbc;

  InvoiceStore(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Takes an invoice once, if the warehouse knows every delivery it is about. As in {@link
   * DeliveryStore#apply}, the message id is stored in the same transaction, so a refused message
   * doesn't count as processed and can be sent again.
   *
   * @return false if this message was already processed; nothing has changed then
   */
  @Transactional
  boolean apply(UUID messageId, InvoiceNotice notice) {
    int first =
        jdbc.sql("INSERT INTO processed_messages (message_id) VALUES (:id) ON CONFLICT DO NOTHING")
            .param("id", messageId)
            .update();
    if (first == 0) {
      return false;
    }
    String supplier = notice.supplierId();
    Invoice invoice = notice.invoice();
    List<String> deliveries = invoice.deliveryNumbers().stream().distinct().toList();
    List<String> known = known(supplier, deliveries);
    List<String> unknown =
        deliveries.stream().filter(delivery -> !known.contains(delivery)).toList();
    if (!unknown.isEmpty()) {
      throw refused(
          "Invoice %s from supplier %s is about deliveries that are not known or were cancelled: %s"
              .formatted(invoice.number(), supplier, String.join(", ", unknown)));
    }
    if (!insert(supplier, invoice)) {
      throw refused(
          "Invoice %s from supplier %s is already known".formatted(invoice.number(), supplier));
    }
    for (String delivery : deliveries) {
      jdbc.sql("INSERT INTO invoice_deliveries VALUES (?, ?, ?)")
          .params(supplier, invoice.number(), delivery)
          .update();
    }
    return true;
  }

  private List<String> known(String supplier, List<String> deliveries) {
    return jdbc.sql(
            """
            SELECT number FROM expected_deliveries
            WHERE supplier_id = :supplier AND number IN (:deliveries) AND status = 'EXPECTED'
            """)
        .param("supplier", supplier)
        .param("deliveries", deliveries)
        .query(String.class)
        .list();
  }

  private boolean insert(String supplier, Invoice invoice) {
    return jdbc.sql(
                """
                INSERT INTO invoices
                  (supplier_id, number, invoice_date, due_date, currency, total)
                VALUES (:supplier, :number, :invoiceDate, :dueDate, :currency, :total)
                ON CONFLICT DO NOTHING
                """)
            .param("supplier", supplier)
            .param("number", invoice.number())
            .param("invoiceDate", invoice.invoiceDate())
            .param("dueDate", invoice.dueDate())
            .param("currency", invoice.currency())
            .param("total", invoice.total())
            .update()
        == 1;
  }

  /** The latest 100 invoices; plenty for a stub. */
  List<ReceivedInvoice> latest() {
    return jdbc.sql(
            """
            SELECT i.*, ARRAY(
                SELECT d.delivery_number FROM invoice_deliveries d
                WHERE d.supplier_id = i.supplier_id AND d.invoice_number = i.number
                ORDER BY d.delivery_number) AS deliveries
            FROM invoices i
            ORDER BY i.received_at DESC
            LIMIT 100
            """)
        .query((rs, row) ->
            new ReceivedInvoice(
                rs.getString("number"),
                rs.getString("supplier_id"),
                rs.getString("invoice_date"),
                rs.getString("due_date"),
                rs.getString("currency"),
                rs.getBigDecimal("total"),
                List.of((String[]) rs.getArray("deliveries").getArray())))
        .list();
  }

  private static ConflictException refused(String detail) {
    return new ConflictException("Invoice refused", detail);
  }
}
