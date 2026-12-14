package io.github.zeralius.edibridge;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** The sample interchanges in the repository's {@code samples} folder. */
public final class Samples {

  private Samples() {}

  public static String read(String name) {
    try {
      return Files.readString(Path.of("..", "samples", name), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
