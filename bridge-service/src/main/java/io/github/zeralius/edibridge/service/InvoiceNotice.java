package io.github.zeralius.edibridge.service;

import io.github.zeralius.edibridge.invoic.Invoice;

/**
 * What the warehouse gets for an invoice, and the interchange it came in. {@code
 * samples/wms/invoice-notice.json} shows it.
 */
record InvoiceNotice(ConversionResponse.Envelope interchange, Invoice invoice) {}
