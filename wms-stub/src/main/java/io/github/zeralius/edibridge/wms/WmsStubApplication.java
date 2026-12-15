package io.github.zeralius.edibridge.wms;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** Stands in for a real warehouse system, so the bridge can be shown end to end. */
@SpringBootApplication
public class WmsStubApplication {

  public static void main(String[] args) {
    SpringApplication.run(WmsStubApplication.class, args);
  }
}
