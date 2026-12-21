# 0016: One interchange per request; numbers without an exponent

- **Status:** Accepted
- **Date:** 2026-12-21

## Context

Two mistakes from the review of the first four milestones have the same cause: the bridge read more
than it expected and didn't notice.

**Two interchanges in one request.** EDIFACT lets a file hold several UNB..UNZ one after the other,
and some gateways send files like that. The bridge kept the header of the last UNB and put the
messages of all of them under it. The answer was "accepted" for a reference the partner never sent on
its own, and the first reference was never answered or stored, so a later resend of it wasn't
recognised ([ADR 0007](0007-duplicate-interchanges.md)). If the last one was a test interchange
(UNB 0035 = 1), everything counted as a test: the partner heard "accepted", and the real delivery
never reached the warehouse.

**Numbers with an exponent.** StAEDI's schema check accepts `1E999999999` in a numeric element, and
Java reads it as a valid number. The first calculation with it filled 512 MB of memory, and a quantity
of `1E999999` reached the warehouse, where it doesn't fit into a NUMERIC column. The warehouse refused
it on every retry, and the documents behind it for the same delivery waited.

## Decision

- **A request holds one interchange.** If there is a second UNB, the whole input is refused with
  `MORE_THAN_ONE_INTERCHANGE`. The problem names every control reference. Nothing is delivered.
- The answer and the CONTRL are about the **first** interchange: its reference, its sender, its test
  flag. UCI can name only one reference, so the CONTRL refuses that one with 18 ("unspecified error").
  The other references appear only in the API's answer. Nothing in the CONTRL could be read as
  "accepted" for any of them.
- A refused interchange doesn't use up its reference (ADR 0007), so the partner can send each one
  again in a request of its own, under the same references.
- **A number is digits, one decimal mark and maybe a minus sign in front.** The reader checks every
  element the schema declares numeric and reports anything else as `INVALID_NUMBER`, with its
  position, in CONTRL as 37 ("invalid type of character"). The mappers parse numbers only through
  `EdifactNumbers`, which refuses the same input, so no arithmetic ever sees an exponent.

## Why

- The API gives one answer per request and stores one interchange per row. Handling several
  interchanges separately would need a list of answers, and the partner's gateway would have to pick
  out its CONTRL. A gateway that sends several interchanges in one file can split them, and refusing
  is the safe mistake: the partner sees an error and nothing goes missing.
- One check in the reader covers every message type, including ones added later. The mappers don't
  have to remember it.

## Consequences

- A partner whose gateway bundles interchanges needs a gateway that splits them before the bridge.
- A file that worked before is refused if it has two interchanges or an exponent in a number. Neither
  ever worked correctly.

## In the code

- [`EdifactReader`](../../edifact-core/src/main/java/io/github/zeralius/edibridge/edifact/EdifactReader.java):
  the second UNB and the numeric elements.
- [`EdifactNumbers`](../../edifact-core/src/main/java/io/github/zeralius/edibridge/edifact/EdifactNumbers.java)
- [`EdifactReaderTest`](../../edifact-core/src/test/java/io/github/zeralius/edibridge/edifact/EdifactReaderTest.java),
  [`ContrlWriterTest`](../../edifact-core/src/test/java/io/github/zeralius/edibridge/contrl/ContrlWriterTest.java)
  and [`InterchangeApiTest`](../../bridge-service/src/test/java/io/github/zeralius/edibridge/service/InterchangeApiTest.java):
  a real interchange followed by a test one, and a quantity of `1E999999`.
