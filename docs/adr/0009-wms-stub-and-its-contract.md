# 0009: The WMS stub is its own service; a JSON file is the contract

- **Status:** Accepted
- **Date:** 2026-12-15

## Context

The bridge needs a warehouse system to deliver to. A real one isn't available, and a mock inside the
bridge would prove little: it would share the bridge's classes and its database, and never be down.

## Decision

- `wms-stub` is a separate Spring Boot service with its own database. It does what goods receipt
  needs: store expected deliveries, and say what should be on a pallet when its SSCC is scanned.
- It **shares no code** with the bridge. It has its own records, which name only the fields it uses.
  Unknown fields are ignored.
- The contract is a file, [`samples/wms/delivery-notice.json`](../../samples/wms/delivery-notice.json).
  The bridge's test checks that it sends exactly this; the stub's tests feed on it.
- The stub behaves like a real receiver. It processes each `Idempotency-Key` once, refuses a delivery
  number it already knows unless the advice is a replacement, and refuses to cancel what it doesn't
  know.

## Why

- A shared module would make the two compile together and hide a breaking change until a real
  warehouse system, which has no such module, gets the JSON.
- One file is the smallest thing that keeps both sides honest. A contract testing tool (Pact, Spring
  Cloud Contract) does the same for many services and teams; here there are two services in one
  repository.

## Consequences

- A few records exist twice. That is the point.
- No automated test starts both services together. The Compose setup does, and
  [`m2-end-to-end-run.md`](../m2-end-to-end-run.md) has the results of one run. A demo script that
  repeats it is planned for milestone 5.
- The stub is for demonstration: no login, the latest 100 deliveries, no goods receipt booking.

## In the code

- [`DeliveryController`](../../wms-stub/src/main/java/io/github/zeralius/edibridge/wms/DeliveryController.java),
  [`DeliveryStore`](../../wms-stub/src/main/java/io/github/zeralius/edibridge/wms/DeliveryStore.java),
  [`DeliveryNotice`](../../wms-stub/src/main/java/io/github/zeralius/edibridge/wms/DeliveryNotice.java)
- [`DeliveryApiTest`](../../wms-stub/src/test/java/io/github/zeralius/edibridge/wms/DeliveryApiTest.java)
  and `InterchangeApiTest.acknowledgesAndDeliversADespatchAdvice`: both sides of the contract.
