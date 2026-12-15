# 0008: CONTRL answers every interchange, content errors included

- **Status:** Accepted
- **Date:** 2026-12-15

## Context

A partner's EDI system can't read the bridge's JSON. The EDIFACT way to answer an interchange is the
CONTRL message: accepted, or refused with the places that are wrong.

The standard draws a line here: CONTRL reports syntax errors. Errors in the business content (an
article number with a wrong check digit, a delivery without lines) belong in an application-level
message, usually APERAK. The bridge, however, refuses an interchange for both kinds (ADR 0003).

Options for an interchange with correct syntax and wrong content:

1. CONTRL says "accepted" and a separate APERAK says "refused". Correct by the book. Needs a second
   message type, and every partner has to process it.
2. CONTRL says "accepted", and the content errors are only in the JSON. The partner's system then
   shows a delivery as accepted that the bridge threw away.
3. CONTRL says "refused" and names the places, for both kinds of errors.

## Decision

Option 3: one CONTRL per interchange, which says what the bridge really did with it.

- The message is `CONTRL:D:3:UN`, the version for syntax version 3, written with StAEDI's writer.
- Accepted is one line: `UCI+<reference>+<sender>+<recipient>+7`. Refused is action code 4 with a UCM
  per broken message, a UCS per broken segment and a UCD per broken element.
- The bridge's problem codes map to the standard's error codes (0085): missing is 13, a wrong value
  is 12, a wrong place is 15, and so on.
- Positions follow the standard, which counts differently from the bridge's JSON: the segment tag is
  position 1, so the first data element is 2. A missing segment is reported at the segment before the
  gap.
- The CONTRL comes back in the HTTP answer (`contrl`), and as plain EDIFACT at
  `GET /api/v1/interchanges/{id}/contrl`. The bridge doesn't send it anywhere. That is the job of the
  gateway in front, like all transport (see the [plan](../PLAN.md)).

## Why

- A CONTRL that says "accepted" about a delivery the warehouse never gets would be worse than one
  that is stricter than the book.
- The error codes are general enough for content errors ("invalid value", "missing"), and the
  position leads the partner to the right element either way.

## Consequences

- This deviates from the standard. A partner who takes CONTRL strictly as a syntax check may be
  surprised by a refusal with code 12. If one insists, option 1 is the way, as a setting per partner.
- CONTRL says less than the JSON. Interchange and message have room for one error each, and the codes
  are coarse. `DUPLICATE_SSCC` becomes "12" on the message, without the number.
- There is no CONTRL if there is nobody to address it to (the input isn't EDIFACT, or has no sender or
  reference), and never one for a CONTRL: the standard forbids it, because two systems would
  acknowledge each other for ever.
- The answer always uses syntax version 3, also for a partner who sends version 4.

## In the code

- [`ContrlWriter`](../../edifact-core/src/main/java/io/github/zeralius/edibridge/contrl/ContrlWriter.java),
  [`SyntaxErrorCode`](../../edifact-core/src/main/java/io/github/zeralius/edibridge/contrl/SyntaxErrorCode.java)
- [`ContrlWriterTest`](../../edifact-core/src/test/java/io/github/zeralius/edibridge/contrl/ContrlWriterTest.java):
  reads every CONTRL back with the bridge's own reader and a
  [CONTRL schema](../../edifact-core/src/test/resources/edifact/D3/CONTRL.xml).

## Sources

- The [CONTRL description for syntax version 3](https://www.stylusstudio.com/edifact/30000/CONTRL.htm)
  (no application errors, no CONTRL for a CONTRL) and the
  [error codes 0085](https://www.stylusstudio.com/edifact/40100/0085.htm). That code list is the one
  for syntax version 4; I found no separate list for version 3.
- [UCD in the syntax version 3 directory](https://service.gefeg.com/jwg1/Archive/v3/se/se1.htm)
  ("The segment tag has position number 1").
- [Microsoft's CONTRL reference](https://learn.microsoft.com/en-us/biztalk/core/edifact-contrl-message-as-functional-acknowledgment)
  for the position of a missing segment.
