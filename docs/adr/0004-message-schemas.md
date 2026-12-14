# 0004: One hand-written schema per message, detailed only where the bridge reads

- **Status:** Accepted
- **Date:** 2026-12-14

## Context

StAEDI validates a message against a schema in its own XML format (EDISchema v4). The schema says
which segments come in which order, which segment groups exist, how often each may repeat, and what
each element looks like.

Full schemas for the whole UN/EDIFACT directory exist in commercial products. The public directory
from UNECE is text, not StAEDI schemas. A full D.96A DESADV written by hand would describe around 30
segments with all their elements, most of which the bridge never reads.

Partners also send segments the bridge doesn't need (packaging measurements, hazardous goods details,
handling instructions). A message must not be refused just because it contains them.

## Decision

- Each supported message has one schema: `edifact/<directory>/<message>.xml` in the core, for now
  `D96A/DESADV.xml`.
- The **structure** is complete: every segment group of D.96A DESADV with its order, mandatory status
  and repeat count. Without that, StAEDI could not tell which group a segment belongs to.
- The **segments the bridge reads** (BGM, DTM, RFF, NAD, TDT, CPS, PAC, GIN, LIN, PIA, IMD, QTY, CNT)
  are defined element by element, with lengths and data types from the directory.
- **All other segments** are allowed in their place with any content (`<any/>`). They are checked
  for position but not for content, and the mapper ignores them.
- The schema is chosen by directory and message type from UNH. A message with no schema is reported
  as `UNSUPPORTED_MESSAGE`; its envelope is still checked.

## Why

- Complete structure means correct segment groups and real "segment in the wrong place" errors.
- Detail where it matters keeps the schema readable and reviewable (about 500 lines).
- A partner's extra segments don't cause refusals, which matches how EDI works in practice.

## Consequences

- Each new message (IFTMIN, INVOIC) is another hand-written schema. That is a few hours of careful
  work per message, and the tests are what catch mistakes in it.
- Content errors in segments defined as `<any/>` are not caught. If the bridge starts reading one of
  them, it gets defined properly first.
- Subsets like EANCOM restrict D.96A further (fewer groups, fewer qualifiers). The bridge accepts the
  full D.96A structure, so it is more lenient than a strict EANCOM validator.

## In the code

- [`DESADV.xml`](../../edifact-core/src/main/resources/edifact/D96A/DESADV.xml)
- [`MessageSchemas`](../../edifact-core/src/main/java/io/github/zeralius/edibridge/edifact/MessageSchemas.java):
  loads and caches schemas by directory and message type.
