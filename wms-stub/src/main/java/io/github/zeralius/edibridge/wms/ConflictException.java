package io.github.zeralius.edibridge.wms;

import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;

/** The document doesn't fit what the warehouse already has. Sending it again won't help: 409. */
class ConflictException extends ErrorResponseException {

  ConflictException(String title, String detail) {
    super(HttpStatus.CONFLICT);
    getBody().setTitle(title);
    getBody().setDetail(detail);
  }
}
