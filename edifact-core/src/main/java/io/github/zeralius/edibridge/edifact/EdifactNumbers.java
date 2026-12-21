package io.github.zeralius.edibridge.edifact;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Numbers as EDIFACT writes them: digits, a decimal mark (point or comma) and a minus sign in
 * front.
 *
 * <p>StAEDI's numeric check also lets an exponent through ({@code 1E999999999}). Java reads that as
 * a valid number, and the first calculation with it fills the memory or runs for minutes. So every
 * number the bridge reads goes through here, before any arithmetic.
 */
public final class EdifactNumbers {

  private static final Pattern PLAIN = Pattern.compile("-?(\\d+([.,]\\d*)?|[.,]\\d+)");

  private EdifactNumbers() {}

  /** True for {@code 480}, {@code -12,5} and {@code .5}; false for {@code 1E9} or {@code 4 8}. */
  public static boolean isPlain(String value) {
    return PLAIN.matcher(value).matches();
  }

  /** The number, or empty if it isn't one in EDIFACT's notation. */
  public static Optional<BigDecimal> parse(String value) {
    return isPlain(value) ? Optional.of(new BigDecimal(value.replace(',', '.'))) : Optional.empty();
  }
}
