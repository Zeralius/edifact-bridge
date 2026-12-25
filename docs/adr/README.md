# Architecture decision records

Short records of the decisions that shape the EDIFACT Bridge: what the problem was, what was chosen,
what was given up. Each one points at the code that carries it out, so you can check the claim.

The format is a light version of
[Michael Nygard's ADR template](https://cognitect.com/blog/2011/11/15/documenting-architecture-decisions).

| # | Decision | Status |
|---|---|---|
| [0001](0001-staedi-for-parsing.md) | StAEDI parses and validates EDIFACT; no hand-written parser | Accepted |
| [0002](0002-own-domain-model.md) | The API speaks the warehouse's language, not EDIFACT's | Accepted |
| [0003](0003-collect-all-problems.md) | Collect every problem with its position; refuse the whole interchange | Accepted |
| [0004](0004-message-schemas.md) | One hand-written schema per message, detailed only where the bridge reads | Accepted |
| [0005](0005-made-up-samples.md) | Test data is made up, with GS1's example prefix 952 | Accepted |
| [0006](0006-outbox-to-the-wms.md) | Deliveries go to the WMS through a transactional outbox in PostgreSQL | Accepted |
| [0007](0007-duplicate-interchanges.md) | A resend gets the same answer; a reused control reference is refused | Accepted |
| [0008](0008-contrl.md) | CONTRL answers every interchange, content errors included | Accepted |
| [0009](0009-wms-stub-and-its-contract.md) | The WMS stub is its own service; a JSON file is the contract | Accepted |
| [0010](0010-shipments-from-the-warehouse.md) | The warehouse reports shipments itself, and the shipment number is the key | Accepted |
| [0011](0011-iftmin-output.md) | The bridge checks its own IFTMIN like a partner's, and refuses what it can't write | Accepted |
| [0012](0012-carriers-fetch-their-messages.md) | Carriers fetch their messages over HTTP and confirm them | Accepted |
| [0013](0013-invoice-and-its-delivery.md) | The warehouse decides whether it knows the delivery, and an invoice waits for that answer | Accepted |
| [0014](0014-invoice-amounts.md) | The bridge calculates an invoice again, and accepts a product less than a cent away | Accepted |
| [0015](0015-metrics-and-logs.md) | Four numbers for the operator, and the interchange in every log line | Accepted |
| [0016](0016-one-interchange-per-request.md) | One interchange per request; numbers without an exponent | Accepted |
| [0017](0017-crash-test.md) | The delivery promise is tested by crashing at every step | Accepted |
| [0018](0018-several-receivers.md) | Every receiver has deliveries of its own | Accepted |

A new record gets the next number. A decision that changes is not edited away: the old record is
marked "Superseded by 00xx" and the new one explains why.
