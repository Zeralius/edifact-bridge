package io.github.zeralius.edibridge.wms;

import java.math.BigDecimal;
import java.util.List;

/** An invoice the warehouse has, and the deliveries it is about. */
record ReceivedInvoice(
    String number,
    String supplierId,
    String invoiceDate,
    String dueDate,
    String currency,
    BigDecimal total,
    List<String> deliveryNumbers) {}
