package io.github.zeralius.edibridge;

import io.github.zeralius.edibridge.desadv.DespatchAdvice;
import io.github.zeralius.edibridge.desadv.DespatchAdviceMapper;
import io.github.zeralius.edibridge.edifact.EdifactReader;
import io.github.zeralius.edibridge.edifact.Interchange;
import io.github.zeralius.edibridge.edifact.Message;
import io.github.zeralius.edibridge.edifact.MessageSchemas;
import io.github.zeralius.edibridge.edifact.Problem;
import io.github.zeralius.edibridge.edifact.ReadResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The inbound half of the bridge in one call: EDIFACT text in, the warehouse's documents out, with
 * every problem found by the syntax check (StAEDI), the message schema and the business checks.
 *
 * <p>Thread-safe; create one and share it.
 */
public class InboundConverter {

  private final EdifactReader reader;

  public InboundConverter() {
    this(new EdifactReader(new MessageSchemas()));
  }

  public InboundConverter(EdifactReader reader) {
    this.reader = reader;
  }

  /**
   * What came out of one interchange.
   *
   * @param interchange the envelope and raw messages; empty if the input wasn't EDIFACT
   * @param despatchAdvices the DESADV messages, mapped
   * @param problems everything wrong; the documents are only safe to use when this is empty
   */
  public record Conversion(
      Optional<Interchange> interchange,
      List<DespatchAdvice> despatchAdvices,
      List<Problem> problems) {

    public Conversion {
      despatchAdvices = List.copyOf(despatchAdvices);
      problems = List.copyOf(problems);
    }

    public boolean valid() {
      return interchange.isPresent() && problems.isEmpty();
    }
  }

  public Conversion convert(String edifact) {
    ReadResult read = reader.read(edifact);
    List<Problem> problems = new ArrayList<>(read.problems());
    List<DespatchAdvice> advices = new ArrayList<>();
    for (Message message : read.interchange().map(Interchange::messages).orElse(List.of())) {
      if (isDespatchAdvice(message)) {
        var mapped = DespatchAdviceMapper.map(message);
        advices.add(mapped.advice());
        problems.addAll(mapped.problems());
      }
    }
    return new Conversion(read.interchange(), advices, problems);
  }

  private static boolean isDespatchAdvice(Message message) {
    return message.type().equals(DespatchAdviceMapper.TYPE)
        && message.directory().equals(DespatchAdviceMapper.DIRECTORY)
        && message.segment("BGM").isPresent();
  }
}
