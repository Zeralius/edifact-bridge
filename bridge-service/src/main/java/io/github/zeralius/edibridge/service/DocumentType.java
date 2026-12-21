package io.github.zeralius.edibridge.service;

/** What the bridge delivers to the warehouse, and where it goes there. */
enum DocumentType {
  DESPATCH_ADVICE("/api/v1/expected-deliveries"),
  INVOICE("/api/v1/invoices");

  private final String path;

  DocumentType(String path) {
    this.path = path;
  }

  String path() {
    return path;
  }
}
