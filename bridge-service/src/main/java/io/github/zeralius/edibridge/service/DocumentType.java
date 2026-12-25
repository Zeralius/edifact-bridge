package io.github.zeralius.edibridge.service;

/** What the bridge delivers, and where it goes at a receiver. */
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
