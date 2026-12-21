# 0010: The warehouse reports shipments itself, and the shipment number is the key

- **Status:** Accepted
- **Date:** 2026-12-21

## Context

When a shipment stands at the dock, the carrier must get exactly one instruction for transport. The
warehouse system (here the WMS stub) knows about the shipment, the bridge writes the message. Either
one can be down, answers get lost, and people press buttons twice.

Options for the way from the warehouse to the bridge:

1. The bridge asks the warehouse every few seconds for new shipments.
2. A message broker between them.
3. The warehouse calls the bridge, and keeps a list of what the bridge doesn't know yet.

## Decision

Option 3, the mirror image of [ADR 0006](0006-outbox-to-the-wms.md).

- **The stub stores the shipment as `PENDING`,** and a relay sends it to `POST /api/v1/shipments` at
  the bridge until it gets an answer: after 2 s, 4 s, 8 s, up to every 5 minutes, without a last
  attempt. A shipment causes one message, so its row is its own outbox entry. A second table would
  hold the same rows.
- **The bridge answers 201 only when the message is written, checked and stored,** in one transaction.
- **The shipment number identifies a shipment.** There is no `Idempotency-Key` as there is towards the
  warehouse.

| What comes in under a number that has a message | Answer |
|---|---|
| The same shipment | The first answer again, with the same control reference and `Idempotent-Replayed: true` |
| Anything else | 422 with `SHIPMENT_NUMBER_REUSED` |

- A **refused** shipment doesn't use up its number. The stub shows the reasons, and takes the
  corrected shipment under the same number.
- **400, 409, 413 and 422 are about the shipment** and end the attempts. Everything else is tried
  again, a 500 too.

## Why

- With an extra key there would be two identities that can disagree. A key says "this is the same
  request". The number says "this is the same shipment", which is what must not be sent twice, and it
  covers the second press of a button as well as the lost answer.
- "The same" compares the shipment as the bridge understood it, not the bytes. Order of fields,
  spaces and `412.50` instead of `412.5` make no difference.
- Refusing other content under a used number is the safe mistake. The carrier may have fetched the
  first message already, and a second one could bring a second truck.

## Consequences

- A shipment can't be changed or cancelled after the bridge took it. IFTMIN has message functions for
  both (BGM 1225). They need a rule for what happens when the truck is already on its way, and are
  left for later.
- The number must be unique across everything that reports to one bridge. A second warehouse system
  would need its own identity in the key.
- The checks don't look at today's date. A shipment that waited until the bridge was back has a
  pick-up date in the past, and goes out all the same.
- The relay exists twice, once in each service. They share no code on purpose
  ([ADR 0009](0009-wms-stub-and-its-contract.md)). The contract is
  [`shipment-ready.json`](../../samples/wms/shipment-ready.json), checked by the tests of both.

## In the code

- [`ShipmentStore`](../../wms-stub/src/main/java/io/github/zeralius/edibridge/wms/ShipmentStore.java),
  [`ShipmentRelay`](../../wms-stub/src/main/java/io/github/zeralius/edibridge/wms/ShipmentRelay.java)
  and [`BridgeClient`](../../wms-stub/src/main/java/io/github/zeralius/edibridge/wms/BridgeClient.java)
  in the stub, with their
  [test](../../wms-stub/src/test/java/io/github/zeralius/edibridge/wms/ShipmentApiTest.java)
- [`ShipmentIntake`](../../bridge-service/src/main/java/io/github/zeralius/edibridge/service/ShipmentIntake.java)
  in the bridge, with its
  [test](../../bridge-service/src/test/java/io/github/zeralius/edibridge/service/ShipmentApiTest.java):
  a repeat, other spelling, eight reports at once, other content under a used number.
