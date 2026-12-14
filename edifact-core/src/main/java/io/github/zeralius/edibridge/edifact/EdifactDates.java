package io.github.zeralius.edibridge.edifact;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Optional;

/**
 * EDIFACT dates (DTM segment, C507) to ISO-8601. The format qualifier (2379) says how to read the
 * value: {@code 102} is CCYYMMDD, {@code 203} is CCYYMMDDHHMM. Others are rare in despatch advices
 * and are not supported.
 */
public final class EdifactDates {

  private static final DateTimeFormatter CCYYMMDD =
      DateTimeFormatter.ofPattern("uuuuMMdd").withResolverStyle(ResolverStyle.STRICT);
  private static final DateTimeFormatter CCYYMMDDHHMM =
      DateTimeFormatter.ofPattern("uuuuMMddHHmm").withResolverStyle(ResolverStyle.STRICT);

  private EdifactDates() {}

  /**
   * The date as ISO-8601 ({@code 2026-12-14} or {@code 2026-12-14T08:30}), or empty if the value
   * doesn't fit its format.
   */
  public static Optional<String> toIso(String value, String format) {
    try {
      return switch (format) {
        case "102", "" -> Optional.of(LocalDate.parse(value, CCYYMMDD).toString());
        case "203" -> Optional.of(LocalDateTime.parse(value, CCYYMMDDHHMM).toString());
        default -> Optional.empty();
      };
    } catch (DateTimeParseException e) {
      return Optional.empty();
    }
  }
}
