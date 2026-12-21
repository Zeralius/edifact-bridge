package io.github.zeralius.edibridge.edifact;

/**
 * GS1 check digits. GTINs (article numbers), GLNs (location numbers) and SSCCs (pallet and parcel
 * labels) all end in a mod-10 check digit, so a typo in a despatch advice can be caught before the
 * warehouse looks for an article that doesn't exist.
 */
public final class Gs1 {

  private Gs1() {}

  /** A GTIN-8, -12, -13 or -14 with a correct check digit. */
  public static boolean isGtin(String value) {
    return value != null
        && (value.length() == 8
            || value.length() == 12
            || value.length() == 13
            || value.length() == 14)
        && hasValidCheckDigit(value);
  }

  /** A 13-digit GLN with a correct check digit. */
  public static boolean isGln(String value) {
    return value != null && value.length() == 13 && hasValidCheckDigit(value);
  }

  /** An 18-digit SSCC with a correct check digit. */
  public static boolean isSscc(String value) {
    return value != null && value.length() == 18 && hasValidCheckDigit(value);
  }

  /**
   * The GS1 mod-10 check: from the right, not counting the check digit, digits are weighted 3, 1,
   * 3, 1, ...; the check digit makes the weighted sum a multiple of ten.
   */
  public static boolean hasValidCheckDigit(String digits) {
    if (digits.length() < 2 || !digits.chars().allMatch(Character::isDigit)) {
      return false;
    }
    int sum = 0;
    int weight = 3;
    for (int i = digits.length() - 2; i >= 0; i--) {
      sum += (digits.charAt(i) - '0') * weight;
      weight = 4 - weight;
    }
    int check = (10 - sum % 10) % 10;
    return check == digits.charAt(digits.length() - 1) - '0';
  }
}
