package io.github.zeralius.edibridge.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

/** Who gets what, set with environment variables as in Docker. */
class ReceiversTest {

  @Test
  void theWarehouseAloneGetsEverything() {
    var receivers = with(Map.of());
    assertThat(receivers.of(DocumentType.DESPATCH_ADVICE)).containsExactly("wms");
    assertThat(receivers.of(DocumentType.INVOICE)).containsExactly("wms");
  }

  @Test
  void anotherReceiverGetsWhatItAsksFor() {
    var receivers =
        with(
            Map.of(
                "EDIBRIDGE_RECEIVERS_DOCKBOOKING_URL", "http://bridge-gateway:8103",
                "EDIBRIDGE_RECEIVERS_DOCKBOOKING_DOCUMENTS", "DESPATCH_ADVICE"));
    assertThat(receivers.of(DocumentType.DESPATCH_ADVICE)).containsExactly("wms", "dockbooking");
    assertThat(receivers.of(DocumentType.INVOICE)).containsExactly("wms");
  }

  @Test
  void aReceiverWithoutAListGetsEverything() {
    var receivers = with(Map.of("EDIBRIDGE_RECEIVERS_BOOKS_URL", "https://books.example.com"));
    assertThat(receivers.of(DocumentType.INVOICE)).containsExactly("wms", "books");
  }

  @Test
  void wrongSettingsStopTheBridgeAtTheStart() {
    for (var wrong :
        List.of(
            Map.of("EDIBRIDGE_RECEIVERS_YARD_DOCUMENTS", "INVOICE"),
            Map.of("EDIBRIDGE_RECEIVERS_YARD_URL", "bridge-gateway:8103"),
            Map.of("EDIBRIDGE_RECEIVERS_YARD_URL", "/yard"),
            Map.of("EDIBRIDGE_RECEIVERS_WMS_URL", "http://other"))) {
      assertThatThrownBy(() -> with(wrong)).hasMessageContaining("receiver");
    }
    assertThatThrownBy(() ->
            with(
                Map.of(
                    "EDIBRIDGE_RECEIVERS_YARD_URL", "http://yard",
                    "EDIBRIDGE_RECEIVERS_YARD_DOCUMENTS", "ORDER")))
        .hasMessageContaining("receivers");
  }

  private static Receivers with(Map<String, String> variables) {
    Map<String, Object> all = new HashMap<>(variables);
    all.put("EDIBRIDGE_WMS_URL", "http://localhost:8096");
    var environment = new StandardEnvironment();
    environment
        .getPropertySources()
        .forEach(s -> environment.getPropertySources().remove(s.getName()));
    environment
        .getPropertySources()
        .addFirst(
            new SystemEnvironmentPropertySource(
                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, all));
    ConfigurationPropertySources.attach(environment);
    return new Receivers(Binder.get(environment).bind("edibridge", BridgeProperties.class).get());
  }
}
