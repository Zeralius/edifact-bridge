package io.github.zeralius.edibridge.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Shared by the tests: a real PostgreSQL, a fake warehouse, the sample files. */
final class TestSupport {

  private TestSupport() {}

  static String sample(String name) {
    try {
      return Files.readString(Path.of("..", "samples", name), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class Infrastructure {

    /** The same version as in compose.yaml. */
    @Bean
    @ServiceConnection
    PostgreSQLContainer postgres() {
      return new PostgreSQLContainer("postgres:18-alpine");
    }

    @Bean
    FakeWms fakeWms() {
      return new FakeWms();
    }

    @Bean
    DynamicPropertyRegistrar wmsProperties(FakeWms wms) {
      return registry -> {
        registry.add("edibridge.wms.url", wms::url);
        registry.add("edibridge.wms.poll-interval", () -> "50ms");
        registry.add("edibridge.wms.first-retry-after", () -> "100ms");
        registry.add("edibridge.wms.max-retry-after", () -> "400ms");
      };
    }
  }
}
