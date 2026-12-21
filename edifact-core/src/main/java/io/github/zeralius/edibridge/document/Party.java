package io.github.zeralius.edibridge.document;

/**
 * A party named in a message (NAD).
 *
 * @param role what the party is in this document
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

  /** The party qualifiers the bridge knows; anything else is {@link #OTHER}. */
  public enum Role {
    SUPPLIER("SU"),
    BUYER("BY"),
    INVOICEE("IV"),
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
