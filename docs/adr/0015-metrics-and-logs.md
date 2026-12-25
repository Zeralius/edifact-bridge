# 0015: Four numbers for the operator, and the interchange in every log line

- **Status:** Accepted
- **Date:** 2026-12-21

## Context

Nobody watches the bridge while it works. Somebody still has to notice when a partner's files are
suddenly refused, when the warehouse is down, when a document was parked, or when a carrier stopped
fetching.

After that they need to know what happened to one interchange. Its lines are spread over the request
and the relay, and between those of other interchanges.

## Decision

There are four metrics at `/actuator/prometheus`:

| Name | What it says |
|---|---|
| `edibridge_interchanges_total` | Interchanges by `partner`, `type` and `outcome` (accepted, refused, repeated) |
| `edibridge_deliveries_waiting_age_seconds` | Age of the oldest document that waits for a receiver, by `receiver` |
| `edibridge_deliveries_parked_documents` | Documents a receiver refused, by `receiver` |
| `edibridge_carrier_messages_waiting_age_seconds` | Age of the oldest message that its carrier has not confirmed |

- The first is a counter in memory. The other three are read from the database when Prometheus asks.
- A partner's test interchanges are not counted.
- At most 200 partners get a time series of their own. The rest are counted as `other`.

While the bridge works on an interchange, its control reference and the partner are in the
logging context (`LogContext`). In Compose the services log JSON (ECS format), with `interchange` and
`partner` as fields. On a developer's machine it is plain text, with the reference in brackets.

## Why

- Ten documents that wait for a second are normal, and one that waits for an hour is a problem. A
  count can't tell them apart, an age can.
- When a carrier stops fetching, nothing in the bridge fails, so there is no error to alert on. Only
  the age shows it.
- The sender's id comes from the file. Without a limit, anyone could fill Prometheus with time series
  by making up senders.
- Reading the ages from the database makes them right after a restart, and the same on every instance.

## Consequences

- The counter starts at zero with every restart and is separate per instance. Prometheus handles that
  (`rate`, `sum`). For the ages and the parked documents, use `max`, not `sum`.
- Each scrape costs three small queries.
- The repository has no alert rules and no dashboard. A first set of rules: waiting for more than 10
  minutes, any parked document, a carrier message older than two hours.
- The metric doesn't say which carrier is late. The mailbox does (`GET /api/v1/carriers/{gln}/messages`).
- `/actuator` has no login, like the rest. The partners' GLNs are in there.

## In the code

- [`BridgeMetrics`](../../bridge-service/src/main/java/io/github/zeralius/edibridge/service/BridgeMetrics.java),
  [`LogContext`](../../bridge-service/src/main/java/io/github/zeralius/edibridge/service/LogContext.java)
- [`ObservabilityTest`](../../bridge-service/src/test/java/io/github/zeralius/edibridge/service/ObservabilityTest.java)
