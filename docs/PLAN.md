# Plan

## Why this project

Logistics companies, 3PL warehouses and freight forwarders still exchange most of their documents as
EDIFACT. Their newer systems speak JSON and REST. Somebody has to sit in between, and that is
everyday work for a Java developer in logistics. This project shows that work on a small scale:
reading a real B2B format correctly, checking it, and turning it into an API a warehouse system can
use.

## Scope

In:

- Inbound **DESADV** (despatch advice, D.96A, EANCOM-style): the supplier announces what is on the
  truck. The warehouse uses it to plan goods receipt and to scan SSCC labels.
- Outbound **IFTMIN** (instruction for transport, D.96A): the warehouse tells a carrier what to pick
  up and where to take it.
- Inbound **INVOIC** (invoice, D.96A): the supplier bills a delivery it announced.
- **CONTRL** acknowledgements, so a partner learns that an interchange was accepted or refused.
- A small **demo WMS stub**: a separate service with its own database that receives the converted
  documents over REST. It stands in for a real warehouse system, so the bridge can be shown end to end.
- Tests at every layer, CI, Docker images and a Compose file.

Out:

- Transport protocols (AS2, SFTP, OFTP2, VANs). The bridge takes and gives files over HTTP. A real
  setup would put an AS2 or SFTP gateway in front.
- X12 and other EDI standards.
- A partner management UI.
- Real company data. Every sample is made up, with GS1 numbers from the example prefix 952.

## Milestones

### M1: DESADV to JSON (done)

- `edifact-core`: read an interchange with StAEDI and a D.96A DESADV schema, map it to a domain model,
  check its content (GS1 check digits, dates, quantities, packing hierarchy, SSCC uniqueness, line
  count), collect every problem with its position.
- `bridge-service`: `POST /api/v1/conversions` (200 with JSON or 422 with problem details) and
  `POST /api/v1/validations` (always 200). OpenAPI docs and Swagger UI.
- Samples: one valid despatch advice, one with content mistakes, one with structure mistakes, one
  unsupported message.
- CI on GitHub Actions.

### M2: delivery to the WMS stub (done)

- `wms-stub`: a Spring Boot service with PostgreSQL. It stores expected deliveries (from DESADV) and
  shows them per SSCC, the way goods receipt would scan them.
- `POST /api/v1/interchanges`: the bridge stores each interchange with its answer and delivers the
  documents of accepted ones to the stub with a transactional outbox, so a WMS that is down does not
  lose a delivery ([ADR 0006](adr/0006-outbox-to-the-wms.md)).
- Duplicates: an interchange is identified by sender and control reference. A partner who sends the
  same file twice gets the same answer, and the WMS sees it once. Other content under a used reference
  is refused ([ADR 0007](adr/0007-duplicate-interchanges.md)).
- CONTRL: the bridge creates an acknowledgement for each interchange: accepted, or refused with the
  errors in EDIFACT terms ([ADR 0008](adr/0008-contrl.md)).
- Integration tests with Testcontainers (PostgreSQL), Docker Compose to run everything. One run with
  valid, broken and duplicate files is written down in [`m2-end-to-end-run.md`](m2-end-to-end-run.md).

### M3: IFTMIN outbound (done)

- The WMS stub takes "shipment ready" (pallets, weights, pick-up and delivery addresses, the carrier)
  and reports it to `POST /api/v1/shipments` at the bridge until it has an answer. A shipment gets one
  message, however often it is reported ([ADR 0010](adr/0010-shipments-from-the-warehouse.md)).
- The bridge checks the shipment, writes an IFTMIN with StAEDI's writer, and validates its own output
  against a D.96A schema before it stores it ([ADR 0011](adr/0011-iftmin-output.md)).
- Carriers list, fetch and confirm their messages over HTTP. Control references come from a database
  sequence ([ADR 0012](adr/0012-carriers-fetch-their-messages.md)).
- Golden-file tests for the generated EDIFACT: delimiters in names, long texts, umlauts, several
  pallets. One run with everything is written down in [`m3-end-to-end-run.md`](m3-end-to-end-run.md).

### M4: INVOIC inbound (done)

- Invoices (header, lines, VAT, totals) are mapped with `BigDecimal` throughout and calculated again:
  line amounts, VAT per rate, totals ([ADR 0014](adr/0014-invoice-amounts.md)).
- They go to the WMS stub through the outbox. The stub takes only invoices for deliveries it knows.
  While it is down an invoice waits, and it never overtakes the despatch advice it is about
  ([ADR 0013](adr/0013-invoice-and-its-delivery.md)).
- Only invoices from suppliers, without credit notes and without allowances on the whole invoice. One
  run with everything is written down in [`m4-end-to-end-run.md`](m4-end-to-end-run.md).

### M5: ready to show (done, except for the images)

- Metrics: interchanges per partner, message type and outcome; what waits for the warehouse and the
  carriers, and for how long; what was parked. JSON logs with the interchange as a field
  ([ADR 0015](adr/0015-metrics-and-logs.md)).
- A [demo](../demo/Demo.java) that sends the samples and shows what arrives. CI runs it against the
  real images, with an outage in the middle. A run is written down in
  [`m5-end-to-end-run.md`](m5-end-to-end-run.md).
- A short README, and a [walkthrough](walkthrough.md) with every step.
- A workflow that publishes both images on GHCR. It only runs by hand, and has not run yet.

Left out: a public demo on a small server, the way OrderFlow has planned it.

### After M5

- Several receivers, each with its own deliveries ([ADR 0018](adr/0018-several-receivers.md)). On 2026-12-25 this
  ran once with the WMS stub and Dock Booking in containers: both up, each of them stopped for a while, the same
  file twice, and a restart of the bridge. Both had every despatch advice, and neither got one again because the
  other was down.

## Message samples

All samples are written by hand for this project. They follow the D.96A message structure and the
usual EANCOM conventions (party IDs as GLN with agency 9, SSCC in GIN+BJ, GTIN in LIN with SRV).
The IFTMIN files are what the bridge has to write, character for character.
No real company, person, article or order is in them. See [`samples/README.md`](../samples/README.md).

## Reference material

- UN/EDIFACT D.96A directory (UNECE). The segment and element definitions used in the schema come
  from it.
- [StAEDI](https://github.com/xlate/staedi) and its EDISchema v4 format.
- GS1 General Specifications for GTIN and SSCC check digits, and the 952 prefix for examples.
