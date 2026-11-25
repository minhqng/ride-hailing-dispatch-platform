# A W12 Core evidence audit (read-only)

Date: 2026-11-25. Branch: `codex/member-a-w16`, base `073513d`.
Auditor: independent read-only subagent; parent re-ran the full Trip suite afterwards.
Scope: A-owned Core Gate invariants and the RHI table. This is a **code+test audit**,
not a Core Gate sign-off and not a whole-system claim.

## Result table

| Invariant / scenario | Existing proof (path:line) | Status | Note |
| --- | --- | --- | --- |
| CreateRide / one active Trip per Rider | `backend/tests/Trip.Tests/Integration/CreateRideConcurrencyTests.cs:146`; same-key `:39`; `CreateRideCommittedReplayTests.cs:204` | PASS (test source) | Duplicate-create fence is Trip-owned. |
| Assignment race | `Integration/TripAssignmentHandlerTests.cs:46`; cancel race `:146`; `TripConcurrencyTests.cs:34` | PASS (test source) | OCC + guarded save. |
| Cancel vs reserve | `Integration/TripCancellationTests.cs:128`; atomic cleanup `:55` | PASS (test source) | Late reserve becomes exact cleanup. |
| Outbox crash/confirm window | `Integration/TripOutboxTests.cs:81`, `:114`, `:34` | PASS (test source) | No false `PUBLISHED` on absent confirm. |
| Saga / compensation | `Integration/TripSagaIntegrationTests.cs:275`; real broker `:145`; compensation `:337`; restart `:626` | PASS (test source) | Payment authority remains external. |
| Rescue RHI-026/027/028 | `Integration/TripRescueIntegrationTests.cs:135`; UNKNOWN blocks replacement `:288`; stale old Driver `:641` | PASS (test source) | One rescue cycle per Trip. |
| PickupChallenge RHI-029/030 | `Application/PickupChallengeService.cs:78`; `Api/DriverTripEndpoints.cs:84`; `Integration/PickupChallengeApiTests.cs`; `Reliability/RescuePickupChallengeReliabilityTests.cs` | PARTIAL (source + working-tree runs) | Positive PIN→Start, wrong/expired/revoked/replayed covered in working tree; no release-commit TRX retained. |
| Rider recovery | `presentation/.../RiderRecoveryRouting.kt`; `startup/StartupRecoveryCoordinator.kt` | PARTIAL | JVM routing/recovery tests; no device process-death run. |

## Document-vs-code mismatches found by the audit (kept as limitations)

- `docs/03-verification-demo.md:1323` lists RHI-030 as PASS although the positive
  verification test did not exist at audit time. After the W12 tests it is
  covered for the backend path; the doc line is not edited by this branch
  because `docs/00`-`05C` are frozen.
- `docs/03:1772` (M0 not achieved) remains true at the product level: Driver
  PIN-entry UI is D-owned and no live device proof exists.
- `docs/05A:2027` metric set is now implemented in `Application/TripTelemetry.cs`,
  but no Prometheus scrape artifact is retained; status PARTIAL.

## Full-suite execution (parent, same working tree)

Command:
`dotnet test backend/tests/Trip.Tests/Trip.Tests.csproj -c Release`

Result: **397 passed, 0 failed, 0 skipped** (2 m 30 s), 2026-11-25. This run
predates the dedicated `PickupChallengeApiTests` addition in the same tree;
that class was executed separately and passed 6/6. Re-run at release commit
before citing either number.
