# 0017: The delivery promise is tested by crashing at every step

- **Status:** Accepted
- **Date:** 2026-12-23

## Context

[ADR 0006](0006-outbox-to-the-wms.md) promises that an accepted document reaches the warehouse whatever
crashes, and that the warehouse can tell a repeated delivery from a new one. So far this was checked by
killing processes by hand ([M2](../m2-end-to-end-run.md)). That hits one moment, and nobody repeats it after
a change.

## Decision

`CrashTest` uses Crashpoint, a small library of mine. It receives a
despatch advice and delivers it once without trouble, and notes every step that leaves a trace: each commit
and each request to the warehouse. Then it does the same again and lets the bridge die after each of those
steps, once more during the recovery, and with lost answers. After each run the warehouse must have seen
exactly one document.

There are three scenarios: a warehouse that answers, one that takes the document and drops the connection, and
that one next to a second receiver ([ADR 0018](0018-several-receivers.md)). Together they are 72 runs.

Crashpoint isn't published, so its three jars (about 40 kB, MIT) are in `test-libs/`, laid out as a Maven
repository. They are only used by tests and are not part of the service.

## Why

- Between two such steps a crash leaves the same database and the same warehouse behind, so these runs cover
  every case there is.
- Jars in a repository are usually a bad idea. The alternative was that a fresh clone and the CI can't build.

## Consequences

- The test takes about a minute and a half, because the bridge starts again after every crash.
- A new version of Crashpoint has to be copied in by hand. Once it is published, `test-libs/` can go.

## In the code

- [`CrashTest`](../../bridge-service/src/test/java/io/github/zeralius/edibridge/service/CrashTest.java)
