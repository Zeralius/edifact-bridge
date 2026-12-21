package io.github.zeralius.edibridge.iftmin;

import java.util.ArrayList;
import java.util.List;

/**
 * The room IFTMIN has for a text: a number of lines (components of one data element) with a number
 * of characters each. The check and the writer both use it, so what the check lets through fits.
 */
enum TextField {
  NUMBER(1, 35), // BGM 1004
  NAME(5, 35), // NAD C080
  STREET(4, 35), // NAD C059
  CITY(1, 35), // NAD 3164
  POSTCODE(1, 9), // NAD 3251
  PACKAGE_TYPE(1, 17), // GID 7065
  GOODS(5, 70); // FTX C108

  private final int lines;
  private final int length;

  TextField(int lines, int length) {
    this.lines = lines;
    this.length = length;
  }

  boolean fits(String text) {
    return split(text).size() <= lines;
  }

  /** The text in lines, broken at a space where there is one. */
  List<String> split(String text) {
    List<String> parts = new ArrayList<>();
    String rest = text;
    while (rest.length() > length) {
      int space = rest.lastIndexOf(' ', length);
      int end = space > 0 ? space : length;
      parts.add(rest.substring(0, end).strip());
      rest = rest.substring(end).strip();
    }
    parts.add(rest);
    return parts;
  }

  String limit() {
    return lines == 1
        ? "%d characters".formatted(length)
        : "%d lines of %d characters".formatted(lines, length);
  }
}
