package io.github.zeralius.edibridge.service;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * Settings under {@code edibridge.*}.
 *
 * @param maxInterchangeSize the largest interchange the API accepts; larger ones get 413. A
 *     despatch advice for a full truck is a few hundred kilobytes at most.
 * @param senderGln the GLN that carriers know the warehouse by; the sender of the messages to them
 * @param wms how to reach the warehouse system, and how often to try, there and at the others
 * @param receivers other systems that get documents too, by name
 */
@ConfigurationProperties("edibridge")
public record BridgeProperties(
    @DefaultValue("2MB") DataSize maxInterchangeSize,
    String senderGln,
    Wms wms,
    Map<String, Receiver> receivers) {

  public BridgeProperties {
    receivers = receivers == null ? Map.of() : Map.copyOf(receivers);
  }

  /**
   * Settings under {@code edibridge.receivers.<name>.*}.
   *
   * @param url the system's base URL
   * @param documents what it gets; everything if nothing is set
   */
  public record Receiver(URI url, Set<DocumentType> documents) {

    public Receiver {
      documents = documents == null ? Set.of() : Set.copyOf(documents);
    }
  }

  /**
   * Settings under {@code edibridge.wms.*}.
   *
   * @param url the warehouse system's base URL
   * @param pollInterval how often the relay looks for deliveries that are due
   * @param firstRetryAfter the pause after the first failed attempt; it doubles with each further
   *     one
   * @param maxRetryAfter the longest pause between attempts
   */
  public record Wms(
      URI url,
      @DefaultValue("500ms") Duration pollInterval,
      @DefaultValue("2s") Duration firstRetryAfter,
      @DefaultValue("5m") Duration maxRetryAfter) {}
}
