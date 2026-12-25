# 0006: Deliveries go to the WMS through an outbox in PostgreSQL

- **Status:** Accepted, extended by [0018](0018-several-receivers.md)
- **Date:** 2026-12-15

## Context

When the bridge accepts an interchange, two things must happen: the partner gets "accepted", and the
warehouse system (WMS) gets the delivery. The WMS can be down, slow, or restarting at that moment.

If the bridge calls the WMS while the partner waits, a WMS outage becomes the partner's problem. If it
answers first and calls the WMS afterwards from memory, a crash in between loses a delivery the
partner was told is fine. Nobody notices until a truck arrives that the warehouse doesn't expect.

Options:

1. Call the WMS inside the request and refuse the interchange if it fails.
2. A message broker between the bridge and the WMS.
3. A transactional outbox: write the delivery into the bridge's own database in the same transaction
   as the interchange, and let a relay deliver it.

## Decision

Option 3. `outbox_deliveries` has one row per despatch advice. A relay in the bridge polls it every
500 ms and delivers one row per transaction.

- **Retry, without a last attempt.** No connection, a timeout or any status that isn't about the
  document means: try again after 2 s, 4 s, 8 s, up to every 5 minutes. The bridge never gives up.
- **Park what the WMS refuses.** 400, 409, 413 and 422 are about the document itself, so the same
  document would be refused again. The row is parked with the reason and logged as an error. After
  someone has fixed the cause, `POST /api/v1/interchanges/{id}/retries` tries it again.
- **Order per document, not for everything.** A replacement or cancellation waits until the earlier
  advice with the same sender and number is delivered. Other documents pass it.
- **At least once.** If the bridge dies after the WMS said yes, the row is delivered again. Every
  attempt carries the same `Idempotency-Key`, and the WMS ignores one it has already processed.

## Why

- The bridge needs a database anyway, to recognise duplicates (ADR 0007). The outbox adds one table,
  and no system that someone has to run.
- A broker (OrderFlow, my other project, uses Kafka) pays off with several consumers or high volume.
  Here there is one receiver, and it speaks REST.
- A 401 or 404 is retried on purpose. It means a wrong password or address, which an operator fixes
  in the configuration. Parking every delivery because of it would create work for nothing.
- Retrying a parked delivery needs its own endpoint. The partner can't help by sending the file
  again: the bridge would recognise it as a duplicate.

## Consequences

- The WMS learns of a delivery up to half a second after the partner's answer.
- The relay holds a database transaction open during the HTTP call, for 13 seconds at most (3 to
  connect, 10 to read). With one relay thread per instance that is one connection.
- Deliveries go out one at a time. A warehouse gets few
  despatch advices per minute, so that is enough. More instances of the bridge share
  the work (`FOR UPDATE SKIP LOCKED`).
- Nobody is told about a parked delivery except through the log and the API. Metrics come with
  milestone 5.
- Delivered rows and interchanges are never deleted. A real system needs a retention rule, which must
  be longer than the time in which partners resend files.

## In the code

- [`Outbox`](../../bridge-service/src/main/java/io/github/zeralius/edibridge/service/Outbox.java),
  [`DeliveryRelay`](../../bridge-service/src/main/java/io/github/zeralius/edibridge/service/DeliveryRelay.java),
  [`ReceiverClient`](../../bridge-service/src/main/java/io/github/zeralius/edibridge/service/ReceiverClient.java)
- [`InterchangeApiTest`](../../bridge-service/src/test/java/io/github/zeralius/edibridge/service/InterchangeApiTest.java):
  a WMS that is down, one whose answer gets lost, one that refuses; a replacement that has to wait.
