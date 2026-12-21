# EDIFACT Bridge

A small service that sits between a warehouse system and its trading partners. Partners send
EDIFACT; the warehouse wants JSON. This bridge reads the EDIFACT, checks it properly, answers the
partner with a CONTRL message and delivers clean JSON to the warehouse, even if the warehouse is down
at that moment. In the other direction it takes JSON from the warehouse and writes EDIFACT for the
carrier.

It handles three messages:

- **Despatch advice (DESADV, D.96A), inbound:** a supplier announces a delivery of pallets with SSCC
  labels, articles (GTIN), quantities, batches and best-before dates.
- **Instruction for transport (IFTMIN, D.96A), outbound:** the warehouse tells a carrier which pallets
  to pick up, what they weigh and where they go.
- **Invoice (INVOIC, D.96A), inbound:** the supplier bills a delivery. The bridge calculates the
  invoice again, and the warehouse takes it only for a delivery it knows.

What comes next is in the [plan](docs/PLAN.md).

[![CI](https://github.com/Zeralius/edifact-bridge/actions/workflows/ci.yml/badge.svg)](https://github.com/Zeralius/edifact-bridge/actions/workflows/ci.yml)

## For reviewers: the short version

| | |
|---|---|
| **What it shows** | Reading and writing a real B2B format with a proper library, validation that collects every problem with its exact position, transactional outbox with retries, idempotency on both sides, EDIFACT acknowledgements (CONTRL), output that is checked before it leaves (IFTMIN, golden files), exact money arithmetic (INVOIC), integration tests against a real PostgreSQL |
| **Stack** | Java 25, Spring Boot 4.2, [StAEDI](https://github.com/xlate/staedi) 1.28 for EDIFACT, PostgreSQL 18 with Flyway and `JdbcClient`, Testcontainers, springdoc for the API docs |
| **Tests** | 199: 133 in `edifact-core` (reader, GS1 check digits, DESADV and INVOIC mapping and checks, CONTRL, IFTMIN), 41 in `bridge-service` and 25 in `wms-stub` (API and database, with Testcontainers) |
| **Decisions** | Fourteen [ADRs](docs/adr/README.md) |
| **Start reading** | [`Intake`](bridge-service/src/main/java/io/github/zeralius/edibridge/service/Intake.java) (what happens to an interchange) and [`DeliveryRelay`](bridge-service/src/main/java/io/github/zeralius/edibridge/service/DeliveryRelay.java); for the EDIFACT side, [`EdifactReader`](edifact-core/src/main/java/io/github/zeralius/edibridge/edifact/EdifactReader.java), [`InvoiceMapper`](edifact-core/src/main/java/io/github/zeralius/edibridge/invoic/InvoiceMapper.java) and [`TransportInstructionWriter`](edifact-core/src/main/java/io/github/zeralius/edibridge/iftmin/TransportInstructionWriter.java) |

## How it works

```mermaid
flowchart LR
    partner[Trading partner] -- "EDIFACT (DESADV, INVOIC)" --> intake
    intake -- "CONTRL: accepted or refused" --> partner
    subgraph bridge[bridge-service]
        intake[check, recognise resends] -- one transaction --> db[(interchanges + outbox)]
        db --> relay[relay: retries, keeps the order]
    end
    relay -- "JSON, same key on every attempt" --> wms[wms-stub]
    wms --> wmsdb[(expected deliveries, invoices)]
    scanner[Goods receipt] -- scans an SSCC --> wms
```

And the way out, for a shipment to a customer:

```mermaid
flowchart LR
    dock[Goods issue] -- shipment is ready --> wms[wms-stub]
    wms -- "JSON, until the bridge has answered" --> check
    subgraph bridge[bridge-service]
        check[check, recognise repeats] --> write[write IFTMIN, read it back]
        write -- one transaction --> box[(mailbox per carrier)]
    end
    box -- "EDIFACT (IFTMIN)" --> carrier[Carrier]
    carrier -- confirms --> box
```

## Run it

You need Java 25 and Docker.

```bash
cp .env.example .env      # and set a password for the local database in it
./mvnw -q package -DskipTests
docker compose up -d --build --wait
```

The bridge listens on port 8095 (Swagger UI: http://localhost:8095/swagger-ui.html), the WMS stub on
8096, PostgreSQL on 5434. All of them only on this machine.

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

[`docs/m2-end-to-end-run.md`](docs/m2-end-to-end-run.md) shows all of this with its results.

### An invoice for that delivery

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

With [`samples/invoic/broken-amounts.edi`](samples/invoic/broken-amounts.edi) the bridge refuses the
invoice itself: "Line 1: 480 x 7.9 per 10 comes to 379.20, but the message says 397.20", and eight
more. [`docs/m4-end-to-end-run.md`](docs/m4-end-to-end-run.md) has the whole run.

### A shipment to a carrier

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
[whole one](samples/iftmin/two-pallets.edi)):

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
and report another one, and it waits there. [`docs/m3-end-to-end-run.md`](docs/m3-end-to-end-run.md)
has a run with a broken shipment, a repeated one, and a bridge that is down.

### A broken file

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

### Without any effect

Two endpoints only check and convert. Nothing is stored or delivered:

- `POST /api/v1/conversions` answers `200` with the JSON the bridge makes of the interchange
  ([example](bridge-service/src/test/resources/expected/two-pallets.json)), or the same `422`.
- `POST /api/v1/validations` always answers `200`, with `valid` and the problems. It is meant for
  partners who test their messages before going live.

## What gets checked

Three layers, and all three report into one list:

1. **EDIFACT syntax and envelope** (StAEDI): delimiters, UNB/UNZ and UNH/UNT control references and
   counts, characters allowed by the syntax level.
2. **The message structure** (StAEDI with a [schema per message](edifact-core/src/main/resources/edifact/D96A)):
   segment order and segment groups, mandatory segments and elements, lengths, numeric fields.
3. **Business content** (`DespatchAdviceMapper`, `InvoiceMapper`): GS1 check digits, real calendar
   dates, a quantity and an article ID on every line, the CNT line count. In a despatch advice also
   packing levels that point to a parent that exists, and SSCCs that are unique. In an invoice, that
   the line amounts, the VAT per rate and the totals are what they should be, to the cent.

A shipment from the warehouse gets a check of its own (`ShipmentCheck`): complete addresses, GS1 check
digits, possible weights and counts, and text that fits into the message and its character set. The
IFTMIN made of it then goes through layers 1 and 2, like a message from a partner.

The samples show each kind: [`samples/`](samples/README.md). All of them are made up. Every GS1
number uses the prefix 952, which GS1 reserves for examples, so none can belong to a real company.

## Design decisions

The longer reasoning is in the [ADRs](docs/adr/README.md). In short:

- **StAEDI, not a hand-written parser.** EDIFACT looks simple until you meet release characters,
  UNA, syntax levels and segment groups. StAEDI is a maintained, streaming, schema-driven parser
  with no runtime dependencies. ([ADR 0001](docs/adr/0001-staedi-for-parsing.md))
- **Our own model, not EDIFACT in JSON clothing.** The JSON speaks the warehouse's language
  (`despatchDate`, `bestBefore`, `ssccs`), not `DTM+11` and `C507`. Dates are ISO 8601.
  ([ADR 0002](docs/adr/0002-own-domain-model.md))
- **Collect every problem.** A partner who fixes one error per round trip takes a week to go live.
  The bridge reads as far as it can and reports everything, with positions.
  ([ADR 0003](docs/adr/0003-collect-all-problems.md))
- **One schema per message, only as detailed as needed.** The DESADV schema describes every segment
  group of D.96A, but only the segments the bridge reads are described element by element.
  ([ADR 0004](docs/adr/0004-message-schemas.md))
- **Made-up test data with GS1's example prefix.** ([ADR 0005](docs/adr/0005-made-up-samples.md))
- **An outbox between the bridge and the warehouse.** A partner's "accepted" and the delivery to the
  warehouse are one database transaction. The relay tries for as long as it takes, and parks only what
  the warehouse refuses. ([ADR 0006](docs/adr/0006-outbox-to-the-wms.md))
- **A resend is not a reused reference.** The same file again gets the same answer. Another file under
  the same control reference is refused, because dropping it silently would lose a delivery.
  ([ADR 0007](docs/adr/0007-duplicate-interchanges.md))
- **CONTRL says what really happened.** It refuses an interchange for wrong content too, which is
  stricter than the standard. ([ADR 0008](docs/adr/0008-contrl.md))
- **The WMS stub shares no code with the bridge.** A JSON file is the contract, and the tests of both
  sides check it. ([ADR 0009](docs/adr/0009-wms-stub-and-its-contract.md))
- **One shipment, one message.** The shipment number is the key. A shipment that is reported twice gets
  the message from the first time. ([ADR 0010](docs/adr/0010-shipments-from-the-warehouse.md))
- **The bridge reads its own output before anyone else does.** A message that fails is never stored. A
  character that ISO 8859-1 doesn't have is refused, not replaced.
  ([ADR 0011](docs/adr/0011-iftmin-output.md))
- **Carriers fetch and confirm.** Only the confirmation takes a message off the list, so a broken
  download loses nothing. ([ADR 0012](docs/adr/0012-carriers-fetch-their-messages.md))
- **An invoice waits for the warehouse.** Only the warehouse knows its deliveries. If it is down, the
  invoice waits. If it doesn't know the delivery, the invoice is parked for a person.
  ([ADR 0013](docs/adr/0013-invoice-and-its-delivery.md))
- **Sums exact, products within a cent.** Rounding can move a product by less than a cent and a sum not
  at all. ([ADR 0014](docs/adr/0014-invoice-amounts.md))

## Project layout

```
edifact-core/     plain Java library: reader, writer, DESADV, INVOIC, IFTMIN, CONTRL (no Spring)
bridge-service/   the bridge: REST API, interchange store, outbox and relay, carrier mailboxes
wms-stub/         a stand-in for the warehouse system, with its own database
samples/          made-up EDIFACT files used by tests, docs and curl examples
docs/             plan, ADRs, and written-down end-to-end runs
```

The core has no Spring in it on purpose. It can be used in a batch job, a Kafka consumer or a CLI
just as well, and its tests run in seconds.

## Build and test

```bash
./mvnw verify          # format check (Spotless), all tests, coverage report
./mvnw spotless:apply  # fix formatting
```

The tests of the two services start PostgreSQL in Docker by themselves (Testcontainers), so Docker
has to run. The Compose setup doesn't.

Coverage reports land in `*/target/site/jacoco/index.html`.

## Known limits

- Inbound only DESADV and INVOIC, both D.96A. Other messages are read and their envelope is checked, then reported as
  `UNSUPPORTED_MESSAGE`.
- The size limit (2 MB by default, `edibridge.max-interchange-size`) is checked after the body is read.
  A reverse proxy in front should cap the request size too.
- Problems that are not about one element carry position 0. A later version may leave those fields
  out.
- No authentication, neither at the bridge nor at the WMS stub. Compose binds every port to localhost.
  Put a gateway with a login in front before anyone else can reach it.
- The CONTRL is in the answer to the request. Sending it to the partner over AS2 or SFTP is left to
  the gateway in front, like all transport.
- No credit notes, no allowances or charges on a whole invoice, no prepaid amounts, no invoices from
  carriers. All of them are refused, not ignored.
- A partner whose invoice the warehouse refuses hears nothing from the bridge. There is no APERAK.
- A shipment can't be changed or cancelled once the bridge has taken it.
- The IFTMIN has no place for dangerous goods, temperatures, contacts or terms of payment, and no
  character outside ISO 8859-1. No carrier's system has read one yet.
- Interchanges, delivered documents and messages to carriers are never deleted.
- A delivery or invoice the warehouse refuses shows up in the log and in the API. Nothing alerts anyone yet;
  metrics come with milestone 5.

## How this was built

This project is built with an AI coding agent (Claude Code) as a pair programmer. I set the scope,
the milestones and the decisions that the ADRs record. The agent wrote most of the code, tests and
documentation to that brief, and the commit history shows the steps.

## Licence

MIT, see [LICENSE](LICENSE).
