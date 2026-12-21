# 0007: A resend gets the same answer; a reused reference is refused

- **Status:** Accepted
- **Date:** 2026-12-15

## Context

Partners send the same file twice. Their gateway didn't see the answer, someone pressed the button
again, a job was restarted. The warehouse must not get the delivery twice.

EDIFACT has an identifier for this: the interchange control reference (UNB 0020), which a sender uses
only once. In practice it isn't always unique. Counters get reset, test systems are copied to
production, someone edits a file and forgets the reference. If the bridge looked only at the
reference, it would answer "accepted" to a new delivery and silently drop it.

## Decision

An **accepted** interchange is identified by its sender (ID and qualifier) and control reference.

| What comes in under a known reference | Answer |
|---|---|
| The same content | The stored answer again, same body, same CONTRL, with the header `Idempotent-Replayed: true`. Nothing is delivered. |
| Other content | Refused: `CONTROL_REFERENCE_REUSED`, in CONTRL as 26, "duplicate detected". |

- Content is compared by a SHA-256 hash without line breaks. They mean nothing in EDIFACT, and
  gateways add and remove them.
- A **refused** interchange doesn't use up its reference. Partners fix the file and send it again,
  often under the same reference.
- A **test** interchange (UNB 0035 = 1) is checked, stored and acknowledged, but not delivered to the
  WMS. It doesn't use up the reference of the real one either.
- A unique index in PostgreSQL enforces all this, so it also holds when the same file arrives twice at
  the same moment, or at two instances of the bridge.
- A request with more than one interchange is refused as a whole, under the reference of the first
  ([ADR 0016](0016-one-interchange-per-request.md)).

## Why

- The same answer means the partner's system needs no special case for "you already sent this".
- Refusing a reused reference is the safe mistake: the partner sees an error and fixes the counter. The
  other way round, a truck arrives that nobody expects.
- The check runs before the result of the validation counts. A file that was accepted last month gets
  that answer again, even if the checks have become stricter since.

## Consequences

- A partner who sends the same delivery under a new control reference gets it accepted. The WMS
  notices that the delivery number is already known and refuses it (409), and the bridge parks it.
- The bridge has to keep accepted interchanges to recognise them. They are stored as received, which
  also helps when a partner asks what exactly was sent.

## In the code

- [`Intake`](../../bridge-service/src/main/java/io/github/zeralius/edibridge/service/Intake.java)
- [`V1__interchanges_and_outbox.sql`](../../bridge-service/src/main/resources/db/migration/V1__interchanges_and_outbox.sql):
  the partial unique index `uq_interchanges_accepted`.
- [`InterchangeApiTest`](../../bridge-service/src/test/java/io/github/zeralius/edibridge/service/InterchangeApiTest.java):
  a resend, other line breaks, eight requests at once, a reused reference, a fixed file, a test file.
