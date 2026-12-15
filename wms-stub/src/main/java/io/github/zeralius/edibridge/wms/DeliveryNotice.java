package io.github.zeralius.edibridge.wms;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.util.List;

/**
 * What the bridge sends: a despatch advice and the interchange it came in. These records name only
 * what this warehouse uses; other fields in the JSON are ignored, so the bridge can add some
 * without breaking the warehouse.
 */
record DeliveryNotice(@NotNull @Valid Source interchange, @NotNull @Valid Advice despatchAdvice) {

  record Source(@NotNull @Valid Sender sender) {}

  record Sender(@NotBlank String id) {}

  record Advice(
      @NotBlank String number,
      @NotNull Function function,
      @NotNull String despatchDate,
      @NotNull String estimatedDelivery,
      @NotNull List<@Valid Party> parties,
      @NotNull List<@Valid PackingLevel> packingLevels) {}

  /** What to do with the delivery: add it, replace an earlier one, or cancel it. */
  enum Function {
    ORIGINAL,
    REPLACE,
    CANCEL
  }

  record Party(@NotBlank String role, @NotNull String id, @NotNull String name) {}

  record PackingLevel(
      @NotNull String id,
      @NotNull String parentId,
      @NotNull List<@Valid Packaging> packages,
      @NotNull List<@Valid Line> lines) {}

  record Packaging(@NotNull String typeCode, @NotNull List<@NotBlank String> ssccs) {}

  record Line(
      int lineNumber,
      @NotNull String gtin,
      @NotNull String description,
      @NotNull BigDecimal quantity,
      @NotNull String unit,
      @NotNull String batchNumber,
      @NotNull String bestBefore,
      @NotNull String orderNumber) {}

  /** The supplier named in the advice; if there is none, whoever sent the interchange. */
  Party supplier() {
    return despatchAdvice.parties().stream()
        .filter(party -> party.role().equals("SUPPLIER") && !party.id().isBlank())
        .findFirst()
        .orElseGet(() -> new Party("SUPPLIER", interchange.sender().id(), ""));
  }
}
