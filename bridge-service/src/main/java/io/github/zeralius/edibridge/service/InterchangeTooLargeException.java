package io.github.zeralius.edibridge.service;

import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;
import org.springframework.util.unit.DataSize;
import org.springframework.web.ErrorResponseException;

/** An interchange over the size limit: 413, before any parsing. */
class InterchangeTooLargeException extends ErrorResponseException {

  private InterchangeTooLargeException(long bytes, long limit) {
    super(HttpStatus.CONTENT_TOO_LARGE);
    getBody().setTitle("Interchange too large");
    getBody().setDetail("The interchange has %d bytes; the limit is %d.".formatted(bytes, limit));
  }

  static void check(String edifact, DataSize limit) {
    long bytes = edifact.getBytes(StandardCharsets.UTF_8).length;
    if (bytes > limit.toBytes()) {
      throw new InterchangeTooLargeException(bytes, limit.toBytes());
    }
  }
}
