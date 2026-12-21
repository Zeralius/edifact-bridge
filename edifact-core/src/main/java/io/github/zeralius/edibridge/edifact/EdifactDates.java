package io.github.zeralius.edibridge.edifact;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Optional;

/**
 * EDIFACT dates (DTM segment, C507) to ISO-8601 and back. The format qualifier (2379) says how to
 * read the value: {@code 102} is CCYYMMDD, {@code 203} is CCYYMMDDHHMM. Others are rare in despatch
 * advices and are not supported.
 */
public final class EdifactDates {

  private static final DateTimeFormatter CCYYMMDD =
      DateTimeFormatter.ofPattern("uuuuMMdd").withResolverStyle(ResolverStyle.STRICT);
  private static final DateTimeFormatter CCYYMMDDHHMM =
      DateTimeFormatter.ofPattern("uuuuMMddHHmm").withResolverStyle(ResolverStyle.STRICT);

  private static final DateTimeFormatter ISO_DATE =
      DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);
  private static final DateTimeFormatter ISO_DATE_AND_TIME =
      DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm").withResolverStyle(ResolverStyle.STRICT);

  private EdifactDates() {}

  /** A date as DTM holds it: the value (2380) and its format qualifier (2379). */
  public record Formatted(String value, String format) {}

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

  /**
   * The other way round: {@code 2026-12-14} in format 102, {@code 2026-12-14T08:30} in format 203.
   * Empty if the text is neither. Seconds and time zones have no place in these formats, so a time
   * that has them is not accepted, rather than cut off.
   */
  public static Optional<Formatted> fromIso(String iso) {
    try {
      return switch (iso.length()) {
        case 10 -> Optional.of(new Formatted(CCYYMMDD.format(ISO_DATE.parse(iso)), "102"));
        case 16 ->
            Optional.of(new Formatted(CCYYMMDDHHMM.format(ISO_DATE_AND_TIME.parse(iso)), "203"));
        default -> Optional.empty();
      };
    } catch (DateTimeParseException e) {
      return Optional.empty();
    }
  }
}
