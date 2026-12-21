# 0011: The bridge checks its own IFTMIN like a partner's, and refuses what it can't write

- **Status:** Accepted
- **Date:** 2026-12-21

## Context

A wrong message to a carrier is worse than none. It is refused days later by a system nobody at the
warehouse can see, or it is read wrongly and the truck goes to the wrong place. Two things can go
wrong: the shipment (a missing street, a weight in grams), and the bridge's own mapping.

StAEDI's writer sets delimiters and escapes values. It doesn't know what a carrier needs.

## Decision

**Three steps, in this order:**

1. `ShipmentCheck` checks the shipment and reports every problem with its field
   (`pallets[1].sscc`), as for inbound messages ([ADR 0003](0003-collect-all-problems.md)). Problems
   mean 422: the warehouse has to correct something.
2. `TransportInstructionWriter` writes the message.
3. It then reads the finished bytes back with the bridge's own `EdifactReader` and a D.96A schema for
   IFTMIN. Problems mean 500: the bridge has a mistake. Nothing is stored, the warehouse keeps trying,
   and the shipment goes through once the bridge is fixed.

**The character set is ISO 8859-1, and a character outside it is refused.** The message says `UNOC`,
which stands for that set. It has umlauts, but no `Ł`, no `€` and no `–`.

**The message is plain D.96A.**

- One pallet is one goods item (GID), with its contents, weight and SSCC.
- CNT has the total weight and the number of pallets, so the carrier can notice a missing one.
- A UNA segment is always there. It names the usual delimiters, and the point as the decimal mark,
  which partners otherwise have to guess.
- The message type is `IFTMIN:D:96A:UN` without an EANCOM code. I had no EANCOM guide to check
  against, and the message shouldn't claim more than was checked.

**The IFTMIN schema is not among the inbound ones.** If it were, a partner who sends an IFTMIN to the
bridge would hear "accepted", and nothing would happen.

## Why

- The check reads bytes, not the objects they were made from. It would find a wrong delimiter, a
  wrong count or a value that is too long, whatever the reason.
- It uses the reader that has to be right anyway. The bridge can't be stricter with its partners than
  with itself.
- Java and StAEDI write a `?` for a character that the character set doesn't have. In EDIFACT `?` is
  the release character: it cancels the delimiter behind it. A city ending in `Ł` would swallow
  the end of its own field. So the bytes are made with an encoder that fails instead, and
  `ShipmentCheck` names the character before it gets that far.
- Replacing `Ł` with `L` would be friendlier and would mostly work. But then the bridge changes
  addresses, and nobody knows. A person can decide that for one shipment.

## Consequences

- A shipment to Łódź is refused until someone writes "Lodz". For a warehouse that ships to Poland
  every day this is not good enough. The way out is `UNOY` (UTF-8, syntax version 4), agreed with each
  carrier. This is the decision most likely to change.
- The reader and the schema are both the bridge's own. A misunderstanding of D.96A would be in both,
  and the check would pass. A carrier's test system is the real proof.
- The limits for weights (up to 3000 kg per pallet) and cartons (up to 9999) are my choice. They catch
  a wrong unit, not a wrong number.
- Terms of payment, delivery time windows, dangerous goods, temperatures and contacts are not in the
  message. Without dangerous goods it must not be used for them.
- Long names and goods descriptions are broken into lines at a space, as the elements allow (35 and
  70 characters). What doesn't fit is refused, not cut off.

## In the code

- [`ShipmentCheck`](../../edifact-core/src/main/java/io/github/zeralius/edibridge/iftmin/ShipmentCheck.java),
  [`TransportInstructionWriter`](../../edifact-core/src/main/java/io/github/zeralius/edibridge/iftmin/TransportInstructionWriter.java),
  [`IFTMIN.xml`](../../edifact-core/src/main/resources/edifact-outbound/D96A/IFTMIN.xml)
- [`TransportInstructionWriterTest`](../../edifact-core/src/test/java/io/github/zeralius/edibridge/iftmin/TransportInstructionWriterTest.java):
  three golden files from [`samples/iftmin`](../../samples/README.md), and messages that must never
  come out.

## Sources

- [IFTMIN in D.96A](https://www.stylusstudio.com/edifact/D96A/IFTMIN.htm): the segment table, and
  from there the segments and code lists.
