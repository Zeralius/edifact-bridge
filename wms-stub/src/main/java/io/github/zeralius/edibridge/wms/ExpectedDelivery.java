package io.github.zeralius.edibridge.wms;

/**
 * A delivery the warehouse is waiting for.
 *
 * @param ssccs how many labelled pallets or parcels were announced
 * @param lines how many article lines
 */
record ExpectedDelivery(
    String number,
    String supplierId,
    String supplierName,
    Status status,
    String despatchDate,
    String estimatedDelivery,
    int ssccs,
    int lines) {

  enum Status {
    EXPECTED,
    CANCELLED
  }
}
