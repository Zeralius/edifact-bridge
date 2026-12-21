package io.github.zeralius.edibridge.edifact;

import io.xlate.edi.schema.EDISchemaException;
import io.xlate.edi.schema.Schema;
import io.xlate.edi.schema.SchemaFactory;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The message schemas this bridge knows, one StAEDI schema file per directory and message type, at
 * {@code <folder>/<directory>/<type>.xml} on the class path (e.g. {@code
 * /edifact/D96A/DESADV.xml}). What the bridge reads and what it writes are in different folders: a
 * message it can write is not one it accepts. A schema gives the reader the message's segment
 * groups and lets it validate every segment and element. Schemas are loaded once and shared; StAEDI
 * schemas are immutable.
 */
public class MessageSchemas {

  private final String folder;
  private final SchemaFactory factory = SchemaFactory.newFactory();
  private final Map<String, Optional<Schema>> cache = new ConcurrentHashMap<>();

  /** The messages the bridge accepts from partners. */
  public MessageSchemas() {
    this("/edifact");
  }

  private MessageSchemas(String folder) {
    this.folder = folder;
  }

  /** The messages the bridge writes itself, to check them before they go out. */
  public static MessageSchemas outbound() {
    return new MessageSchemas("/edifact-outbound");
  }

  /** The schema for this message, or empty if the bridge doesn't support it. */
  public Optional<Schema> find(String directory, String messageType) {
    return cache.computeIfAbsent(directory + "/" + messageType, this::load);
  }

  private Optional<Schema> load(String path) {
    String resource = folder + "/" + path + ".xml";
    try (InputStream in = MessageSchemas.class.getResourceAsStream(resource)) {
      if (in == null) {
        return Optional.empty();
      }
      return Optional.of(factory.createSchema(in));
    } catch (IOException e) {
      throw new UncheckedIOException("Can't read schema " + resource, e);
    } catch (EDISchemaException e) {
      throw new IllegalStateException("Broken schema " + resource, e);
    }
  }
}
