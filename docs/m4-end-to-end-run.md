# Milestone 4: one run through the whole system

Done on 2026-12-21 with `docker compose up -d --build --wait` on an empty database: the bridge, the
WMS stub and PostgreSQL 18 in containers, the files from [`samples/`](../samples/README.md) sent to
`POST /api/v1/interchanges` by a script. Times are UTC. CONTRL messages are shown with line breaks
and without their envelope (UNB, UNH, UNT, UNZ).

| # | What was sent | Answer | At the warehouse |
|---|---|---|---|
| 1 | `desadv/two-pallets.edi`, then its invoice `invoic/two-rates.edi` | 202 and 202, accepted | Both delivered at the first attempt, each about half a second after it came in |
| 2 | The invoice again | 202, the same body as in 1, header `Idempotent-Replayed: true` | Still one invoice |
| 3 | `invoic/broken-amounts.edi` | 422 with 9 problems, refused | Nothing |
| 4 | An invoice for a delivery nobody announced | 202, accepted | Refused with 409, so the bridge parks it, see below |
| 5 | A delivery and its invoice while the warehouse is down | 202 and 202, accepted | Both wait, see below |
| 6 | Another invoice under the number from 1, with a new control reference | 202, accepted | Refused with 409, "is already known". Parked |

After 1, `GET /api/v1/invoices` at the warehouse says:

```json
[{"number": "INV-2026-0456", "supplierId": "9520000000011", "invoiceDate": "2026-12-16",
  "dueDate": "2027-01-15", "currency": "EUR", "total": 1694.72,
  "deliveryNumbers": ["DES-2026-0815"]}]
```

## The invoice that doesn't add up

3, from the JSON answer. The number is the position of the segment in the message:

| Where | Code | What the supplier reads |
|---|---|---|
| MOA 16 | `LINE_AMOUNT_MISMATCH` | Line 1: 480 x 7.9 per 10 comes to 379.20, but the message says 397.20 |
| LIN 28 | `MISSING_QUANTITY` | Line 3 has no billed quantity (QTY+47) |
| LIN 35 | `MISSING_DELIVERY_REFERENCE` | Line 4 doesn't say which delivery it bills (RFF+AAK or RFF+DQ), and neither does the header |
| CNT 43 | `LINE_COUNT_MISMATCH` | CNT says 5 lines, the message has 4 |
| MOA 44 | `LINES_TOTAL_MISMATCH` | The line amounts come to 1598.60, but the message says 1580.60 |
| MOA 48 | `TAXABLE_AMOUNT_MISMATCH` | The lines with 7 % VAT (category S) come to 1569.60, but the message says 1551.60 |
| MOA 49 | `VAT_AMOUNT_MISMATCH` | 7 % VAT (category S) of 1551.60 comes to 108.61, but the message says 155.16 |
| MOA 45 | `VAT_TOTAL_MISMATCH` | The VAT amounts per rate come to 160.67, but the message says 114.12 |
| MOA 46 | `INVOICE_TOTAL_MISMATCH` | The lines and the VAT come to 1741.27, but the message says 1580.60 |

And the CONTRL, which has one place per problem:

```
UCI+INV0000457+9520000000011:14+9520000000028:14+4'
UCM+1+INVOIC:D:96A:UN:EAN008+4'
UCS+16'UCD+12+2:2'      UCS+28+13'              UCS+35+13'
UCS+43+12'              UCS+44'UCD+12+2:2'      UCS+45'UCD+12+2:2'
UCS+46'UCD+12+2:2'      UCS+48'UCD+12+2:2'      UCS+49'UCD+12+2:2'
```

## The invoice comes before its delivery

| Time | What happened |
|---|---|
| 09:02:22.5 | Invoice INV-2026-0901 is about DES-2026-0901, which the warehouse has never heard of. The bridge answers "accepted". |
| 09:02:23.0 | The warehouse answers 409. The delivery is `PARKED`, with the warehouse's reason in `lastError`. |
| 09:02:23.5 | The despatch advice arrives and is delivered. |
| 09:02:23.5 | Someone sends `POST /api/v1/interchanges/{id}/retries`. |
| 09:02:24.0 | The invoice is delivered, at its second attempt. |

## The warehouse goes down, and the bridge with it

| Time | What happened |
|---|---|
| 09:02:24.8 | The WMS stub is stopped. A despatch advice and its invoice come in 20 ms apart, both "accepted". |
| 09:02:28.0 | The despatch advice has failed once: `HttpConnectTimeoutException`. The invoice has not been tried. It waits for the despatch advice, not for the warehouse. |
| | The bridge is killed (`SIGKILL`) and started again. |
| 09:02:34.2 | The WMS stub is started. |
| 09:02:35.8 | Attempt 2, by the new process: `ConnectException`, the stub is not up yet. Next in 4 s. |
| 09:02:39.93 | Attempt 3: the despatch advice is delivered. |
| 09:02:39.98 | The invoice follows, at its first attempt. The warehouse knows the delivery by now. |

## What this run doesn't show

- The invoice in 4 was parked because nobody had announced the delivery. The supplier only got the
  "accepted". ([ADR 0013](adr/0013-invoice-and-its-delivery.md) says why.)
- No real supplier's invoice was read. The sample is made up, and so is its rounding.
