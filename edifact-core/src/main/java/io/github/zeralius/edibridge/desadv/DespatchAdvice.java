package io.github.zeralius.edibridge.desadv;

import java.math.BigDecimal;
import java.util.List;

/**
 * A despatch advice (DESADV), also called an advance shipping notice: the supplier tells the
 * warehouse what is on its way, before the truck arrives. The warehouse uses it to plan the goods
 * receipt and to check the delivery against it, pallet by pallet (SSCC) and line by line.
 *
 * <p>This is the bridge's own model, in the warehouse's words, not EDIFACT's. Dates are ISO-8601
 * strings ({@code 2026-12-14} or {@code 2026-12-14T08:30}), because EDIFACT sends either a date or
 * a date with time and the model shouldn't invent the missing part.
 *
 * @param messageReference the message's reference in its interchange (UNH 0062)
 * @param number the despatch advice number (BGM 1004), the supplier's delivery note number
 * @param function whether this is a new advice, a replacement or a cancellation (BGM 1225)
 * @param documentDate when the advice was written (DTM 137)
 * @param despatchDate when the goods left the supplier (DTM 11); empty string if not sent
 * @param estimatedDelivery when the goods should arrive (DTM 17 or 132); empty string if not sent
 * @param orderNumbers the buyer's order numbers this delivery belongs to (RFF+ON in SG1)
 * @param parties supplier, buyer, delivery address and others (SG2)
 * @param transport carrier and vehicle, if sent (SG6); null if not
 * @param packingLevels the shipment's packing hierarchy with packages and lines (SG10)
 */
public record DespatchAdvice(
    String messageReference,
    String number,
    MessageFunction function,
    String documentDate,
    String despatchDate,
    String estimatedDelivery,
    List<String> orderNumbers,
    List<Party> parties,
    Transport transport,
    List<PackingLevel> packingLevels) {

  public DespatchAdvice {
    orderNumbers = List.copyOf(orderNumbers);
    parties = List.copyOf(parties);
    packingLevels = List.copyOf(packingLevels);
  }

  /** Every line in the advice, across all packing levels. */
  public List<Line> lines() {
    return packingLevels.stream().flatMap(level -> level.lines().stream()).toList();
  }

  /** BGM 1225, message function. */
  public enum MessageFunction {
    /** 9: a new advice. */
    ORIGINAL,
    /** 5: replaces an earlier advice with the same number. */
    REPLACE,
    /** 1: the delivery won't come; the earlier advice is void. */
    CANCEL
  }

  /**
   * A party named in the advice (NAD in SG2).
   *
   * @param role what the party is in this delivery
   * @param roleCode the EDIFACT party qualifier as sent (3035), e.g. {@code SU}
   * @param id the party's identification (3039), usually a GLN
   * @param idAgency who issued the id (3055): {@code 9} is GS1, i.e. a GLN
   * @param name the party name (C080), lines joined with spaces
   * @param street street and number (C059)
   * @param postcode the postcode (3251)
   * @param city the city (3164)
   * @param country the ISO country code (3207)
   */
  public record Party(
      Role role,
      String roleCode,
      String id,
      String idAgency,
      String name,
      String street,
      String postcode,
      String city,
      String country) {

    /** The party qualifiers a despatch advice uses; anything else is {@link #OTHER}. */
    public enum Role {
      SUPPLIER("SU"),
      BUYER("BY"),
      DELIVERY_PARTY("DP"),
      SHIP_TO("ST"),
      SHIPPER("SH"),
      CONSIGNOR("CZ"),
      CONSIGNEE("CN"),
      CARRIER("CA"),
      OTHER("");

      private final String code;

      Role(String code) {
        this.code = code;
      }

      public static Role of(String code) {
        for (Role role : values()) {
          if (role.code.equals(code)) {
            return role;
          }
        }
        return OTHER;
      }
    }
  }

  /**
   * How the goods travel (TDT in SG6).
   *
   * @param stageQualifier the transport stage (8051), e.g. {@code 12} for the main carriage
   * @param conveyanceReference the carrier's trip or consignment number (8028)
   * @param modeCode the mode of transport (8067), e.g. {@code 30} for road
   * @param carrierId the carrier's identification (C040 3127)
   * @param carrierName the carrier's name (C040 3128)
   */
  public record Transport(
      String stageQualifier,
      String conveyanceReference,
      String modeCode,
      String carrierId,
      String carrierName) {}

  /**
   * One level of the packing hierarchy (CPS in SG10). A shipment is usually level 1, its pallets
   * level 2 with parent 1, and so on. Each level lists its packages and the lines packed on it.
   *
   * @param id the hierarchical id (7164)
   * @param parentId the parent level's id (7166); empty string for the top level
   * @param packages the packages at this level (SG11)
   * @param lines the article lines packed at this level (SG15)
   */
  public record PackingLevel(
      String id, String parentId, List<Packaging> packages, List<Line> lines) {

    public PackingLevel {
      packages = List.copyOf(packages);
      lines = List.copyOf(lines);
    }
  }

  /**
   * A group of identical packages (PAC in SG11), e.g. "2 pallets", with their labels.
   *
   * @param count how many (7224)
   * @param typeCode the package type (C202 7065), e.g. {@code 201} for an ISO pallet or {@code PX}
   *     for a pallet in UN/ECE Rec. 21
   * @param ssccs the serial shipping container codes on the labels (GIN+BJ in SG14)
   */
  public record Packaging(int count, String typeCode, List<String> ssccs) {

    public Packaging {
      ssccs = List.copyOf(ssccs);
    }
  }

  /**
   * One article line (LIN in SG15).
   *
   * @param lineNumber the line number (1082)
   * @param gtin the article's GTIN (C212 7140 with type {@code SRV} or {@code EN}); empty if not
   *     sent
   * @param supplierArticleNumber the supplier's article number (PIA, type {@code SA})
   * @param buyerArticleNumber the buyer's article number (PIA, type {@code IN} or {@code BP})
   * @param batchNumber the batch or lot (PIA, type {@code NB})
   * @param description the article description (IMD, C273 7008)
   * @param quantity the despatched quantity (QTY+12)
   * @param unit the unit of measure (6411), e.g. {@code PCE}; empty means pieces
   * @param bestBefore the best-before date (DTM 361); empty if not sent
   * @param orderNumber the order this line belongs to (RFF+ON in SG16); empty if not sent
   * @param orderLineNumber the line in that order (RFF+ON, 1156); empty if not sent
   */
  public record Line(
      int lineNumber,
      String gtin,
      String supplierArticleNumber,
      String buyerArticleNumber,
      String batchNumber,
      String description,
      BigDecimal quantity,
      String unit,
      String bestBefore,
      String orderNumber,
      String orderLineNumber) {}
}
