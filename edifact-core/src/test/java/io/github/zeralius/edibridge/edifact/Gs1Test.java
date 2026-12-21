package io.github.zeralius.edibridge.edifact;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class Gs1Test {

  // Built for these tests with GS1's prefix 952, which is reserved for examples
  @ParameterizedTest
  @ValueSource(strings = {"95212340", "952123400017", "9521234000105", "19521234000102"})
  void acceptsGtin8To14WithACorrectCheckDigit(String gtin) {
    assertThat(Gs1.isGtin(gtin)).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"9521234000106", "952123400010", "95212340001050", "952123400010X", ""})
  void refusesBrokenGtins(String gtin) {
    assertThat(Gs1.isGtin(gtin)).isFalse();
  }

  @Test
  void checksSsccs() {
    assertThat(Gs1.isSscc("395200000000000012")).isTrue();
    assertThat(Gs1.isSscc("395200000000000011")).isFalse(); // wrong check digit
    assertThat(Gs1.isSscc("39520000000000001")).isFalse(); // 17 digits
  }

  @Test
  void checksGlns() {
    assertThat(Gs1.isGln("9520000000028")).isTrue();
    assertThat(Gs1.isGln("9520000000029")).isFalse(); // wrong check digit
    assertThat(Gs1.isGln("95212340")).isFalse(); // a GTIN-8 is not a GLN
  }

  @Test
  void refusesNull() {
    assertThat(Gs1.isGtin(null)).isFalse();
    assertThat(Gs1.isSscc(null)).isFalse();
    assertThat(Gs1.isGln(null)).isFalse();
  }
}
