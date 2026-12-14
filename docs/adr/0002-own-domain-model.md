# 0002: The API speaks the warehouse's language

- **Status:** Accepted
- **Date:** 2026-12-14

## Context

A converter can turn EDIFACT into JSON in two ways:

1. **Generic:** segments and elements become JSON objects and arrays. `DTM+11:202612140800:203`
   becomes `{"tag": "DTM", "elements": [["11", "202612140800", "203"]]}`. It works for every message
   with no extra code.
2. **Mapped:** each message gets a model in the receiver's terms. The same segment becomes
   `"despatchDate": "2026-12-14T08:00"`.

With the generic way the warehouse system still has to know EDIFACT: which qualifier means despatch
date, which format code means what, that a GIN with qualifier BJ holds an SSCC. That knowledge would
end up spread over every system that reads the JSON.

## Decision

Each supported message gets its own model, written as Java records, and a mapper from the EDIFACT tree
to that model. The JSON is the model:

- Names describe the business, not the segment: `despatchDate`, `bestBefore`, `ssccs`, `orderNumber`.
- Code lists become enums where the bridge acts on them: message function `9` becomes `ORIGINAL`,
  party qualifier `SU` becomes `SUPPLIER` (the original code is kept next to it, as `roleCode`).
- Dates and times become ISO 8601 (`2026-12-15`, `2026-12-14T08:00`), whatever EDIFACT format code
  they came in.
- Quantities are `BigDecimal`. A comma as the decimal mark, which EDIFACT allows, is accepted.
- The packing hierarchy (CPS levels and their parents) is kept as a list of levels with `parentId`,
  the way the message has it. The warehouse can build its own tree.

The generic tree (`Message`, `SegmentGroup`, `Segment`) still exists inside the core, for the mapper
to read from.

## Why

- The warehouse system gets data it can use directly and never has to parse EDIFACT codes.
- The mapping is the place where partner quirks are handled. One place to change, one place to test.
- Records keep the model short and immutable, and Jackson serializes them without annotations.

## Consequences

- Every new message type needs a model and a mapper. That is the real work in milestones 3 and 4.
- Fields the bridge doesn't map are not in the JSON. If the WMS needs one later, the model grows.
- Optional text fields are `""` when absent, not `null`. That keeps the Java code free of null checks;
  the JSON is a little noisier. This can change before a first release.

## In the code

- [`DespatchAdvice`](../../edifact-core/src/main/java/io/github/zeralius/edibridge/desadv/DespatchAdvice.java):
  the model.
- [`DespatchAdviceMapper`](../../edifact-core/src/main/java/io/github/zeralius/edibridge/desadv/DespatchAdviceMapper.java):
  the mapping and the content checks.
- [`EdifactDates`](../../edifact-core/src/main/java/io/github/zeralius/edibridge/edifact/EdifactDates.java):
  format codes 102 and 203 to ISO.
- The golden file [`two-pallets.json`](../../bridge-service/src/test/resources/expected/two-pallets.json)
  pins the JSON down: any change to it shows up in review.
