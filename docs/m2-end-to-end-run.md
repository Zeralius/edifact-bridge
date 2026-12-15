# Milestone 2: one run through the whole system

Done by hand on 2026-12-15 with `docker compose up -d --build --wait` on an empty database: the
bridge, the WMS stub and PostgreSQL 18 in containers, the files from [`samples/`](../samples/README.md)
sent with `curl` to `POST /api/v1/interchanges`. Times are UTC. CONTRL messages are shown with line
breaks and without their envelope (UNB, UNH, UNT, UNZ).

| # | What was sent | Answer | At the warehouse |
|---|---|---|---|
| 1 | `desadv/two-pallets.edi` (valid) | 202, accepted | Delivered at the first attempt, 0.3 s after it came in |
| 2 | The same file again | 202, the same body as in 1 (same id, same CONTRL `CTL0000001`), header `Idempotent-Replayed: true` | Still one delivery |
| 3 | `desadv/broken-content.edi` | 422 with 9 problems, refused | Nothing |
| 4 | `desadv/broken-structure.edi` | 422 with 4 problems, refused | Nothing |
| 5 | File 1 with another quantity, same control reference | 422, `CONTROL_REFERENCE_REUSED`, refused | Still the quantity from 1 |
| 6 | A new delivery while the WMS stub is stopped | 202, accepted | Waits in the outbox, see below |

## The acknowledgements

1 and 2, accepted:

```
UCI+DSP0000123+9520000000011:14+9520000000028:14+7'
```

3, wrong content. All nine problems are in the JSON answer. CONTRL has room for one error about the
message as a whole, so the unknown parent level and the duplicate SSCC share the `12` in UCM:

```
UCI+DSP0000124+9520000000011:14+9520000000028:14+4'
UCM+1+DESADV:D:96A:UN:EAN005+4+12'
UCS+2+13'                            BGM: no document number
UCS+3'UCD+12+2:2'                    DTM: impossible date
UCS+9'UCD+12+3:1'                    GIN: SSCC with a wrong check digit
UCS+14'UCD+12+4:1'                   LIN: GTIN with a wrong check digit
UCS+16+13'                           LIN: no article
UCS+18+13'                           LIN: no quantity
UCS+20+12'                           CNT: wrong line count
```

4, wrong structure:

```
UCI+DSP0000125+9520000000011:14+9520000000028:14+4'
UCM+1+DESADV:D:96A:UN+4+29+UNT+2'    UNT: wrong segment count
UCS+3+15'                            BGM: not in its place
UCS+5+15'                            NAD: not in its place
UCS+7'UCD+37+2:2'                    QTY: letters in a number
```

5, a reused control reference (26 is "duplicate detected"):

```
UCI+DSP0000123+9520000000011:14+9520000000028:14+4+26'
```

## The warehouse goes down, and the bridge with it

| Time | What happened |
|---|---|
| 17:04:23 | The WMS stub is stopped. The bridge takes the interchange and answers "accepted". |
| 17:04:26 | Attempt 1 fails: `HttpConnectTimeoutException`. `GET /api/v1/interchanges/{id}` shows `PENDING` and the time of the next attempt. |
| | The bridge is killed (`SIGKILL`) and started again. |
| 17:04:38 | Attempt 2, by the new process: `ConnectException`. Next in 4 s. |
| 17:04:42 | Attempt 3 fails. Next in 8 s. The WMS stub is started. |
| 17:04:50 | Attempt 4: delivered. The warehouse has both deliveries, each once. |

## What goods receipt sees

`GET /api/v1/handling-units/395200000000000012`, the label on the first pallet of file 1, names
delivery DES-2026-0815 from Musterwerk Lebensmittel GmbH and the two lines packed on that pallet
(480 and 240 pieces), not the third one, which is on the other pallet.
