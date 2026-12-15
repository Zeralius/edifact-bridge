package io.github.zeralius.edibridge.service;

import io.github.zeralius.edibridge.edifact.Problem;
import java.net.URI;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

/** The RFC 9457 body for an interchange with problems: 422 with all of them. */
final class Refusal {

  static final URI TYPE = URI.create("https://github.com/Zeralius/edifact-bridge#problems");

  private Refusal() {}

  static ProblemDetail of(List<Problem> problems) {
    var detail =
        ProblemDetail.forStatusAndDetail(
            HttpStatus.UNPROCESSABLE_CONTENT,
            problems.size() == 1
                ? "The interchange has 1 problem."
                : "The interchange has %d problems.".formatted(problems.size()));
    detail.setTitle("Interchange not accepted");
    detail.setType(TYPE);
    detail.setProperty("problems", problems);
    return detail;
  }
}
