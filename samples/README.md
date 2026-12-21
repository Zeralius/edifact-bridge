# Sample messages

Made-up EDIFACT interchanges for tests and demos. No real companies or data: every party, article,
pallet label and order number is invented. All GS1 numbers (GLN, GTIN, SSCC) use the prefix 952,
which GS1 reserves for examples and demonstrations, so they can never belong to a real company.
Their check digits are correct, except where a sample is broken on purpose.

| File | What it is |
|---|---|
| `desadv/two-pallets.edi` | A valid D.96A DESADV (EANCOM subset): a food supplier sends two pallets with three articles to a 3PL warehouse, with SSCCs, batch and best-before dates, order references and the carrier |
| `desadv/broken-content.edi` | Valid EDIFACT, wrong content: no advice number, an impossible date, an SSCC with a wrong check digit and a duplicate one, an unknown parent packing level, a GTIN typo, a line without an article, a line without a quantity, and a line count that doesn't match |
| `desadv/broken-structure.edi` | Broken EDIFACT: DTM before BGM, a party (NAD) inside the packing section, a quantity that isn't a number, and a UNT segment count that is wrong |
| `invoic/two-rates.edi` | A valid D.96A INVOIC for the delivery in `desadv/two-pallets.edi`: three articles at 7 % VAT and the two pallets at 19 %, one price per 10 pieces |
| `invoic/broken-amounts.edi` | Valid EDIFACT that doesn't add up: swapped digits in a line amount, 10 % VAT instead of 7 %, a total without the VAT; also a line without a quantity, one without a delivery, and a wrong line count |
| `orders-not-supported.edi` | A valid ORDERS message, which the bridge doesn't support (yet): the envelope is checked, the message is reported as unsupported |
| `iftmin/two-pallets.edi` | The D.96A IFTMIN the bridge has to write for `wms/shipment-ready.json`: two pallets for a carrier, with weights, SSCCs and umlauts |
| `iftmin/delimiters.edi` | The same kind of message with `+`, `:`, `'` and `?` in the shipment number, names and addresses, all of them released |
| `iftmin/long-texts.edi` | A long name, street and goods description, broken into the lines that the elements allow |
| `wms/delivery-notice.json` | What the WMS gets for `desadv/two-pallets.edi`: the contract between the bridge and the WMS stub, checked by the tests of both |
| `wms/invoice-notice.json` | The same for `invoic/two-rates.edi` |
| `wms/shipment-ready.json` | What the WMS stub reports when a shipment is ready: the contract in the other direction, also checked by the tests of both |

The IFTMIN files are written by hand, and the tests compare the bridge's output with them. They have
line breaks and are in UTF-8, so that they can be read here. The bridge writes one line in ISO 8859-1.
