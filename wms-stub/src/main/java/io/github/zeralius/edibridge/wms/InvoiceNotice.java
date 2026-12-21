package io.github.zeralius.edibridge.wms;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.util.List;

/**
 * What the bridge sends: an invoice and the interchange it came in. As in {@link DeliveryNotice},
 * only what this warehouse uses. The bridge has checked the amounts, so the lines aren't needed
 * here.
 */
record InvoiceNotice(@NotNull @Valid Source interchange, @NotNull @Valid Invoice invoice) {

  record Source(@NotNull @Valid Sender sender) {}

  record Sender(@NotBlank String id) {}

  record Invoice(
      @NotBlank String number,
      @NotBlank String invoiceDate,
      @NotNull String dueDate,
      @NotBlank String currency,
      @NotNull BigDecimal total,
      @NotEmpty List<@NotBlank String> deliveryNumbers,
      @NotNull List<@Valid Party> parties) {}

  record Party(@NotBlank String role, @NotNull String id) {}

  /** The supplier named in the invoice; if there is none, whoever sent the interchange. */
  String supplierId() {
    return invoice.parties().stream()
        .filter(party -> party.role().equals("SUPPLIER") && !party.id().isBlank())
        .map(Party::id)
        .findFirst()
        .orElseGet(() -> interchange.sender().id());
  }
}
