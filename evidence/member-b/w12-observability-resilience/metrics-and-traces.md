# B-W12 Metrics and Traces

Implementation: `System.Diagnostics.Metrics`/`ActivitySource` static
telemetry types following the existing Payment/Gateway pattern, exported by the
real Driver and Matching hosts through OpenTelemetry
(`AddSource`/`AddMeter`, OTLP only when `OTEL_EXPORTER_OTLP_ENDPOINT` is set).
No new telemetry framework, agent or exporter was introduced.

## Metric families

| Instrument | Type / unit | Bounded labels | Emission site | Meaning |
|---|---|---|---|---|
| `reserve_success_total` | Counter<long> / reservations | `outcome` = `reserved` \| `replay` | `DriverTelemetry.RecordReserve` from `ReserveDriverService.ReserveAsync` | Confirmed Driver reservation. A replay is a distinct execution label, so logical first commits are `outcome=reserved` only. |
| `reserve_conflict_total` | Counter<long> / reservations | `reason` = ownership/identity/trip-binding/version-binding/consumed/active-trip/version/state/rejected/not-found | same | Expected business conflict. OCC/state conflicts never count as infrastructure errors. |
| `reserve_unknown_total` | Counter<long> / reservations | `reason` = dependency \| fault | same | Reserve outcome whose durable effect is not conclusively known. Never counted as success or conflict. |
| `reserve_reconcile_total` | Counter<long> / attempts | none | `MatchingReservationExecutionService.ReconcileCoreAsync` before `InteractAsync` | Increments only when an `IN_FLIGHT`/`UNKNOWN` attempt is actually reconciled; a no-op inspection does not count. One increment per reconciliation execution (query plus at most one same-identity retry). |
| `stale_release_rejected_total` | Counter<long> / reservations | `reason` = stale/trip-binding/identity/consumed/active-trip | `DriverTelemetry.RecordRelease` from `ReleaseDriverService.ReleaseAsync` | Stale release rejection. Never increments `release_success_total`. |
| `matching_duration` | Histogram<double> / ms | `outcome` = pass kind | `MatchingWorkflowRunner.RunOnceAsync` | One durable round pass, wall-clock milliseconds. |
| `matching_candidate_count` | Histogram<int> / candidates | `stage` = `S0`\|`S1`\|`S2` | `ProgressiveMatchingService.OpenStageCoreAsync` after commit | Eligible ranked candidates admitted by that stage opening. |
| `matching_attempt_total` | Counter<long> / attempts | `phase` = `start`\|`reconcile`; `outcome` = reserved/rejected/unknown/not-permitted/validation-failure/invariant-error/stale-observation/local-state | `MatchingReservationExecutionService.InteractAsync` | **Execution attempts** of the Driver reserve command, including the reconciler's single same-identity retry. It is not the distinct-business-operation count; the durable attempt ledger owns that. |
| `matching_stale_candidate_total` | Counter<long> / candidates | `stage` | `ProgressiveMatchingService.OpenStageCoreAsync` | Candidates excluded by stale derived location evidence (`DiscoveryCounters.StaleExcluded`). |
| `matching_no_driver_total` | Counter<long> / rounds | `stage` = `S2` | `ProgressiveMatchingService.CompleteNoDriverCoreAsync` after commit | Conclusive `NO_DRIVER` terminalization. Replays do not increment. |
| `redis_geo_query_duration` | Histogram<double> / ms | `outcome` = `ok` \| `unavailable` | `CandidateDiscoveryAdapter.DiscoverAsync` | Duration of the Redis `GEOSEARCH` command only; metadata reads are outside this measurement. |

Additional Driver release outcome families (`release_success_total`,
`release_unknown_total`) exist because a successful release and an unknown
release are otherwise invisible; both are bounded and contain no identity
labels.

## Cardinality and privacy audit

Metric labels are limited to the vocabulary above (`outcome`, `reason`,
`phase`, `stage`). The following are **not** metric labels anywhere:
`driverId`, `tripId`, `reservationId`, session tokens, raw coordinates,
distance values or free-form reasons. `tests/Driver.Tests/DriverTelemetryTests`
and `tests/Matching.Tests/MatchingTelemetryTests` assert the allowed tag keys
and assert that the test trip id / driver id never appear in tag values.

High-cardinality identifiers are recorded only on spans and structured logs:
`driverId`, `tripId`, `reservationId`, `expectedVersion`, `resultingVersion`,
`reserveResult`, `matchingRound`, `candidateRank`, `stage`, `candidateCount`,
`unknownOutcome`, `reconcileResult`. No JWT, service credential, Pickup PIN,
payment secret, raw request payload or precise coordinate is logged. Logging
was added through optional `ILogger<T>` constructor parameters; existing test
constructions that omit the logger remain valid.

## Traces

| Activity | Owner | Safe tags |
|---|---|---|
| `driver.reserve` | Driver | `driverId`, `tripId`, `reservationId`, `expectedVersion`, `reserveResult`, `resultingVersion` |
| `driver.release` | Driver | `driverId`, `tripId`, `reservationId`, `releaseResult`, `resultingVersion`, `staleReason` (bounded class) |
| `driver.reservation.query` | Driver | `driverId`, `tripId`, `reservationId`, `queryResult` |
| `driver.accept` | Driver | `driverId`, `tripId`, `reservationId`, `matchingRound`, `expectedVersion`, `acceptResult`, `resultingVersion` |
| `driver.lifecycle.start` / `driver.lifecycle.complete` | Driver | `driverId`, `tripId`, `reservationId`, `matchingRound`, `expectedVersion`, `lifecycleResult`, `resultingVersion` |
| `matching.pass` | Matching | `tripId`, `matchingRound`, `stage` (pass outcome), `passReason`, `starts`, `matchingDurationMs` |
| `matching.stage.open` | Matching | `tripId`, `matchingRound`, `stage`, `stageOutcome`, `candidateCount`, `discoveredCount`, `previouslyAttempted`, `staleExcluded` |
| `matching.attempt` | Matching | `tripId`, `matchingRound`, `candidateRank`, `driverId`, `reservationId`, `reserveResult`, `unknownOutcome`, `durableStatus` |
| `matching.reconcile` | Matching | same identity tags plus `reconcileResult` and `unknownOutcome` |
| `matching.no_driver` | Matching | `tripId`, `matchingRound`, `noDriverResult` |
| `redis.geosearch` | Matching | `db.system=redis`, `db.operation=GEOSEARCH`, `radiusMeters`, `scanLimit`, `queryDurationMs`, `queryOutcome` (no coordinates) |

W3C context is preserved across HTTP by ASP.NET Core/HttpClient
instrumentation and across durable messages by the existing
`RideHailing.Messaging` source and `TraceContextHeaders`. Instrumentation is
read-only with respect to business state: it never ranks a candidate, advances
a stage/round, creates a reservation, retries, acknowledges a message or writes
another service's database. Metrics are recorded after the owning commit for
stage/no-driver transitions, and before/around the reserve call only for
attempt counting.

## Verification

```text
Driver.Tests.DriverTelemetryTests                               5/5 passed
Matching.Tests.MatchingTelemetryTests                           3/3 passed
Matching.Tests.DriverAuthorityCircuitBreakerTests               3/3 passed
```

Raw output: `raw/driver-tests.log`, `raw/matching-tests.log`.
