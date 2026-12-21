package io.github.zeralius.edibridge.edifact;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.zeralius.edibridge.edifact.EdifactDates.Formatted;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class EdifactDatesTest {

  @Test
  void writesWhatItReads() {
    assertThat(EdifactDates.fromIso("2026-12-22")).contains(new Formatted("20261222", "102"));
    assertThat(EdifactDates.toIso("20261222", "102")).contains("2026-12-22");

    assertThat(EdifactDates.fromIso("2026-12-22T08:05"))
        .contains(new Formatted("202612220805", "203"));
    assertThat(EdifactDates.toIso("202612220805", "203")).contains("2026-12-22T08:05");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "2026-02-30",
        "2026-12-22T24:00",
        "2026-12-22T08:05:30", // there is no room for seconds
        "2026-12-22T08:05Z",
        "22.12.2026",
        "tomorrow at eight"
      })
  void refusesWhatHasNoEdifactForm(String text) {
    assertThat(EdifactDates.fromIso(text)).isEmpty();
  }
}
