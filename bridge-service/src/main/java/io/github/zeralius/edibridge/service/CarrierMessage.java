package io.github.zeralius.edibridge.service;

import io.github.zeralius.edibridge.iftmin.Shipment;
import java.time.Instant;

/**
 * An instruction for transport that the bridge has written for a carrier.
 *
 * @param controlReference the reference of the interchange (UNB 0020), used only once
 * @param shipment what it was made from
 * @param content the interchange, as the carrier gets it
 */
record CarrierMessage(
    String controlReference, Shipment shipment, byte[] content, Instant createdAt) {}
