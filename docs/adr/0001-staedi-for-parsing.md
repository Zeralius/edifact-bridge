# 0001: StAEDI parses and validates EDIFACT

- **Status:** Accepted
- **Date:** 2026-12-14

## Context

EDIFACT looks like text split by `+`, `:` and `'`. A split on those characters works for the first
sample and breaks on the second:

- The delimiters can be changed by the UNA segment at the start of each interchange.
- A release character (`?` by default) escapes a delimiter inside a value: `Smith?'s` is one value.
- Syntax levels (UNOA, UNOB, UNOC...) decide which characters are allowed.
- The envelope has its own rules: UNZ counts the messages, UNT counts the segments, and the control
  references must match.
- Messages nest segments into segment groups. Which group a segment belongs to depends on its place,
  not on a marker in the data, so a parser needs the message structure to know.

Options:

1. Write a parser.
2. Smooks with its EDIFACT cartridge: powerful, but heavy (its own XML configuration language, many
   dependencies) and turns EDIFACT into XML first.
3. [StAEDI](https://github.com/xlate/staedi): a streaming reader and writer in the style of StAX,
   schema-driven, Apache 2.0, no runtime dependencies, actively maintained (1.28.0 came out in
   December 2026).

## Decision

Use StAEDI for reading (and, from milestone 3, writing). The bridge turns its event stream into a
tree of segments and segment groups and its validation events into the bridge's own problems.

## Why

- It handles UNA, release characters, syntax levels and envelope counts out of the box, and reports
  segment groups once it has a schema.
- Streaming: memory stays flat whatever the size of the interchange.
- One small jar. The bridge's core stays a plain Java library that can be used without Spring.
- Its validation reports positions (segment, element, component), which ADR 0003 needs.

## Consequences

- The bridge has to provide a schema for each message it supports (ADR 0004).
- StAEDI's error codes appear in the API (`UNEXPECTED_SEGMENT`, `INVALID_CHARACTER_DATA`...). They are
  clear enough to keep, and the bridge adds its own codes for content checks.
- StAEDI does not catch everything a business reader would expect. One gap found while building: in
  1.28.0 a DTM before BGM in DESADV is not reported, because DTM is also allowed later in the
  message. The mapper checks that BGM comes first.
- Segment positions from StAEDI count from the start of the interchange. The reader converts them to
  positions within the message, which is what partners see in their own tools.

## In the code

- [`EdifactReader`](../../edifact-core/src/main/java/io/github/zeralius/edibridge/edifact/EdifactReader.java):
  the event loop, the tree, the problem mapping.
- [`EdifactReaderTest`](../../edifact-core/src/test/java/io/github/zeralius/edibridge/edifact/EdifactReaderTest.java):
  UNA with other delimiters, release characters, broken envelopes, input that isn't EDIFACT.
- `ConversionApiTest`: a Latin-1 file (UNOC) with umlauts, sent with `charset=ISO-8859-1`.
