# 0014: The bridge calculates an invoice again, and accepts a product less than a cent away

- **Status:** Accepted
- **Date:** 2026-12-21

## Context

An invoice says the same thing several times: quantity and price, line amounts, amounts per VAT rate,
a total. If they don't agree, one of them is wrong, and it is cheaper to find out before it is paid.

Two suppliers can round the same amount differently. A check that is too strict refuses good invoices,
one that is too loose finds nothing.

## Decision

**Everything is a `BigDecimal`.** An amount has as many decimals as its currency (EUR 2, JPY 0). One
with more is refused.

**Sums must be exact:**

- The line amounts add up to their total (MOA+79).
- For each VAT rate, the line amounts add up to the taxable amount (MOA+125).
- The lines and the VAT per rate add up to the invoice total (MOA+77).

**Products must be less than one cent away from the exact result:**

- Quantity x net price / price basis is the line amount (MOA+203).
- Taxable amount x rate is the VAT (MOA+124), calculated once per rate, not per line.

Less than one cent is what rounding can do, in whichever direction. It isn't a tolerance that someone
has to choose.

**What the bridge doesn't calculate, it refuses:** credit notes, replacements and cancellations,
allowances and charges on the whole invoice, prepaid amounts, amounts in a second currency. Ignoring
them would give a wrong sum that looks right.

## Why

- `double` can't hold 0.10. With it, exact sums would need a tolerance to hide the error, and that
  would hide a supplier's error too.
- Adding amounts that are already rounded leaves nothing to round, so sums have no excuse.
- The check multiplies both sides by the divisor (`amount x basis` against `quantity x price`), so
  there is no division, which might not end (1 / 3).
- VAT once per rate is how the European standard for e-invoices calculates it (rule BR-CO-17).

## Consequences

- **A supplier who rounds the VAT on every line and adds that up can be some cents off, and is
  refused.** This is the rule most likely to be too strict in practice. The official check for the
  European rule allows a difference of about one whole unit. A tolerance per partner would be the way
  out.
- One wrong line amount causes up to three problems: the line, the total and the taxable amount. The
  list shows all of them.
- A price with allowances included (PRI+AAA) is required. Allowances on a line are taken as
  information, which is what that code says about them.
- Freight must be a line of its own.
- Terms of payment are not read, except the due date. Cash discounts are lost.
- Rates are not compared with the law. 7 % on something that has 19 % passes if the sums agree.

## In the code

- [`InvoiceMapper`](../../edifact-core/src/main/java/io/github/zeralius/edibridge/invoic/InvoiceMapper.java),
  [`Invoice`](../../edifact-core/src/main/java/io/github/zeralius/edibridge/invoic/Invoice.java),
  [`INVOIC.xml`](../../edifact-core/src/main/resources/edifact/D96A/INVOIC.xml)
- [`InvoiceMapperTest`](../../edifact-core/src/test/java/io/github/zeralius/edibridge/invoic/InvoiceMapperTest.java)

## Sources

- [INVOIC in D.96A](https://www.stylusstudio.com/edifact/D96A/INVOIC.htm): the segment table, and from
  there the segments and code lists.
- [BR-CO-17](https://docs.peppol.eu/poacc/billing/3.0/rules/ubl-tc434/BR-CO-17/): the rule and the test
  that checks it.
