# Walkthrough

Every step of the [demo](../demo/Demo.java) by hand, with `curl`. Start the services first, as in the
[README](../README.md#run-it), and run the commands in the repository's root folder.

## A despatch advice

Send it a despatch advice:

```bash
curl -s -X POST localhost:8095/api/v1/interchanges \
  -H 'Content-Type: application/EDIFACT' \
  --data-binary @samples/desadv/two-pallets.edi
```

The answer is `202` with the CONTRL message for the partner (here with line breaks):

```
UNB+UNOC:3+9520000000028:14+9520000000011:14+261215:1704+CTL0000001'
UNH+1+CONTRL:D:3:UN'
UCI+DSP0000123+9520000000011:14+9520000000028:14+7'
UNT+3+1'
UNZ+1+CTL0000001'
```

A moment later the warehouse knows what should be on the pallet when its label is scanned:

```bash
curl -s localhost:8096/api/v1/handling-units/395200000000000012
```

```json
{
  "sscc": "395200000000000012",
  "deliveryNumber": "DES-2026-0815",
  "supplierName": "Musterwerk Lebensmittel GmbH",
  "estimatedDelivery": "2026-12-15",
  "lines": [
    { "lineNumber": 1, "gtin": "9521234000105", "description": "Haferflocken 500 g",
      "quantity": 480, "unit": "PCE", "batchNumber": "B26-117", "bestBefore": "2027-06-30" },
    { "lineNumber": 2, "gtin": "9521234000204", "description": "Dinkelmehl Type 630 1 kg",
      "quantity": 240, "unit": "PCE" }
  ]
}
```

(Shortened.) Things to try next:

- **Send the same file again.** Same answer, with the header `Idempotent-Replayed: true`, and the
  warehouse still has one delivery.
- **Stop the warehouse** (`docker compose stop wms-stub`), send a file with another control reference
  and delivery number, and look at `GET /api/v1/interchanges/{id}` (the `Location` header of the
  answer): the delivery is `PENDING`, with the last error and the time of the next attempt. Start the
  warehouse again and it arrives.
- **Send a broken file**, see below.

[`m2-end-to-end-run.md`](m2-end-to-end-run.md) shows all of this with its results.

## An invoice for that delivery

```bash
curl -s -X POST localhost:8095/api/v1/interchanges \
  -H 'Content-Type: application/EDIFACT' \
  --data-binary @samples/invoic/two-rates.edi
curl -s localhost:8096/api/v1/invoices
```

```json
[ { "number": "INV-2026-0456", "supplierId": "9520000000011", "invoiceDate": "2026-12-16",
    "dueDate": "2027-01-15", "currency": "EUR", "total": 1694.72,
    "deliveryNumbers": ["DES-2026-0815"] } ]
```

Send it to a warehouse that doesn't know the delivery (an empty database), and the warehouse refuses
it: the interchange shows it as `PARKED`, with the reason. Announce the delivery, then
`POST /api/v1/interchanges/{id}/retries`, and it goes through.

With [`samples/invoic/broken-amounts.edi`](../samples/invoic/broken-amounts.edi) the bridge refuses the
invoice itself: "Line 1: 480 x 7.9 per 10 comes to 379.20, but the message says 397.20", and eight
more. [`m4-end-to-end-run.md`](m4-end-to-end-run.md) has the whole run.

## A shipment to a carrier

Tell the warehouse that a shipment is ready:

```bash
curl -s -X POST localhost:8096/api/v1/shipments \
  -H 'Content-Type: application/json' \
  --data-binary @samples/wms/shipment-ready.json
```

It answers `202` and reports the shipment to the bridge. The carrier looks into its mailbox:

```bash
curl -s localhost:8095/api/v1/carriers/9520000000042/messages
```

```json
[ { "controlReference": "IFT0000001", "shipmentNumber": "SHP-2026-0042",
    "createdAt": "2026-12-21T14:30:12.481516Z" } ]
```

It fetches the message, and confirms it once it has it:

```bash
curl -s localhost:8095/api/v1/carriers/9520000000042/messages/IFT0000001 | iconv -f latin1
curl -s -X PUT localhost:8095/api/v1/carriers/9520000000042/messages/IFT0000001/confirmation
```

The message, here with line breaks and shortened (the
[whole one](../samples/iftmin/two-pallets.edi)):

```
UNA:+.? '
UNB+UNOC:3+9520000000028:14+9520000000042:14+261221:1430+IFT0000001++IFTMIN'
UNH+1+IFTMIN:D:96A:UN'
BGM+610+SHP-2026-0042+9'
DTM+200:202612220800:203'                                      pick-up
CNT+7:798.5:KGM'                                               total weight
NAD+CN+9520000000035::9++Demo Handel AG, Filiale Süd+...       where it goes
GID+1+1:201::9+40:CT'                                          one pallet, 40 cartons
MEA+AAE+G+KGM:412.5'
GIN+BJ+395200000000000043'                                     its SSCC
```

`GET localhost:8096/api/v1/shipments` shows what the bridge said to each shipment. Stop the bridge
and report another one, and it waits there. [`m3-end-to-end-run.md`](m3-end-to-end-run.md)
has a run with a broken shipment, a repeated one, and a bridge that is down.

## A broken file

```bash
curl -s -X POST localhost:8095/api/v1/interchanges \
  -H 'Content-Type: application/EDIFACT' \
  --data-binary @samples/desadv/broken-content.edi
```

You get `422` with every problem at once:

```json
{
  "type": "https://github.com/Zeralius/edifact-bridge#problems",
  "title": "Interchange not accepted",
  "status": 422,
  "detail": "The interchange has 9 problems.",
  "problems": [
    { "code": "MISSING_DOCUMENT_NUMBER", "detail": "The despatch advice has no number",
      "messageReference": "1", "segmentTag": "BGM", "segmentPosition": 2 },
    { "code": "INVALID_SSCC",
      "detail": "'395200000000000011' is not a valid SSCC (18 digits with a GS1 check digit)",
      "messageReference": "1", "segmentTag": "GIN", "segmentPosition": 9,
      "elementPosition": 2, "componentPosition": 1 },
    { "code": "LINE_COUNT_MISMATCH", "detail": "CNT says 5 lines, the message has 3",
      "messageReference": "1", "segmentTag": "CNT", "segmentPosition": 20 }
  ]
}
```

(Shortened: the real answer lists all nine, and every problem carries all four position fields.
A position of 0 means "not about one element".)

The answer also has the CONTRL for the partner's EDI system, which points to the same places:
`UCS+9'UCD+12+3:1'` is "segment 9, second data element (the tag counts as 1), first component: invalid
value".

## Without any effect

Two endpoints only check and convert. Nothing is stored or delivered:

- `POST /api/v1/conversions` answers `200` with the JSON the bridge makes of the interchange
  ([example](../bridge-service/src/test/resources/expected/two-pallets.json)), or the same `422`.
- `POST /api/v1/validations` always answers `200`, with `valid` and the problems. It is meant for
  partners who test their messages before going live.

## What gets checked

Three layers, and all three report into one list:

1. **EDIFACT syntax and envelope** (StAEDI): delimiters, UNB/UNZ and UNH/UNT control references and
   counts, characters allowed by the syntax level.
2. **The message structure** (StAEDI with a [schema per message](../edifact-core/src/main/resources/edifact/D96A)):
   segment order and segment groups, mandatory segments and elements, lengths, numeric fields.
3. **Business content** (`DespatchAdviceMapper`, `InvoiceMapper`): GS1 check digits, real calendar
   dates, a quantity and an article ID on every line, the CNT line count. In a despatch advice also
   packing levels that point to a parent that exists, and SSCCs that are unique. In an invoice, that
   the line amounts, the VAT per rate and the totals are what they should be, to the cent.

A shipment from the warehouse gets a check of its own (`ShipmentCheck`): complete addresses, GS1 check
digits, possible weights and counts, and text that fits into the message and its character set. The
IFTMIN made of it then goes through layers 1 and 2, like a message from a partner.

The samples show each kind: [`samples/`](../samples/README.md). All of them are made up. Every GS1
number uses the prefix 952, which GS1 reserves for examples, so none can belong to a real company.
