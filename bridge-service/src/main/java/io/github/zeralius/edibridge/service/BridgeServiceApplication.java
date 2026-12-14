package io.github.zeralius.edibridge.service;

import io.github.zeralius.edibridge.InboundConverter;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
@ConfigurationPropertiesScan
public class BridgeServiceApplication {

  public static void main(String[] args) {
    SpringApplication.run(BridgeServiceApplication.class, args);
  }

  /** Stateless and thread-safe: one converter (with its loaded schemas) serves every request. */
  @Bean
  InboundConverter inboundConverter() {
    return new InboundConverter();
  }
}
