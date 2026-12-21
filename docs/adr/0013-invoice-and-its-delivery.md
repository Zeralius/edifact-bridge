# 0013: The warehouse decides whether it knows the delivery, and an invoice waits for that answer

- **Status:** Accepted
- **Date:** 2026-12-21

## Context

An invoice must not be paid unless the goods it bills were announced. Only the WMS knows its
deliveries. The bridge has passed the despatch advices on, but it can't know which of them the
warehouse refused, or what was entered there by hand.

The WMS can be down when an invoice comes in. The partner's request waits for an answer meanwhile.

Options:

1. Ask the WMS during the request. If it is down, refuse the invoice or answer 503.
2. Ask during the request. If the WMS is down, accept the invoice unchecked.
3. Check the delivery against the bridge's own stored despatch advices.
4. Accept the invoice if it is right in itself, deliver it like a despatch advice, and let the WMS
   refuse it if it doesn't know the delivery.

## Decision

Option 4.

- **The partner's answer covers what the bridge can know**: syntax, structure, and whether the
  invoice adds up ([ADR 0014](0014-invoice-amounts.md)). It doesn't say that the delivery is known.
- **The WMS makes the check** when the invoice reaches it, in the transaction that stores it. A
  delivery that is unknown, cancelled or another supplier's means 409.
- **WMS down:** the invoice waits in the outbox and is tried again until the WMS answers
  ([ADR 0006](0006-outbox-to-the-wms.md)). It is neither refused nor passed on unchecked.
- **Delivery unknown:** the invoice is parked with the WMS's reason. Someone looks at it, and
  `POST /api/v1/interchanges/{id}/retries` sends it again once the delivery is there.
- **An invoice waits for its despatch advices.** After an outage both are in the outbox, and an
  invoice that overtakes its advice would be refused for no reason. An invoice can bill several
  deliveries, so a row now has several ordering keys, and waits for any earlier pending row that
  shares one.

## Why

- Option 1 makes a WMS outage the partner's problem, which ADR 0006 was written to avoid. Refusing
  would even be wrong: the invoice may be fine.
- Option 2 drops the check exactly when nobody is looking.
- Option 3 has two sources of truth, and the wrong one decides.
- Option 4 needs no new mechanism. Retries, parking and the endpoint for another try were there.

## Consequences

- **A partner can get "accepted" for an invoice that the warehouse then refuses.** The CONTRL can't be
  taken back. The EDIFACT way to tell them later is an APERAK message, which the bridge doesn't send.
  Until then a person has to call the supplier. That is acceptable for a few invoices a day, not for
  hundreds.
- An invoice that arrives before its despatch advice was even sent is parked, although waiting a day
  would solve it. The bridge doesn't try again by itself, because it can't tell "not yet" from
  "never".
- The order is kept per sender. If the invoice comes from another sender id than the despatch advice
  (a head office, say), it doesn't wait, and may have to be tried again by hand.
- An advice that is parked no longer holds its invoice back. The WMS then refuses the invoice too,
  and both need a person.
- The WMS checks that the delivery exists. It doesn't compare quantities or prices with what was
  announced or ordered.
- Invoices for transport (from a carrier) are about shipments, not deliveries. They are refused with
  `MISSING_DELIVERY_REFERENCE`.

## In the code

- [`Intake`](../../bridge-service/src/main/java/io/github/zeralius/edibridge/service/Intake.java)
  sets the ordering keys, [`Outbox`](../../bridge-service/src/main/java/io/github/zeralius/edibridge/service/Outbox.java)
  waits for them,
  [`V3__invoices.sql`](../../bridge-service/src/main/resources/db/migration/V3__invoices.sql)
- [`InvoiceStore`](../../wms-stub/src/main/java/io/github/zeralius/edibridge/wms/InvoiceStore.java)
  in the WMS stub makes the check.
- `InterchangeApiTest`: a WMS that is down, an unknown delivery, an invoice that has to wait for the
  second of two deliveries. `InvoiceApiTest`: what the stub refuses.
