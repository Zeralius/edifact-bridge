package io.github.zeralius.edibridge.edifact;

import io.xlate.edi.schema.EDISchemaException;
import io.xlate.edi.schema.Schema;
import io.xlate.edi.schema.SchemaFactory;
import io.xlate.edi.stream.EDIOutputFactory;
import io.xlate.edi.stream.EDIStreamConstants.Delimiters;
import io.xlate.edi.stream.EDIStreamException;
import io.xlate.edi.stream.EDIStreamWriter;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Writes segments as an EDIFACT interchange with StAEDI, which sets the delimiters and puts the
 * release character in front of a delimiter inside a value.
 *
 * <p>It writes what it is told, even if a value is too long or a segment is in the wrong place.
 * Whoever uses it has to make sure that the result is right.
 *
 * <p>Thread-safe: one instance can serve any number of requests.
 */
public class EdifactWriter {

  private final EDIOutputFactory factory;
  private final Schema envelope;

  /**
   * @param serviceAdvice true to start with a UNA segment, which names the delimiters and the
   *     decimal mark even though they are the usual ones
   */
  public EdifactWriter(boolean serviceAdvice) {
    factory = EDIOutputFactory.newFactory();
    factory.setProperty(EDIOutputFactory.TRUNCATE_EMPTY_ELEMENTS, true);
    if (serviceAdvice) {
      factory.setProperty(Delimiters.DECIMAL, '.'); // makes StAEDI write the UNA
    }
    factory.setErrorReporter((error, writer, location, data, typeReference) -> {});
    try {
      envelope = SchemaFactory.newFactory().getControlSchema("EDIFACT", new String[] {"UNOC", "3"});
    } catch (EDISchemaException e) {
      throw new IllegalStateException("StAEDI has no envelope schema for UNOC:3", e);
    }
  }

  /** A segment to write: each element is a list of components. */
  public record Part(String tag, List<List<String>> elements) {}

  /** An element is a string, or a list of strings if it is a composite. */
  @SuppressWarnings("unchecked")
  public static Part part(String tag, Object... elements) {
    List<List<String>> all = new ArrayList<>();
    for (Object element : elements) {
      all.add(element instanceof List<?> list ? (List<String>) list : List.of((String) element));
    }
    return new Part(tag, all);
  }

  /** The whole interchange as text, from UNB to UNZ, without line breaks. */
  public String write(List<Part> segments) {
    var out = new ByteArrayOutputStream();
    try (EDIStreamWriter writer = factory.createEDIStreamWriter(out, "UTF-8")) {
      writer.setControlSchema(envelope);
      writer.startInterchange();
      for (Part segment : segments) {
        writer.writeStartSegment(segment.tag());
        for (List<String> components : segment.elements()) {
          writer.writeStartElement();
          if (components.size() == 1) {
            writer.writeElementData(components.getFirst());
          } else {
            for (String component : components) {
              writer.writeComponent(component);
            }
          }
          writer.endElement();
        }
        writer.writeEndSegment();
      }
      writer.endInterchange();
    } catch (EDIStreamException e) {
      throw new IllegalStateException("Could not write the interchange", e);
    }
    return out.toString(StandardCharsets.UTF_8);
  }
}
