# EDIFACT Bridge

[![CI](https://github.com/Zeralius/edifact-bridge/actions/workflows/ci.yml/badge.svg)](https://github.com/Zeralius/edifact-bridge/actions/workflows/ci.yml)

Suppliers and carriers send EDIFACT. A warehouse system wants JSON over REST. This service sits in
between: it reads and checks the EDIFACT, answers the partner, and delivers to the warehouse, even if
the warehouse is down at that moment.

![The demo in a terminal: a delivery, a resend, an invoice, an invoice that doesn't add up, a warehouse that goes down, a shipment for a carrier, and the metrics](docs/demo.gif)

| Message | Direction | What the bridge does with it |
|---|---|---|
| **DESADV** (despatch advice) | supplier → warehouse | Announces pallets with their labels (SSCC), articles and batches to goods receipt |
| **INVOIC** (invoice) | supplier → warehouse | Calculates it again to the cent. The warehouse takes it only for a delivery it knows |
| **IFTMIN** (transport order) | warehouse → carrier | Writes it, checks it like a partner's message, and keeps it until the carrier has it |
| **CONTRL** (acknowledgement) | bridge → supplier | Accepted, or refused with every place that is wrong |

All of them in version D.96A (CONTRL: D.3), with made-up data only.

```mermaid
flowchart LR
    supplier([Supplier]) -- "DESADV, INVOIC" --> bridge
    bridge -- CONTRL --> supplier
    subgraph bridge[bridge-service]
        check["read, check,<br/>recognise resends"] -- one transaction --> outbox[("interchanges<br/>+ outbox")]
        write["write IFTMIN,<br/>read it back"] --> mailbox[("mailbox<br/>per carrier")]
    end
    outbox -- "JSON, retried until it arrives" --> wms[wms-stub<br/>warehouse system]
    wms -- "shipment is ready" --> write
    mailbox -- IFTMIN --> carrier([Carrier])
```

## For reviewers

| | |
|---|---|
| **What it shows** | A real B2B format, read and written with a proper library. Every problem reported at once, with its position. Transactional outbox, retries, idempotency on both sides. Money in `BigDecimal`. Metrics and structured logs for whoever has to run it |
| **Stack** | Java 25, Spring Boot 4.2, [StAEDI](https://github.com/xlate/staedi) 1.28, PostgreSQL 18, Flyway, `JdbcClient`, Testcontainers, Docker Compose, GitHub Actions |
| **Tests** | 203: 133 in `edifact-core`, 45 in `bridge-service` and 25 in `wms-stub`. The services run against real PostgreSQL databases. CI also starts the real images and runs the demo with an outage |
| **Decisions** | Fifteen short [ADRs](docs/adr/README.md): what the problem was, what was chosen, what it costs |
| **Start reading** | [`Intake`](bridge-service/src/main/java/io/github/zeralius/edibridge/service/Intake.java) (what happens to an interchange) and [`DeliveryRelay`](bridge-service/src/main/java/io/github/zeralius/edibridge/service/DeliveryRelay.java); for the EDIFACT side, [`EdifactReader`](edifact-core/src/main/java/io/github/zeralius/edibridge/edifact/EdifactReader.java), [`InvoiceMapper`](edifact-core/src/main/java/io/github/zeralius/edibridge/invoic/InvoiceMapper.java) and [`TransportInstructionWriter`](edifact-core/src/main/java/io/github/zeralius/edibridge/iftmin/TransportInstructionWriter.java) |

## Run it

You need Java 25 and Docker.

```bash
cp .env.example .env      # and set a password for the local database in it
./mvnw -q package -DskipTests
docker compose up -d --build --wait
java demo/Demo.java --outage
```

The demo sends the [samples](samples/README.md) and shows what arrives, as in the picture above. To
look around yourself:

- Swagger UI: http://localhost:8095/swagger-ui.html, with examples to send
- The warehouse: http://localhost:8096/api/v1/expected-deliveries, `/api/v1/invoices` and
  `/api/v1/shipments`
- Metrics: http://localhost:8095/actuator/prometheus
- Logs: `docker compose logs bridge`, one JSON object per line. Search for an interchange's reference
  and you have its whole story.

The [walkthrough](docs/walkthrough.md) does every step with `curl` and explains the answers and the
checks. Written-down runs, with outages and killed processes: [M2](docs/m2-end-to-end-run.md),
[M3](docs/m3-end-to-end-run.md), [M4](docs/m4-end-to-end-run.md).

## The decisions that matter most

- **The partner's "accepted" and the delivery to the warehouse are one database transaction.** What was
  accepted can't get lost, whatever goes down. ([ADR 0006](docs/adr/0006-outbox-to-the-wms.md))
- **A resend is not a reused reference.** The same file again gets the same answer. Another file under
  the same reference is refused, because dropping it would lose a delivery.
  ([ADR 0007](docs/adr/0007-duplicate-interchanges.md))
- **Every problem at once.** A partner who fixes one error per round trip takes a week to go live.
  ([ADR 0003](docs/adr/0003-collect-all-problems.md))
- **The bridge reads its own output before a carrier does.** A message that fails is never stored.
  ([ADR 0011](docs/adr/0011-iftmin-output.md))
- **Only the warehouse knows its deliveries.** So it decides about an invoice, and while it is down the
  invoice waits. ([ADR 0013](docs/adr/0013-invoice-and-its-delivery.md))
- **Sums exact, products within a cent.** Rounding can't move them further.
  ([ADR 0014](docs/adr/0014-invoice-amounts.md))

## Project layout

```
edifact-core/     plain Java library: reader, writer, DESADV, INVOIC, IFTMIN, CONTRL (no Spring)
bridge-service/   the bridge: REST API, interchange store, outbox and relay, carrier mailboxes
wms-stub/         a stand-in for the warehouse system, with its own database
samples/          made-up EDIFACT files used by tests, docs and the demo
demo/             one Java file that sends the samples and shows what happens
docs/             plan, ADRs, walkthrough, and written-down end-to-end runs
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
- Metrics are there, alert rules and a dashboard are not.
  ([ADR 0015](docs/adr/0015-metrics-and-logs.md) has a first set of rules.)

## How this was built

This project is built with an AI coding agent (Claude Code) as a pair programmer. I set the scope,
the milestones and the decisions that the ADRs record. The agent wrote most of the code, tests and
documentation to that brief, and the commit history shows the steps.

## Licence

MIT, see [LICENSE](LICENSE).
