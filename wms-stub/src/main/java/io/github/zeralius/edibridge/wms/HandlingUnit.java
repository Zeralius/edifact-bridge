package io.github.zeralius.edibridge.wms;

import java.math.BigDecimal;
import java.util.List;

/**
 * What goods receipt sees after scanning a label: the delivery it belongs to and what should be on
 * the pallet, including what is packed in cartons on it.
 *
 * @param sharesLinesWith other labels the supplier announced together with this one ("these three
 *     pallets hold these lines"); the lines are then the contents of all of them. Usually empty.
 */
record HandlingUnit(
    String sscc,
    String packageType,
    String deliveryNumber,
    String supplierId,
    String supplierName,
    ExpectedDelivery.Status status,
    String estimatedDelivery,
    List<Line> lines,
    List<String> sharesLinesWith) {

  record Line(
      int lineNumber,
      String gtin,
      String description,
      BigDecimal quantity,
      String unit,
      String batchNumber,
      String bestBefore,
      String orderNumber) {}
}
