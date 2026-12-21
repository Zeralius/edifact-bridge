package io.github.zeralius.edibridge.service;

import io.github.zeralius.edibridge.InboundConverter;
import io.github.zeralius.edibridge.contrl.ContrlWriter;
import io.github.zeralius.edibridge.iftmin.TransportInstructionWriter;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class BridgeServiceApplication {

  public static void main(String[] args) {
    SpringApplication.run(BridgeServiceApplication.class, args);
  }

  /** Stateless and thread-safe: one converter (with its loaded schemas) serves every request. */
  @Bean
  InboundConverter inboundConverter() {
    return new InboundConverter();
  }

  @Bean
  ContrlWriter contrlWriter() {
    return new ContrlWriter();
  }

  /** With a wrong GLN the bridge doesn't start: no carrier would know who the messages are from. */
  @Bean
  TransportInstructionWriter transportInstructionWriter(BridgeProperties properties) {
    return new TransportInstructionWriter(properties.senderGln());
  }
}
