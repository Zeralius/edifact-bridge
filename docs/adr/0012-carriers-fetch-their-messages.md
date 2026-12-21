# 0012: Carriers fetch their messages over HTTP and confirm them

- **Status:** Accepted
- **Date:** 2026-12-21

## Context

The message for the carrier is written and stored. Now it has to get there. Carriers take EDIFACT over
AS2, SFTP or a VAN, and the [plan](../PLAN.md) leaves all of these out: the bridge gives files over
HTTP, and a gateway does the rest.

Options:

1. The bridge pushes each message to a URL per carrier, with retries.
2. The bridge keeps the messages, and the carrier's side fetches them.

## Decision

Option 2: a mailbox per carrier, identified by the carrier's GLN.

| Request | What it does |
|---|---|
| `GET /api/v1/carriers/{gln}/messages` | Lists what is waiting: the oldest 100 messages that are not confirmed |
| `GET /api/v1/carriers/{gln}/messages/{reference}` | One message as a file, exactly the bytes that were checked |
| `PUT /api/v1/carriers/{gln}/messages/{reference}/confirmation` | "I have it." The message leaves the list |

Control references come from a PostgreSQL sequence (`IFT0000001`, `IFT0000002`, ...). The
reference, the message and the shipment are stored in one row and one transaction.

## Why

- A push needs an address, a login and retries per carrier, which amounts to a home-made transport
  protocol. SFTP works like a mailbox anyway: a file lies there until somebody takes it.
- Fetching alone doesn't confirm a message. If it did, a download that breaks off would lose the message, and nobody
  would notice until no truck comes. With a separate step the worst case is a message fetched twice,
  and it has the same control reference both times.
- A sequence never gives a number twice, even after a restart or a rollback. A counter in a
  table would be free of gaps, but it makes every shipment wait for the one before it. Gaps are
  harmless, because EDIFACT only wants the reference to be unique.
- A repeated shipment is answered from the stored row, so it can't get a second reference.

## Consequences

- Somebody has to fetch. If the gateway stops, messages pile up and the bridge doesn't notice. A
  metric for the age of the oldest waiting message belongs in milestone 5.
- There is no login. Whoever reaches the bridge can read every carrier's messages. Compose binds the
  port to localhost, and the GLN is in the path so that a gateway can allow each carrier its own.
- The confirmation only says that the carrier has the message. A carrier's CONTRL would say more, but the bridge
  doesn't read CONTRL yet.
- The sequence lives in the database. Whoever restores an old backup has to set it forward, or
  references repeat.
- Messages are never deleted, like everything else in the bridge.

## In the code

- [`CarrierController`](../../bridge-service/src/main/java/io/github/zeralius/edibridge/service/CarrierController.java),
  [`CarrierMessageStore`](../../bridge-service/src/main/java/io/github/zeralius/edibridge/service/CarrierMessageStore.java),
  [`V2__carrier_messages.sql`](../../bridge-service/src/main/resources/db/migration/V2__carrier_messages.sql)
- [`ShipmentApiTest`](../../bridge-service/src/test/java/io/github/zeralius/edibridge/service/ShipmentApiTest.java):
  the mailbox, another carrier's messages, and references after a failure.
