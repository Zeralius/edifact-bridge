# 0003: Collect every problem; refuse the whole interchange

- **Status:** Accepted
- **Date:** 2026-12-14

## Context

Onboarding a new EDI partner is a loop: they send a test file, you tell them what is wrong, they fix
it, they send again. Each round can take a day, because the partner's EDI person has other work.

If the bridge stops at the first error, a file with six problems takes six rounds. A parser that
throws an exception on the first bad segment behaves that way by default.

The other question is what to do with an interchange that is partly good: say two despatch advices,
one fine and one broken.

## Decision

- Reading never stops at the first problem. StAEDI keeps going after validation errors, the mapper
  checks everything it can, and all problems go into one list. Only input that isn't EDIFACT at all
  ends the read early.
- Every problem says where it is: message reference, segment tag, segment position within the
  message, element and component position. Its `detail` is a sentence a person can act on
  ("CNT says 5 lines, the message has 3").
- `POST /conversions` refuses the interchange as a whole if there is any problem: `422` with an
  RFC 9457 problem body (`application/problem+json`) that lists all of them. No documents are
  returned.
- `POST /validations` runs the same checks and always answers `200`, for partners testing their files.

## Why

- One round trip shows the partner everything. That is the main thing an EDI team wants from a
  validator.
- Positions in the partner's own terms (segment 9, element 2, component 1) let them find the spot
  in their mapping tool.
- All or nothing keeps the WMS simple: it never sees half an interchange, and the partner resends the
  whole file after a fix. This is also how EDIFACT acknowledges: CONTRL accepts or refuses at
  interchange level.
- Problem details are a standard. Spring Boot produces them, and clients know the format.

## Consequences

- Some problems cause others: a missing segment can make a later one unexpected. The list can be
  longer than the number of real mistakes. Partners are used to that from other validators.
- A partly good interchange is refused completely. If a partner ever needs partial acceptance, it
  would be a per-message decision in a later milestone, with CONTRL at message level.
- Problems not tied to one element (a duplicate SSCC, a wrong line count) carry position 0 in the
  fields that don't apply.

## In the code

- [`Problem`](../../edifact-core/src/main/java/io/github/zeralius/edibridge/edifact/Problem.java):
  code, detail, position.
- [`InboundConverter`](../../edifact-core/src/main/java/io/github/zeralius/edibridge/InboundConverter.java):
  reader problems plus mapper problems in one list.
- [`ConversionController`](../../bridge-service/src/main/java/io/github/zeralius/edibridge/service/ConversionController.java):
  422 with the problem detail.
- [`DespatchAdviceMapperTest`](../../edifact-core/src/test/java/io/github/zeralius/edibridge/desadv/DespatchAdviceMapperTest.java)
  and `ConversionApiTest`: the broken samples must report every planted mistake, no more, no fewer.
