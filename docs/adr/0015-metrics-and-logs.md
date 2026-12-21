# 0015: Four numbers for the operator, and the interchange in every log line

- **Status:** Accepted
- **Date:** 2026-12-21

## Context

The bridge works on its own. When it doesn't, somebody has to notice before a truck arrives without
papers: a partner whose files are suddenly refused, a warehouse that is down, a document that was
parked, a carrier that stopped fetching.

After that they need to know what happened to one interchange. Its lines are spread over the request
and the relay, and between those of other interchanges.

## Decision

**Metrics** at `/actuator/prometheus`:

| Name | What it says |
|---|---|
| `edibridge_interchanges_total` | Interchanges by `partner`, `type` and `outcome` (accepted, refused, repeated) |
| `edibridge_deliveries_waiting_age_seconds` | Age of the oldest document that waits for the warehouse |
| `edibridge_deliveries_parked_documents` | Documents the warehouse refused |
| `edibridge_carrier_messages_waiting_age_seconds` | Age of the oldest message that its carrier has not confirmed |

- The first is a counter in memory. The other three are read from the database when Prometheus asks.
- A partner's test interchanges are not counted.
- At most 200 partners get a time series of their own. The rest are counted as `other`.

**Logs:** while the bridge works on an interchange, its control reference and the partner are in the
logging context (`LogContext`). In Compose the services log JSON (ECS format), with `interchange` and
`partner` as fields. On a developer's machine it is plain text, with the reference in brackets.

## Why

- An age says more than a count. Ten documents that wait for a second are normal, one that waits for
  an hour is not.
- "Nobody fetches the messages" and "the warehouse is down" produce no error anywhere in the bridge.
  Only the age shows them.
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
