package io.github.zeralius.edibridge.contrl;

import io.github.zeralius.edibridge.edifact.Problem;

/**
 * The CONTRL codes for what is wrong (data element 0085), as far as the bridge uses them. They are
 * much coarser than the bridge's own problem codes: "invalid value" covers a GTIN typo and an
 * impossible date alike. The full story is in the API's answer; this is what a partner's EDI system
 * can read on its own.
 */
enum SyntaxErrorCode {
  INVALID_VALUE("12"),
  MISSING("13"),
  NOT_SUPPORTED_IN_THIS_POSITION("15"),
  TOO_MANY_CONSTITUENTS("16"),
  NO_AGREEMENT("17"),
  UNSPECIFIED("18"),
  DUPLICATE_DETECTED("26"),
  REFERENCES_DO_NOT_MATCH("28"),
  CONTROL_COUNT_DOES_NOT_MATCH("29"),
  TOO_MANY_SEGMENT_REPETITIONS("35"),
  TOO_MANY_GROUP_REPETITIONS("36"),
  INVALID_TYPE_OF_CHARACTER("37"),
  TOO_LONG("39"),
  TOO_SHORT("40");

  private final String code;

  SyntaxErrorCode(String code) {
    this.code = code;
  }

  String code() {
    return code;
  }

  static SyntaxErrorCode of(Problem problem) {
    return switch (problem.code()) {
      // StAEDI's codes
      case "MANDATORY_SEGMENT_MISSING",
          "CONDITIONAL_REQUIRED_SEGMENT_MISSING",
          "REQUIRED_DATA_ELEMENT_MISSING",
          "CONDITIONAL_REQUIRED_DATA_ELEMENT_MISSING" ->
          MISSING;
      case "UNEXPECTED_SEGMENT",
          "UNRECOGNIZED_SEGMENT_ID",
          "SEGMENT_NOT_IN_DEFINED_TRANSACTION_SET",
          "SEGMENT_NOT_IN_PROPER_SEQUENCE" ->
          NOT_SUPPORTED_IN_THIS_POSITION;
      case "TOO_MANY_DATA_ELEMENTS", "TOO_MANY_COMPONENTS" -> TOO_MANY_CONSTITUENTS;
      case "SEGMENT_EXCEEDS_MAXIMUM_USE", "TOO_MANY_REPETITIONS" -> TOO_MANY_SEGMENT_REPETITIONS;
      case "LOOP_OCCURS_OVER_MAXIMUM_TIMES" -> TOO_MANY_GROUP_REPETITIONS;
      case "INVALID_CHARACTER_DATA" -> INVALID_TYPE_OF_CHARACTER;
      case "DATA_ELEMENT_TOO_LONG" -> TOO_LONG;
      case "DATA_ELEMENT_TOO_SHORT" -> TOO_SHORT;
      case "CONTROL_REFERENCE_MISMATCH" -> REFERENCES_DO_NOT_MATCH;
      case "CONTROL_COUNT_DOES_NOT_MATCH_ACTUAL_COUNT" -> CONTROL_COUNT_DOES_NOT_MATCH;
      case "INVALID_CODE_VALUE", "INVALID_DATE", "INVALID_TIME" -> INVALID_VALUE;
      case "INVALID_NUMBER" -> INVALID_TYPE_OF_CHARACTER;
      case "DUPLICATE_VALUE" -> TOO_MANY_SEGMENT_REPETITIONS;
      case "DUPLICATE_VAT_TOTAL" -> TOO_MANY_GROUP_REPETITIONS;
      case "MORE_THAN_ONE_INTERCHANGE" -> UNSPECIFIED; // no code says it; the API answer does
      // the bridge's own codes
      case "NO_TRAILER",
          "NO_LINES",
          "MISSING_AMOUNT",
          "MISSING_CURRENCY",
          "MISSING_DATE",
          "MISSING_DELIVERY_REFERENCE",
          "MISSING_DOCUMENT_NUMBER",
          "MISSING_ITEM_ID",
          "MISSING_PRICE",
          "MISSING_QUANTITY",
          "MISSING_VAT_RATE",
          "MISSING_VAT_TOTAL" ->
          MISSING;
      case "INVALID_GTIN",
          "INVALID_SSCC",
          "DUPLICATE_SSCC",
          "INVALID_AMOUNT",
          "INVALID_CURRENCY",
          "INVALID_PACKAGE_COUNT",
          "INVALID_PRICE",
          "INVALID_PRICE_BASIS",
          "INVALID_QUANTITY",
          "INVALID_VAT_RATE",
          "CURRENCY_MISMATCH",
          "INVOICE_TOTAL_MISMATCH",
          "LINE_AMOUNT_MISMATCH",
          "LINE_COUNT_MISMATCH",
          "LINES_TOTAL_MISMATCH",
          "TAXABLE_AMOUNT_MISMATCH",
          "VAT_AMOUNT_MISMATCH",
          "VAT_TOTAL_MISMATCH",
          "UNKNOWN_PARENT_LEVEL",
          "UNSUPPORTED_ALLOWANCE",
          "UNSUPPORTED_DOCUMENT",
          "UNSUPPORTED_FUNCTION",
          "UNSUPPORTED_PREPAYMENT" ->
          INVALID_VALUE;
      case "UNSUPPORTED_MESSAGE" -> NO_AGREEMENT;
      case Problem.CONTROL_REFERENCE_REUSED -> DUPLICATE_DETECTED;
      default -> UNSPECIFIED;
    };
  }
}
