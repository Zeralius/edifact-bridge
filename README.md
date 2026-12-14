# EDIFACT Bridge

A small service that sits between a warehouse system and its trading partners. Partners send
EDIFACT; the warehouse wants JSON. This bridge reads the EDIFACT, checks it properly and turns it
into clean JSON, or tells the partner exactly what is wrong.

The first milestone handles the **despatch advice (DESADV, D.96A)**: a supplier announces a delivery
of pallets with SSCC labels, articles (GTIN), quantities, batches and best-before dates. Shipping
instructions (IFTMIN) and invoices (INVOIC) follow. See the [plan](docs/PLAN.md).

[![CI](https://github.com/Zeralius/edifact-bridge/actions/workflows/ci.yml/badge.svg)](https://github.com/Zeralius/edifact-bridge/actions/workflows/ci.yml)

## For reviewers: the short version

| | |
|---|---|
| **What it shows** | Parsing a real B2B format with a proper library, a clean domain model, validation that collects every problem with its exact position, RFC 9457 problem responses, golden-file tests |
| **Stack** | Java 25, Spring Boot 4.2, [StAEDI](https://github.com/xlate/staedi) 1.28 for EDIFACT, springdoc for the API docs, JUnit 5 and AssertJ |
| **Tests** | 47: 36 in `edifact-core` (reader, GS1 check digits, DESADV mapping and checks), 11 API tests in `bridge-service` |
| **Decisions** | Five [ADRs](docs/adr/README.md) |
| **Start reading** | [`InboundConverter`](edifact-core/src/main/java/io/github/zeralius/edibridge/InboundConverter.java), then [`EdifactReader`](edifact-core/src/main/java/io/github/zeralius/edibridge/edifact/EdifactReader.java) and [`DespatchAdviceMapper`](edifact-core/src/main/java/io/github/zeralius/edibridge/desadv/DespatchAdviceMapper.java) |

## Run it

You need Java 25. Docker is not needed for this milestone.

```bash
./mvnw -q package -DskipTests
java -jar bridge-service/target/bridge-service-0.1.0-SNAPSHOT.jar
```

The service listens on port 8095. Swagger UI is at http://localhost:8095/swagger-ui.html, with a
ready-made example in "Try it out".

Send it a despatch advice:

```bash
curl -s -X POST localhost:8095/api/v1/conversions \
  -H 'Content-Type: application/EDIFACT' \
  --data-binary @samples/desadv/two-pallets.edi
```

You get the envelope and the despatch advice as JSON (shortened):

```json
{
  "interchange": {
    "controlReference": "DSP0000123",
    "syntax": "UNOC:3",
    "sender": { "id": "9520000000011", "qualifier": "14" },
    "preparedAt": "2026-12-14T09:15:00",
    "messageCount": 1
  },
  "despatchAdvices": [{
    "number": "DES-2026-0815",
    "function": "ORIGINAL",
    "despatchDate": "2026-12-14T08:00",
    "estimatedDelivery": "2026-12-15",
    "orderNumbers": ["PO-77812"],
    "packingLevels": [
      { "id": "1", "parentId": "", "packages": [{ "count": 2, "typeCode": "201", "ssccs": [] }] },
      { "id": "2", "parentId": "1",
        "packages": [{ "count": 1, "typeCode": "201", "ssccs": ["395200000000000012"] }],
        "lines": [{ "lineNumber": 1, "gtin": "9521234000105", "batchNumber": "B26-117",
                    "description": "Haferflocken 500 g", "quantity": 480, "unit": "PCE",
                    "bestBefore": "2027-06-30", "orderNumber": "PO-77812" }] }
    ]
  }]
}
```

The full response is in [`two-pallets.json`](bridge-service/src/test/resources/expected/two-pallets.json),
which is also the golden file the API test compares against.

Send it one with mistakes, and you get `422` with every problem at once:

```bash
curl -s -X POST localhost:8095/api/v1/conversions \
  -H 'Content-Type: application/EDIFACT' \
  --data-binary @samples/desadv/broken-content.edi
```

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

`POST /api/v1/validations` does the same checks and always answers `200` with `valid` and the
problems. It is meant for partners who test their messages before going live.

## What gets checked

Three layers, and all three report into one list:

1. **EDIFACT syntax and envelope** (StAEDI): delimiters, UNB/UNZ and UNH/UNT control references and
   counts, characters allowed by the syntax level.
2. **The message structure** (StAEDI with the [D.96A DESADV schema](edifact-core/src/main/resources/edifact/D96A/DESADV.xml)):
   segment order and segment groups, mandatory segments and elements, lengths, numeric fields.
3. **Business content** (`DespatchAdviceMapper`): GS1 check digits on GTINs and SSCCs, real calendar
   dates, quantities on every line, an article ID on every line, packing levels that point to a
   parent that exists, SSCCs that are unique, and the CNT line count.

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

## Project layout

```
edifact-core/     plain Java library: reader, model, DESADV mapping and checks (no Spring)
bridge-service/   Spring Boot REST API around the core
samples/          made-up EDIFACT files used by tests, docs and curl examples
docs/             plan and ADRs
```

The core has no Spring in it on purpose. It can be used in a batch job, a Kafka consumer or a CLI
just as well, and its tests run in a second.

## Build and test

```bash
./mvnw verify          # format check (Spotless), all tests, coverage report
./mvnw spotless:apply  # fix formatting
```

Coverage reports land in `*/target/site/jacoco/index.html`.

## Known limits

- Only DESADV D.96A so far. Other messages are read and their envelope is checked, then reported as
  `UNSUPPORTED_MESSAGE`.
- The size limit (2 MB by default, `bridge.max-interchange-size`) is checked after the body is read.
  A reverse proxy in front should cap the request size too.
- Problems that are not about one element carry position 0. A later version may leave those fields
  out.
- No CONTRL acknowledgement yet, no persistence and no authentication. Those come with milestone 2.

## How this was built

This project is built with an AI coding agent (Claude Code) as a pair programmer. I set the scope,
the milestones and the decisions that the ADRs record. The agent wrote most of the code, tests and
documentation to that brief, and the commit history shows the steps.

## Licence

MIT, see [LICENSE](LICENSE).
