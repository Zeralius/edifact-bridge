package io.github.zeralius.edibridge.service;

import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;

/** An interchange over the size limit: 413, before any parsing. */
class InterchangeTooLargeException extends ErrorResponseException {

  InterchangeTooLargeException(long bytes, long limit) {
    super(HttpStatus.CONTENT_TOO_LARGE);
    getBody().setTitle("Interchange too large");
    getBody().setDetail("The interchange has %d bytes; the limit is %d.".formatted(bytes, limit));
  }
}
