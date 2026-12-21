package io.github.zeralius.edibridge.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** Hands one document to the warehouse system over REST. */
@Component
class WmsClient {

  /**
   * The answers that are about the document itself. Sending the same document again would get the
   * same answer. Everything else (no connection, 5xx, but also 401 or 404) says something about the
   * warehouse system or the way to it, and can be fixed without touching the document.
   */
  private static final Set<Integer> DOCUMENT_REFUSED = Set.of(400, 409, 413, 422);

  private static final int MAX_ERROR_LENGTH = 500;

  private final RestClient http;

  WmsClient(RestClient.Builder builder, BridgeProperties properties) {
    this.http = builder.baseUrl(properties.wms().url()).build();
  }

  sealed interface Outcome {
    record Delivered() implements Outcome {}

    /** Not now; worth another try. */
    record Unavailable(String error) implements Outcome {}

    /** Not like this; another try would not help. */
    record Refused(String error) implements Outcome {}
  }

  /**
   * Delivers a document.
   *
   * @param messageId stays the same for every attempt, so the warehouse can tell that it already
   *     has the document when only its answer got lost
   */
  Outcome deliver(DocumentType type, UUID messageId, String json) {
    try {
      return http.post()
          .uri(type.path())
          .header("Idempotency-Key", messageId.toString())
          .contentType(MediaType.APPLICATION_JSON)
          .body(json.getBytes(StandardCharsets.UTF_8))
          .exchange((request, response) -> outcome(response));
    } catch (RuntimeException e) { // no connection, a timeout, a broken answer
      Throwable cause = e.getCause() == null ? e : e.getCause(); // RestClient wraps I/O errors
      return new Outcome.Unavailable(shortened(cause.toString()));
    }
  }

  private static Outcome outcome(ClientHttpResponse response) throws IOException {
    HttpStatusCode status = response.getStatusCode();
    if (status.is2xxSuccessful()) {
      return new Outcome.Delivered();
    }
    byte[] body = response.getBody().readNBytes(MAX_ERROR_LENGTH);
    String error =
        shortened("HTTP " + status.value() + " " + new String(body, StandardCharsets.UTF_8));
    return DOCUMENT_REFUSED.contains(status.value())
        ? new Outcome.Refused(error)
        : new Outcome.Unavailable(error);
  }

  private static String shortened(String error) {
    String clean = error.replace('\0', ' ').strip(); // PostgreSQL doesn't store NUL in text
    return clean.length() <= MAX_ERROR_LENGTH ? clean : clean.substring(0, MAX_ERROR_LENGTH);
  }
}
