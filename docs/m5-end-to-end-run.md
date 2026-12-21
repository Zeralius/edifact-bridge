# Milestone 5: the demo, and what an operator sees

Done on 2026-12-21 with `docker compose up -d --build --wait` on an empty database, after a full
`./mvnw clean verify` (203 tests). Times are UTC.

## The demo

`java demo/Demo.java --outage` took 12.6 s and every answer was the expected one. The
[GIF in the README](demo.gif) is drawn from the output of this run. It has pauses for reading, and
longer waits are cut to 2.5 s.

About ten seconds of that are the outage, from stopping the warehouse until the despatch advice and
the invoice had arrived there. A second run without the outage, on the same
database, took 2.1 s.

## The metrics while the warehouse is down

| Time | What happened | `edibridge_deliveries_waiting_age_seconds` |
|---|---|---|
| 09:19:18.9 | The WMS stub is stopped. A despatch advice comes in, 202 | |
| 09:19:31.0 | It is still waiting | 12.0 |
| 09:19:31.9 | The WMS stub is started | |
| 09:19:40.6 | Attempt 4: delivered | 0.0 |

No document was parked, and no message to a carrier was waiting. Both metrics stayed at 0.

## The logs of that interchange

All 54 lines the bridge had logged by then were JSON objects. Five of them have
`"interchange":"DSPLOG1"` and `"partner":"9520000000011"`:

| Time | Level | Message |
|---|---|---|
| 09:19:18.97 | INFO | Interchange DSPLOG1 from 9520000000011: accepted |
| 09:19:22.41 | WARN | Could not deliver DES-LOG-1 (attempt 1), next try in PT2S: java.net.http.HttpConnectTimeoutException: HTTP connect timed out |
| 09:19:27.42 | WARN | Could not deliver DES-LOG-1 (attempt 2), next try in PT4S: java.net.http.HttpConnectTimeoutException: HTTP connect timed out |
| 09:19:32.46 | WARN | Could not deliver DES-LOG-1 (attempt 3), next try in PT8S: java.net.ConnectException |
| 09:19:40.59 | INFO | Delivered DES-LOG-1 to the warehouse |

One whole line:

```json
{"@timestamp":"2026-12-21T09:19:40.587899473Z","log":{"level":"INFO","logger":"io.github.zeralius.edibridge.service.DeliveryRelay"},"process":{"pid":1,"thread":{"name":"scheduling-1"}},"service":{"name":"edifact-bridge","version":"0.1.0-SNAPSHOT"},"message":"Delivered DES-LOG-1 to the warehouse","partner":"9520000000011","interchange":"DSPLOG1","ecs":{"version":"8.11"}}
```

## Not covered

- A Prometheus that scrapes the bridge. The numbers above were read from `/actuator/prometheus`
  directly.
- The workflow that publishes the images. It has not run.
