package io.github.zeralius.edibridge.iftmin;

import static io.github.zeralius.edibridge.edifact.EdifactWriter.part;

import io.github.zeralius.edibridge.edifact.EdifactDates;
import io.github.zeralius.edibridge.edifact.EdifactReader;
import io.github.zeralius.edibridge.edifact.EdifactWriter;
import io.github.zeralius.edibridge.edifact.EdifactWriter.Part;
import io.github.zeralius.edibridge.edifact.Gs1;
import io.github.zeralius.edibridge.edifact.MessageSchemas;
import io.github.zeralius.edibridge.edifact.Problem;
import io.github.zeralius.edibridge.edifact.ReadResult;
import io.github.zeralius.edibridge.iftmin.Shipment.Address;
import io.github.zeralius.edibridge.iftmin.Shipment.Pallet;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * Writes the instruction for transport (IFTMIN, D.96A) for a shipment: one interchange with one
 * message, from the warehouse to the carrier.
 *
 * <p>Before it hands a message out, it reads the finished bytes back with the bridge's own reader
 * and the D.96A schema. A message that fails this check is never returned.
 *
 * <p>Thread-safe: one instance can serve any number of requests.
 */
public class TransportInstructionWriter {

  /** What the syntax identifier UNOC stands for. */
  public static final Charset CHARACTER_SET = StandardCharsets.ISO_8859_1;

  private static final String GLN_IN_UNB = "14"; // 0007
  private static final String GS1 = "9"; // 3055

  private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyMMdd");
  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HHmm");
  private static final DateTimeFormatter DATE_AND_TIME =
      DateTimeFormatter.ofPattern("yyyyMMddHHmm");

  private final String senderGln;
  private final EdifactWriter writer = new EdifactWriter(true);
  private final EdifactReader reader = new EdifactReader(MessageSchemas.outbound());

  /**
   * @param senderGln the GLN that carriers know the warehouse by
   */
  public TransportInstructionWriter(String senderGln) {
    if (!Gs1.isGln(senderGln)) {
      throw new IllegalArgumentException("The sender's GLN '%s' is not valid".formatted(senderGln));
    }
    this.senderGln = senderGln;
  }

  /**
   * Writes the message.
   *
   * @param shipment a shipment that {@link ShipmentCheck} has nothing to say against
   * @param controlReference the unique reference for this interchange (at most 14 characters)
   * @param preparedAt the time to put on the message
   * @return the interchange in {@link #CHARACTER_SET}
   * @throws InvalidOutputException if the result is not a valid message
   */
  public byte[] write(Shipment shipment, String controlReference, LocalDateTime preparedAt) {
    String edifact = writer.write(interchange(shipment, controlReference, preparedAt));
    byte[] content = encode(edifact, controlReference);
    ReadResult check = reader.read(new String(content, CHARACTER_SET));
    if (!check.valid()) {
      throw new InvalidOutputException(controlReference, check.problems());
    }
    return content;
  }

  /**
   * The usual ways to turn text into bytes write a question mark for a character they don't have.
   * In EDIFACT that is the release character: it would cancel the delimiter after it. This one
   * refuses instead.
   */
  private static byte[] encode(String edifact, String controlReference) {
    try {
      ByteBuffer encoded = CHARACTER_SET.newEncoder().encode(CharBuffer.wrap(edifact));
      byte[] content = new byte[encoded.remaining()];
      encoded.get(content);
      return content;
    } catch (CharacterCodingException e) {
      throw new InvalidOutputException(
          controlReference,
          List.of(
              Problem.general(
                  "UNSUPPORTED_CHARACTER", "A character doesn't exist in " + CHARACTER_SET)));
    }
  }

  private List<Part> interchange(
      Shipment shipment, String controlReference, LocalDateTime preparedAt) {
    List<Part> parts = new ArrayList<>();
    parts.add(
        part(
            "UNB",
            List.of("UNOC", "3"),
            List.of(senderGln, GLN_IN_UNB),
            List.of(shipment.carrier().gln(), GLN_IN_UNB),
            List.of(DATE.format(preparedAt), TIME.format(preparedAt)),
            controlReference,
            "",
            "IFTMIN"));
    List<Part> message = message(shipment, preparedAt);
    parts.addAll(message);
    parts.add(part("UNT", String.valueOf(message.size() + 1), "1"));
    parts.add(part("UNZ", "1", controlReference));
    return parts;
  }

  /** From UNH to the last segment before UNT. */
  private static List<Part> message(Shipment shipment, LocalDateTime preparedAt) {
    List<Part> parts = new ArrayList<>();
    parts.add(part("UNH", "1", List.of("IFTMIN", "D", "96A", "UN")));
    parts.add(part("BGM", "610", TextField.NUMBER.split(shipment.number()), "9"));
    parts.add(part("DTM", List.of("137", DATE_AND_TIME.format(preparedAt), "203")));
    parts.add(date("200", shipment.pickupDate()));
    if (!shipment.deliveryDate().isEmpty()) {
      parts.add(date("2", shipment.deliveryDate()));
    }
    // Totals, so the carrier can tell whether all pallets have arrived in its system
    parts.add(part("CNT", List.of("7", shipment.grossWeightKg().toPlainString(), "KGM")));
    parts.add(part("CNT", List.of("11", String.valueOf(shipment.pallets().size()))));
    parts.add(party("CZ", shipment.pickup()));
    parts.add(party("CN", shipment.delivery()));
    parts.add(
        part(
            "NAD",
            "CA",
            gln(shipment.carrier().gln()),
            "",
            TextField.NAME.split(shipment.carrier().name())));
    for (int i = 0; i < shipment.pallets().size(); i++) {
      parts.addAll(goodsItem(i + 1, shipment.pallets().get(i)));
    }
    return parts;
  }

  /** One pallet is one goods item, so its weight and its label belong together. */
  private static List<Part> goodsItem(int number, Pallet pallet) {
    // GS1's package types are numbers. The codes with letters are the UN's, the default.
    String agency = pallet.packageType().matches("\\d+") ? GS1 : "";
    return List.of(
        part(
            "GID",
            String.valueOf(number),
            List.of("1", pallet.packageType(), "", agency),
            pallet.cartons() == null ? "" : List.of(pallet.cartons().toString(), "CT")),
        part("FTX", "AAA", "", "", TextField.GOODS.split(pallet.goods())),
        part("MEA", "AAE", "G", List.of("KGM", pallet.grossWeightKg().toPlainString())),
        part("PCI", "33E"), // marked with an SSCC
        part("GIN", "BJ", pallet.sscc()));
  }

  private static Part party(String role, Address address) {
    return part(
        "NAD",
        role,
        gln(address.gln()),
        "",
        TextField.NAME.split(address.name()),
        TextField.STREET.split(address.street()),
        address.city(),
        "",
        address.postcode(),
        address.country());
  }

  private static List<String> gln(String gln) {
    return gln.isEmpty() ? List.of("") : List.of(gln, "", GS1);
  }

  private static Part date(String qualifier, String iso) {
    var date = EdifactDates.fromIso(iso).orElseThrow();
    return part("DTM", List.of(qualifier, date.value(), date.format()));
  }
}
