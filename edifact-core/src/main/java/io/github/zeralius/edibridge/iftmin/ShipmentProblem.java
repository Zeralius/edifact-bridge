package io.github.zeralius.edibridge.iftmin;

/**
 * Something wrong with a shipment.
 *
 * @param code a stable, machine-readable code, e.g. {@code INVALID_SSCC}
 * @param detail what is wrong, in plain words
 * @param field where it is, e.g. {@code pallets[1].sscc}; empty if it is about the whole shipment
 */
public record ShipmentProblem(String code, String detail, String field) {}
