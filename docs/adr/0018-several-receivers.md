# 0018: Every receiver has deliveries of its own

- **Status:** Accepted
- **Date:** 2026-12-25

## Context

The bridge delivered to one address, the warehouse system. Dock Booking, another project of mine
that plans the trucks at the ramp, wants the despatch advices as well. Until now it could only have them
instead of the warehouse.

Options:

1. One outbox row per document, and the relay sends it to everybody.
2. A small service behind the bridge that hands each document on.
3. One outbox row per document and receiver.

## Decision

Option 3. When an interchange is accepted, the bridge writes one row for each receiver that takes this kind
of document. Every row has its own message id, attempts, next attempt and state.

- **Settings.** `WMS_URL` stays as it is: the warehouse system gets every document. Others are added by name:

  ```
  EDIBRIDGE_RECEIVERS_DOCKBOOKING_URL=http://bridge-gateway:8103
  EDIBRIDGE_RECEIVERS_DOCKBOOKING_DOCUMENTS=DESPATCH_ADVICE
  ```

  Without `DOCUMENTS` a receiver gets everything. With a wrong name or address the bridge doesn't start.
- **One thread per receiver.** A receiver that is slow or gives no answer holds up only its own documents.
- **Order per receiver.** A replacement waits for the original only where the original is still missing.
- **The contract is the same for everybody**: the paths, the JSON, the `Idempotency-Key`, and which answers
  mean "refused" ([ADR 0006](0006-outbox-to-the-wms.md)).

## Why

- With one row for everybody, a receiver that is down would make the bridge send the document to the others
  again and again, or the row would need a list of who has it. That list is what the rows are.
- A service in between would need its own outbox to keep the same promise.

## Consequences

- A receiver gets what comes in after it was added. Nothing is sent to it from before. If the first thing it
  hears about a delivery is a cancellation, it may refuse it, and the document is parked.
- If a receiver is removed or renamed, its waiting documents stay in the database. The bridge logs a warning
  about them at the start, and nothing else happens to them.
- Each receiver holds one database connection while a request is on its way. The pool has ten.
- `GET /api/v1/interchanges/{id}` names the receiver of every delivery, and the two metrics about deliveries
  have a label `receiver`. A dashboard that expects one series now gets one per receiver.
- `POST /api/v1/interchanges/{id}/retries` tries every parked delivery of the interchange again, whoever
  refused it. Deliveries that arrived aren't repeated.
- There is still no login for a receiver. Dock Booking has a small gateway that adds one.
- Two instances with different settings would write rows the other one doesn't deliver. Stop all of them
  before changing the receivers.

## In the code

- [`Receivers`](../../bridge-service/src/main/java/io/github/zeralius/edibridge/service/Receivers.java),
  [`DeliveryRelay`](../../bridge-service/src/main/java/io/github/zeralius/edibridge/service/DeliveryRelay.java)
- [`SeveralReceiversTest`](../../bridge-service/src/test/java/io/github/zeralius/edibridge/service/SeveralReceiversTest.java):
  one receiver that is down, silent or refuses, and a database from before the change.
