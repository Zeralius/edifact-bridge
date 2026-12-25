package io.github.zeralius.edibridge.service;

import java.net.URI;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * The systems the bridge delivers to: the warehouse system, which gets everything, and any others
 * from {@code edibridge.receivers}. Wrong settings stop the bridge at the start, because later they
 * would only show as documents that never arrive.
 */
@Component
class Receivers {

  /** The name of the warehouse system. Deliveries from before there were several carry it too. */
  static final String WMS = "wms";

  private final List<Receiver> all;

  Receivers(BridgeProperties properties) {
    List<Receiver> receivers = new ArrayList<>();
    receivers.add(receiver(WMS, properties.wms().url(), Set.of()));
    properties
        .receivers()
        .forEach((name, settings) -> {
          if (name.equals(WMS)) {
            throw new IllegalArgumentException(
                "The receiver \"wms\" is set with edibridge.wms.url, choose another name");
          }
          receivers.add(receiver(name, settings.url(), settings.documents()));
        });
    this.all = List.copyOf(receivers);
  }

  /**
   * One system.
   *
   * @param name identifies it in the database, the API, the logs and the metrics
   */
  record Receiver(String name, URI url, Set<DocumentType> documents) {}

  List<Receiver> all() {
    return all;
  }

  /** The names of those that get this kind of document. */
  List<String> of(DocumentType type) {
    return all.stream()
        .filter(receiver -> receiver.documents().contains(type))
        .map(Receiver::name)
        .toList();
  }

  private static Receiver receiver(String name, URI url, Set<DocumentType> documents) {
    if (!name.matches("[a-z0-9][a-z0-9-]{0,49}")) {
      throw new IllegalArgumentException(
          "The receiver \"%s\" needs a name of lower case letters, digits and hyphens"
              .formatted(name));
    }
    if (url == null
        || url.getHost() == null
        || !Set.of("http", "https").contains(url.getScheme())) {
      throw new IllegalArgumentException(
          "The receiver \"%s\" needs a URL that starts with http:// or https://".formatted(name));
    }
    return new Receiver(
        name, url, documents.isEmpty() ? EnumSet.allOf(DocumentType.class) : Set.copyOf(documents));
  }
}
