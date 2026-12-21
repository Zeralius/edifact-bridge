package io.github.zeralius.edibridge.wms;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** Reports one shipment to the bridge over REST. */
@Component
class BridgeClient {

  /** These answers are about the shipment itself. Any other failure can pass without a change. */
  private static final Set<Integer> SHIPMENT_REFUSED = Set.of(400, 409, 413, 422);

  private static final int MAX_ANSWER_LENGTH = 4000; // enough for a long list of problems

  private final RestClient http;

  BridgeClient(RestClient.Builder builder, WmsProperties properties) {
    this.http = builder.baseUrl(properties.bridge().url()).build();
  }

  enum Outcome {
    REPORTED,
    /** Not like this; another try would not help. */
    REFUSED,
    /** Not now; worth another try. */
    UNAVAILABLE
  }

  record Answer(Outcome outcome, String text) {}

  /**
   * Reports a shipment. It needs no message id of its own: the bridge recognises a repeated
   * shipment by its number.
   */
  Answer report(String shipment) {
    try {
      return http.post()
          .uri("/api/v1/shipments")
          .contentType(MediaType.APPLICATION_JSON)
          .body(shipment.getBytes(StandardCharsets.UTF_8))
          .exchange((request, response) -> answer(response));
    } catch (RuntimeException e) { // no connection, a timeout, a broken answer
      Throwable cause = e.getCause() == null ? e : e.getCause(); // RestClient wraps I/O errors
      return new Answer(Outcome.UNAVAILABLE, clean(cause.toString()));
    }
  }

  private static Answer answer(ClientHttpResponse response) throws IOException {
    HttpStatusCode status = response.getStatusCode();
    byte[] body = response.getBody().readNBytes(MAX_ANSWER_LENGTH);
    String text = "HTTP " + status.value() + " " + new String(body, StandardCharsets.UTF_8);
    Outcome outcome;
    if (status.is2xxSuccessful()) {
      outcome = Outcome.REPORTED;
    } else if (SHIPMENT_REFUSED.contains(status.value())) {
      outcome = Outcome.REFUSED;
    } else {
      outcome = Outcome.UNAVAILABLE;
    }
    return new Answer(outcome, clean(text));
  }

  private static String clean(String text) {
    return text.replace('\0', ' ').strip(); // PostgreSQL doesn't store NUL in text
  }
}
