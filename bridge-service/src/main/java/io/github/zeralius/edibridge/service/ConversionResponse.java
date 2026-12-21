package io.github.zeralius.edibridge.service;

import io.github.zeralius.edibridge.InboundConverter.Conversion;
import io.github.zeralius.edibridge.desadv.DespatchAdvice;
import io.github.zeralius.edibridge.edifact.Interchange;
import io.github.zeralius.edibridge.invoic.Invoice;
import java.time.LocalDateTime;
import java.util.List;

/**
 * The API's answer to a valid interchange: its envelope, and its messages as the warehouse's
 * documents. The raw EDIFACT segments are not part of the answer; the point of the bridge is that
 * the warehouse never has to read them.
 */
record ConversionResponse(
    Envelope interchange, List<DespatchAdvice> despatchAdvices, List<Invoice> invoices) {

  static ConversionResponse of(Interchange interchange, Conversion conversion) {
    return new ConversionResponse(
        Envelope.of(interchange), conversion.despatchAdvices(), conversion.invoices());
  }

  /** The UNB/UNZ envelope: who sent what to whom, and when. */
  record Envelope(
      String controlReference,
      String syntax,
      Interchange.Party sender,
      Interchange.Party recipient,
      LocalDateTime preparedAt,
      boolean test,
      int messageCount) {

    static Envelope of(Interchange interchange) {
      return new Envelope(
          interchange.controlReference(),
          interchange.syntax(),
          interchange.sender(),
          interchange.recipient(),
          interchange.preparedAt(),
          interchange.test(),
          interchange.messages().size());
    }
  }
}
