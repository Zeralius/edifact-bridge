# 0005: Test data is made up, with GS1's example prefix 952

- **Status:** Accepted
- **Date:** 2026-12-14

## Context

Real EDIFACT files are the best test data, and they are full of real company data: GLNs, addresses,
article numbers, order numbers, prices. This repository is public. Real files from any employer or
partner can't go in it.

Made-up data has its own trap: a random 13-digit number used as a GLN may belong to a real company,
and an invented GTIN may be a real product.

## Decision

- Every sample is written by hand for this project. Companies, people, addresses, articles and orders
  are invented (Musterwerk Lebensmittel GmbH, Beispiel Logistik GmbH...).
- Every GS1 number (GLN, GTIN, SSCC) starts with **952**. GS1 reserves this prefix for demonstrations
  and examples, so these numbers can never be assigned to a real company or product.
- Check digits are correct, except where a sample is broken on purpose. The broken ones say what
  is broken in [`samples/README.md`](../../samples/README.md).
- The message structure follows the public D.96A directory and the usual EANCOM conventions.

## Why

- No risk of publishing anyone's data.
- Numbers with real check digits exercise the GS1 checks properly. Test GTINs were computed, not
  copied.
- The same files serve the tests, the README's curl examples and the Swagger example, so what a
  reviewer tries is what the tests prove.

## Consequences

- Samples only cover what was thought of. Partner quirks from the real world (odd UNA, unusual
  qualifiers, very long free texts) need their own made-up samples when they come up.

## In the code

- [`samples/`](../../samples/README.md)
- [`Gs1Test`](../../edifact-core/src/test/java/io/github/zeralius/edibridge/edifact/Gs1Test.java):
  check digits for every GS1 length the bridge accepts.
