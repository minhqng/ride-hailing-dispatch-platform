# B-W12-06 Regression Summary

## Environment

- Host: Windows 10 x64, Docker Desktop 29.8.2 (Linux containers).
- Build/test image: `mcr.microsoft.com/dotnet/sdk:10.0.402` (Linux), repo
  mounted at `/src`, `TESTCONTAINERS_RYUK_DISABLED=true`.
- Real infrastructure: PostgreSQL 18.6, Redis 8.10.2, RabbitMQ 4.3.6-management
  (Testcontainers; only the containers each suite actually starts).
- `Driver.Tests`: `POSTGRES_TEST_HOST=192.168.65.254` (the fixture's documented
  IPv4 override).
- `DriverMatching.Integration`: `TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal`
  (required by the isolated relay allowlist).
- Build: `dotnet build RideHailing.Backend.slnx -c Release` — **succeeded, 0
  errors** (repository-wide warnings only; no new B-owned warnings treated as
  errors).

## Executed suites

| Suite | Command | Result | Infrastructure | Raw output |
|---|---|---|---|---|
| Driver.Tests | `dotnet vstest tests/Driver.Tests/bin/Release/net10.0/Driver.Tests.dll` | **375 passed, 0 failed, 0 skipped** | real PostgreSQL; real Redis for projection tests | `raw/driver-tests.log` |
| Matching.Tests | `dotnet vstest tests/Matching.Tests/bin/Release/net10.0/Matching.Tests.dll` | **358 passed, 0 failed, 0 skipped** | real PostgreSQL + real Redis | `raw/matching-tests.log` |
| DriverMatching.Integration | `dotnet vstest tests/DriverMatching.Integration/bin/Release/net10.0/DriverMatching.Integration.dll` | **170 passed, 0 failed, 0 skipped** | real PostgreSQL (Matching+Driver), RabbitMQ, shared Redis | `raw/driver-matching-integration.log` |

Focused new tests:

- `DriverTelemetryTests` 5/5
- `MatchingTelemetryTests` 3/3
- `DriverAuthorityCircuitBreakerTests` 3/3
- `CircuitOpenReply_StaysUnknownWithSameIdentity_AndRetryNeverMintsANewReservation` 1/1

## Required scenario matrix

| # | Scenario | Representative executed test(s) | Invariant | Durable state / broker evidence | Result | Limitation |
|---|---|---|---|---|---|---|
| 1 | CON-01 same-driver contention | `GoOfflineReserveRaceTests.TrueRace_ExactlyOneWinner_LegalLoser`, `ReserveDriverLockWaitTests` | one winner; legal loser | Driver row/reservation history single owner | PASS | N-scale contention is measured in W13 E01 |
| 2 | GoOffline versus Reserve | `GoOfflineReserveRaceTests.*` | legal state transition wins; no detach | Driver row `OFFLINE` or `RESERVED`, not both | PASS | — |
| 3 | Stale Release | `ReleaseConcurrencyTests.AbaStaleRelease_NeverFreesNewerReservation`, `DriverTelemetryTests.Stale_release_rejection_is_not_counted_as_success` | newer reservation untouched | Driver row still `RESERVED(R2)`; stale metric only | PASS | — |
| 4 | UNKNOWN reserve | `DependencyOrTimeout_PreservesUnknownAndBlocksNext` | uncertainty preserved | attempt `UNKNOWN`; next candidate blocked | PASS | uses injected dependency outcome, not a live broker outage |
| 5 | Lost response after commit | `CommitThenLostResponse_DurableR1BlocksD2_AndSameR1Reconciles` | same R1 reconciles; D2 untouched | Driver history one row; attempt `RESERVED` | PASS | — |
| 6 | Matching restart | `MatchingAttemptClaimTests.Restart_WithUnknown_PreservesStateAndIdentity_X3`, `Restart_WithInFlight_...` | durable identity survives process boundary | same attempt row/identity | PASS | new service instance, same database |
| 7 | MatchingRound stale fencing | `ProgressiveMatchingTests` supersede/round tests, `StaleObservation` paths | old round cannot advance newer round | round/attempt ledger unchanged | PASS | — |
| 8 | Cancel-versus-reserve | `MatchingCancellationProductionTests.*` | cancellation cannot erase uncertainty | round `CANCELLED` only after reconciliation; broker/restart covered | PASS | — |
| 9 | Rescue cleanup and replacement | `RideRescueHarnessTests.SimulatedTrip_ReleaseCommitResponseLost_...ThenReservesSameTrip`, `...InconclusiveOrWrongCleanupCannotAdmitReplacement` | replacement only after conclusive cleanup | exact old reservation released; new replacement identity | PASS | — |
| 10 | Duplicate and redelivered messages | `ProgressiveMatchingTests.IntakeDeduplicatesBothMessageAndLogicalInput...`, `ConcurrentIntakeDuplicatesConverge...`, outbox delivery tests | one logical admission/effect | `matching_receipts`/round constraint; outbox row | PASS | — |
| 11 | Location/projection reorder | `DriverProjectionReorderTests.Fixed_orderings_preserve_authority...` (multiple seeds) | stale version/location cannot win | Driver PostgreSQL authority; Redis derived | PASS | — |
| 12 | Driver acceptance and durable outbox | `OrdinaryMatchingProductionTests.RiderCreateRideReservesAnAuthenticatedDriverAndDriverAcceptanceReachesTrip`, `DriverOutboxAtomicityTests`, `TripFactCompatibilityTests` | acceptance advances only current assignment | Driver outbox + Trip fact | PASS | full physical device E2E remains `NOT_RUN` |

PostgreSQL is inspected by assertions inside each test; Redis/broker states are
inspected only where the scenario owns them. No cross-service ride is claimed
from a single-service test.

## Not executed in this checkpoint

- Android: no Android production source changed by B-W12 (the diagnostics
  endpoint is backend-only and Development-only). Android gates are planned for
  the W13 HEAD validation.
- The remaining backend projects (Trip, Payment, Gateway, Identity,
  Notification, Security, Messaging) are not affected by W12 source changes;
  their full solution run is part of the W13 final validation.
- Remote GitHub Actions: `WAIVED_DUE_TO_BILLING`; never reported green.
- Physical two-device execution: `NOT_RUN`.
