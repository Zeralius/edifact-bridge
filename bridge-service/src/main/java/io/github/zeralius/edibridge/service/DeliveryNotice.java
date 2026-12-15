package io.github.zeralius.edibridge.service;

import io.github.zeralius.edibridge.desadv.DespatchAdvice;

/**
 * What the warehouse gets: one despatch advice, and the interchange it came in. {@code
 * samples/wms/delivery-notice.json} shows it.
 */
record DeliveryNotice(ConversionResponse.Envelope interchange, DespatchAdvice despatchAdvice) {}
