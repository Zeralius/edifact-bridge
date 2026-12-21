package io.github.zeralius.edibridge.wms;

import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;

/** The notice doesn't fit what the warehouse already has. Sending it again won't help: 409. */
class DeliveryConflictException extends ErrorResponseException {

  DeliveryConflictException(String detail) {
    super(HttpStatus.CONFLICT);
    getBody().setTitle("Delivery notice refused");
    getBody().setDetail(detail);
  }
}
