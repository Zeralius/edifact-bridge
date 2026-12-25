# EDIFACT Bridge

[![CI](https://github.com/Zeralius/edifact-bridge/actions/workflows/ci.yml/badge.svg)](https://github.com/Zeralius/edifact-bridge/actions/workflows/ci.yml)

Suppliers and carriers work with EDIFACT, a warehouse system with JSON over REST. This service
translates between them. It checks what a partner sends, answers with an acknowledgement, and keeps
trying to deliver while the warehouse is down.

![The demo in a terminal: a delivery, a resend, an invoice, an invoice that doesn't add up, a warehouse that goes down, a shipment for a carrier, and the metrics](docs/demo.gif)

| Message | Direction | What the bridge does with it |
|---|---|---|
| DESADV (despatch advice) | supplier to warehouse | Announces pallets with their labels (SSCC), articles and batches to goods receipt |
| INVOIC (invoice) | supplier to warehouse | Calculates it again to the cent. The warehouse takes it only for a delivery it knows |
| IFTMIN (transport order) | warehouse to carrier | Writes it, checks it like a partner's message, and keeps it until the carrier has it |
| CONTRL (acknowledgement) | bridge to supplier | Says "accepted", or "refused" with every place that is wrong |

All of them are in version D.96A (CONTRL: D.3). The data in this repository is made up.

```mermaid
flowchart LR
    supplier([Supplier]) -- "DESADV, INVOIC" --> check
    check -- CONTRL --> supplier
    subgraph bridge[bridge-service]
        check["read, check,<br/>recognise resends"] -- one transaction --> outbox[("interchanges<br/>+ outbox")]
        write["write IFTMIN,<br/>read it back"] --> mailbox[("mailbox<br/>per carrier")]
    end
    outbox -- "JSON, retried until it arrives" --> wms[wms-stub<br/>warehouse system]
    outbox -. "other receivers, if set up" .-> others[for example<br/>Dock Booking]
    wms -- "shipment is ready" --> write
    mailbox -- IFTMIN --> carrier([Carrier])
```

## For reviewers

| | |
|---|---|
| What it shows | A real B2B format, read and written with a library. Every problem is reported at once, with its position. There is a transactional outbox with retries, idempotency on both sides, money in `BigDecimal`, metrics and structured logs |
| Stack | Java 25, Spring Boot 4.2, [StAEDI](https://github.com/xlate/staedi) 1.28, PostgreSQL 18, Flyway, `JdbcClient`, Testcontainers, Docker Compose, GitHub Actions |
| Tests | 319: 164 in `edifact-core`, 130 in `bridge-service` and 25 in `wms-stub`. In 72 of them the bridge crashes after every step of a delivery and has to finish it after the restart. The services run against real PostgreSQL databases. CI also starts the real images and runs the demo with an outage |
| Decisions | Eighteen short [ADRs](docs/adr/README.md), each with the reasons and what the choice costs |
| Start reading | [`Intake`](bridge-service/src/main/java/io/github/zeralius/edibridge/service/Intake.java) (what happens to an interchange) and [`DeliveryRelay`](bridge-service/src/main/java/io/github/zeralius/edibridge/service/DeliveryRelay.java); for the EDIFACT side, [`EdifactReader`](edifact-core/src/main/java/io/github/zeralius/edibridge/edifact/EdifactReader.java), [`InvoiceMapper`](edifact-core/src/main/java/io/github/zeralius/edibridge/invoic/InvoiceMapper.java) and [`TransportInstructionWriter`](edifact-core/src/main/java/io/github/zeralius/edibridge/iftmin/TransportInstructionWriter.java) |

## Run it

You need Java 25 and Docker.

```bash
cp .env.example .env      # and set a password for the local database in it
./mvnw -q package -DskipTests
docker compose up -d --build --wait
java demo/Demo.java --outage
```

The demo sends the [samples](samples/README.md) and shows what arrives, as in the picture above. After
that you can look at:

- Swagger UI: http://localhost:8095/swagger-ui.html, with examples to send
- The warehouse: http://localhost:8096/api/v1/expected-deliveries, `/api/v1/invoices` and
  `/api/v1/shipments`
- Metrics: http://localhost:8095/actuator/prometheus
- Logs: `docker compose logs bridge`, one JSON object per line. An interchange's reference is in
  the field `interchange`.

To deliver to a second system, give it a name and an address in the bridge's environment. The warehouse still
gets everything:

```
EDIBRIDGE_RECEIVERS_DOCKBOOKING_URL=http://dock-booking.example.com
EDIBRIDGE_RECEIVERS_DOCKBOOKING_DOCUMENTS=DESPATCH_ADVICE
```

The [walkthrough](docs/walkthrough.md) does every step with `curl` and explains the answers and the
checks. Written-down runs, with outages and killed processes: [M2](docs/m2-end-to-end-run.md),
[M3](docs/m3-end-to-end-run.md), [M4](docs/m4-end-to-end-run.md), [M5](docs/m5-end-to-end-run.md).

## The decisions that matter most

- The bridge stores the partner's "accepted" and the order to deliver in one database transaction, so
  an accepted document survives an outage or a crash. ([ADR 0006](docs/adr/0006-outbox-to-the-wms.md))
- Other systems can get the documents too, for example only the despatch advices. If one of them is down, the
  others don't notice. ([ADR 0018](docs/adr/0018-several-receivers.md))
- The same file again gets the same answer. Another file under a used reference is refused, because
  dropping it would lose a delivery. ([ADR 0007](docs/adr/0007-duplicate-interchanges.md))
- A partner hears about every problem in a file at once, instead of one per round trip.
  ([ADR 0003](docs/adr/0003-collect-all-problems.md))
- The bridge reads its own IFTMIN back before a carrier can fetch it. A message that fails is never
  stored. ([ADR 0011](docs/adr/0011-iftmin-output.md))
- Only the warehouse knows its deliveries, so it decides whether an invoice fits one. While it is down
  the invoice waits. ([ADR 0013](docs/adr/0013-invoice-and-its-delivery.md))
- The sums on an invoice must be exact, and products less than a cent off, because rounding can't move
  them further. ([ADR 0014](docs/adr/0014-invoice-amounts.md))

## Project layout

```
edifact-core/     plain Java library: reader, writer, DESADV, INVOIC, IFTMIN, CONTRL (no Spring)
bridge-service/   the bridge: REST API, interchange store, outbox and relay, carrier mailboxes
wms-stub/         a stand-in for the warehouse system, with its own database
samples/          made-up EDIFACT files used by tests, docs and the demo
test-libs/        a test library that isn't published yet (ADR 0017)
demo/             one Java file that sends the samples and shows what happens
docs/             plan, ADRs, walkthrough, and written-down end-to-end runs
```

The core has no Spring in it, so a batch job or a Kafka consumer could use it too, and its tests run
in seconds.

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
- The size limit (2 MB by default, `edibridge.max-interchange-size`) is checked only after the whole
  body is in memory, and shipments from the warehouse have no limit. A reverse proxy in front should
  cap the request size.
- Problems that are not about one element carry position 0. A later version may leave those fields
  out.
- No authentication, neither at the bridge nor at the WMS stub. Compose binds every port to localhost.
  Put a gateway with a login in front before anyone else can reach it.
- The CONTRL is in the answer to the request. Sending it to the partner over AS2 or SFTP is left to
  the gateway in front, like all transport.
- No credit notes, no allowances or charges on a whole invoice, no prepaid amounts, no invoices from
  carriers. The bridge refuses all of them.
- A partner whose invoice the warehouse refuses hears nothing from the bridge. There is no APERAK.
- A shipment can't be changed or cancelled once the bridge has taken it.
- A cancelled despatch advice (BGM function 1) without lines is refused with `NO_LINES`.
- Retrying a parked replacement after a newer one was delivered overwrites the newer one in the
  warehouse.
- The containers set no time zone, so the times in the CONTRL and IFTMIN the bridge writes are
  probably UTC.
- A GLN in a shipment is checked with `Character.isDigit`, which also takes digits from other scripts.
  Such a GLN passes the check and then fails in the IFTMIN writer with a 500.
- A request holds one interchange ([ADR 0016](docs/adr/0016-one-interchange-per-request.md)).
- The IFTMIN has no place for dangerous goods, temperatures, contacts or terms of payment, and no
  character outside ISO 8859-1. No carrier's system has read one yet.
- Interchanges, delivered documents and messages to carriers are never deleted.
- There are no alert rules and no dashboard for the metrics.
  [ADR 0015](docs/adr/0015-metrics-and-logs.md) has a first set of rules.

## How this was built

This project is built with an AI coding agent (Claude Code) as a pair programmer. I set the scope,
the milestones and the decisions that the ADRs record. The agent wrote most of the code, tests and
documentation to that brief, and the commit history shows the steps.

## Licence

MIT, see [LICENSE](LICENSE).
