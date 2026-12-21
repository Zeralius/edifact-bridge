package io.github.zeralius.edibridge.wms;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings under {@code wms.*}.
 *
 * @param bridge how to reach the EDIFACT bridge
 */
@ConfigurationProperties("wms")
record WmsProperties(Bridge bridge) {

  /**
   * Settings under {@code wms.bridge.*}.
   *
   * @param url the bridge's base URL
   * @param pollInterval how often to look for shipments that are due
   * @param firstRetryAfter the pause after the first failed attempt; it doubles with each further
   *     one
   * @param maxRetryAfter the longest pause between attempts
   */
  record Bridge(
      URI url,
      @DefaultValue("500ms") Duration pollInterval,
      @DefaultValue("2s") Duration firstRetryAfter,
      @DefaultValue("5m") Duration maxRetryAfter) {}
}
