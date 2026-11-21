# W14 limitations

Date: 2026-11-21. Source `8d4f596`.

## External gates not satisfied

1. **No C-owned 3-node RabbitMQ cluster.** No membership, credentials,
   authorization, fault window or C W14 evidence exists in the repository.
   Therefore B-W14-01/02 canonical execution and any quorum-tolerance claim are
   `BLOCKED_BY_C_TOPOLOGY`. The B-side harness, topology audit and commands are
   ready for C's environment.
2. **No A review of Rider Matching copy** and no A/C interpretation review.
   Handoff documented; status PENDING.
3. **No D physical/API 36 device execution.** `adb devices` is empty; all
   instrumented/connected tests are NOT_RUN. Layout and platform behavior remain
   D-owned.
4. **No team release commit/tag.** W14 is stacked on the unmerged PR #101 head.

## Broker evidence limits

- The executed outage is a **single-node container stop/restart**, not node
  loss in a quorum cluster. It cannot prove leader election, replication,
  partition tolerance or safe fault assumptions.
- RabbitMQ resets/lags per-node message statistics across restart, so
  cross-restart `redeliver_get` is NOT_MEASURED. The 4 unacked deliveries at
  stop are redelivery candidates; deterministic tests prove `Redelivered=true`
  and replay behavior on a live broker.
- The harness does not packet-inspect AMQP frames. ACK-before-commit is
  excluded by code ordering, pre-ACK transport kill and durable state equality,
  not by wire capture.
- Single-host Docker Desktop; latency/throughput figures are host-specific and
  not production SLOs.
- Uniform synthetic arrivals and generated Trip IDs; one geographic fixture
  family; no real marketplace demand model.
- The full-path replay test runs production DI graphs in-process with Kestrel
  loopback hosts; it is not a deployed multi-host topology.

## Mobile evidence limits

- JVM tests only (643 passed). No device screenshot, no API 36 execution, no
  accessibility audit on hardware, no process-death device test.
- The app currently has no map/marker implementation; M02 is a contract
  review, not a visual test.
- API 36/adaptive layout remains D-owned; B verified data/state semantics only.

## Change-scope limits

- W14 modifies tests and adds a harness only; no production code path changed.
  No regression risk beyond test/build surface is claimed.
- The two new integration tests increase container usage; they are not part of
  the release runtime.
- Test credentials are generated per run; no secret is written to evidence.

## Reporting language

Permitted: "zero invariant violations were observed across the executed
controlled runs". Not permitted: "the system is proven correct/HA for all
production workloads".
