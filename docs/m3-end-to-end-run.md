# Milestone 3: one run through the whole system

Done on 2026-12-21 with `docker compose up -d --build --wait` on an empty database: the bridge, the
WMS stub and PostgreSQL 18 in containers, and a script that plays the warehouse and the carrier. The
shipment is [`samples/wms/shipment-ready.json`](../samples/wms/shipment-ready.json). Times are UTC.

| # | What happened | Answer | In the carrier's mailbox |
|---|---|---|---|
| 1 | The warehouse has a shipment that is ready | Reported at the first attempt, 0.4 s later. The bridge answers 201 | `IFT0000001` |
| 2 | The same shipment again, at the stub and directly at the bridge | Stub 200. Bridge 201, the same body as in 1, header `Idempotent-Replayed: true` | Still one message |
| 3 | Another weight under the same shipment number | Stub 409. Bridge 422, `SHIPMENT_NUMBER_REUSED` | Still the message from 1 |
| 4 | A shipment with five mistakes, then the corrected one | 422 with 5 problems, then 201 | `IFT0000002`, for the corrected one |
| 5 | A shipment while the bridge is down | Waits at the stub, see below | `IFT0000003` |
| 6 | The bridge is killed and started, then the shipment from 1 again and a new one | The first gets its old answer again, the new one 201 | `IFT0000004` |
| 7 | The carrier confirms `IFT0000001` | 204. It can still be fetched. Another carrier gets 404 for it | The other three |
| 8 | A DESADV from a supplier, as in milestone 2 | 202, and the pallet's label is known at the warehouse | |

At the end the script sent the IFTMIN from 1 to the bridge as if a partner had. The bridge refuses it
with `UNSUPPORTED_MESSAGE`: it writes this message, it doesn't take it.

## The message

`GET /api/v1/carriers/9520000000042/messages/IFT0000001` gave 670 bytes in ISO 8859-1, here with line
breaks. Only the times (UNB and `DTM+137`) differ from
[`samples/iftmin/two-pallets.edi`](../samples/iftmin/two-pallets.edi):

```
UNA:+.? '
UNB+UNOC:3+9520000000028:14+9520000000042:14+261221:0906+IFT0000001++IFTMIN'
UNH+1+IFTMIN:D:96A:UN'
BGM+610+SHP-2026-0042+9'
DTM+137:202612210906:203'
DTM+200:202612220800:203'
DTM+2:20261223:102'
CNT+7:798.5:KGM'
CNT+11:2'
NAD+CZ+9520000000028::9++Beispiel Logistik GmbH+Lagerweg 5+Probedorf++67890+DE'
NAD+CN+9520000000035::9++Demo Handel AG, Filiale Süd+Königstraße 12-14+Beispielhausen++54321+DE'
NAD+CA+9520000000042::9++Spedition Probe KG'
GID+1+1:201::9+40:CT'
FTX+AAA+++Haferflocken 500 g'
MEA+AAE+G+KGM:412.5'
PCI+33E'
GIN+BJ+395200000000000043'
GID+2+1:201::9'
FTX+AAA+++Sonnenblumenöl 1 l'
MEA+AAE+G+KGM:386'
PCI+33E'
GIN+BJ+395200000000000050'
UNT+21+1'
UNZ+1+IFT0000001'
```

## The shipment with five mistakes

4, from the bridge's answer, which the stub keeps with the shipment:

| Field | Code | What the warehouse reads |
|---|---|---|
| `deliveryDate` | `DELIVERY_BEFORE_PICKUP` | The delivery (2026-12-21) is before the pick-up (2026-12-22T08:00) |
| `delivery.street` | `MISSING_VALUE` | delivery.street is missing |
| `delivery.city` | `UNSUPPORTED_CHARACTER` | The character 'Ł' (LATIN CAPITAL LETTER L WITH STROKE) doesn't exist in the message's character set, ISO-8859-1 |
| `pallets[0].sscc` | `INVALID_SSCC` | '395200000000000044' is not a valid SSCC (18 digits with a GS1 check digit) |
| `pallets[0].grossWeightKg` | `INVALID_WEIGHT` | 412500 kg is not a possible weight: more than 0, at most 3000, to the gram |

The refused shipment didn't use up its number: the corrected one went through under the same.

## The bridge goes down, and the warehouse with it

| Time | What happened |
|---|---|
| 09:06:36.3 | The bridge is stopped. The stub takes a shipment and answers 202. |
| 09:06:39.6 | Attempt 1 has failed: `HttpConnectTimeoutException`. `GET /api/v1/shipments` shows `PENDING` and the time of the next attempt. |
| | The stub is killed (`SIGKILL`) and started again. It still has the shipment. |
| 09:06:46.3 | The bridge is started. |
| 09:06:47.8 | Attempt 2, by the new process: `ConnectException`, the bridge is not up yet. Next in 4 s. |
| 09:06:51.9 | Attempt 3: reported, and the message is in the mailbox. |

## What came out of it

A first run answered the wrong weight with "4.125E+5 kg". The bridge now writes 412500, and this run is
the one after that fix.

## What this run doesn't show

No carrier's system has read the message. The reader and the schema that check it are the bridge's own.
