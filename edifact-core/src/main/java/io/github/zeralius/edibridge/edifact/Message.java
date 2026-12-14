package io.github.zeralius.edibridge.edifact;

import java.util.List;

/**
 * One message (UNH ... UNT) of an interchange.
 *
 * @param reference the message reference number (UNH 0062), unique within the interchange
 * @param type the message type, e.g. {@code DESADV}
 * @param version the directory version, e.g. {@code D}
 * @param release the directory release, e.g. {@code 96A}
 * @param agency the controlling agency, e.g. {@code UN}
 * @param associationCode the association assigned code, e.g. {@code EAN005} for an EANCOM subset;
 *     empty if none
 * @param children the message body between UNH and UNT, as a tree of segments and groups
 */
public record Message(
    String reference,
    String type,
    String version,
    String release,
    String agency,
    String associationCode,
    List<EdiNode> children)
    implements SegmentContainer {

  public Message {
    children = List.copyOf(children);
  }

  /** {@code D96A} for version D, release 96A: the directory the message was built from. */
  public String directory() {
    return version + release;
  }
}
