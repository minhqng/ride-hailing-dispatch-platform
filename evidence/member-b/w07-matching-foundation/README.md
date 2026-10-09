# Member B — W7 U1 Evidence: Matching-Local Durable Attempt-State Foundation

> **U1 = LOCAL MATCHING FOUNDATION ONLY**
>
> - No Driver HTTP calls.
> - No Trip-side assignment.
> - No UNKNOWN remote reconciliation.
> - No post-commit HTTP faultpoint.
> - No production-integrated W7 completion.
> - No RabbitMQ / Outbox / Inbox / Saga / DLQ / S0-S2 / NO_DRIVER.
> - No Driver Reserve/Release/Query endpoints, no DriverApiClient reservation
>   methods, no service-to-service auth, no reconciliation worker, no polling
>   loop, no Trip DB writes, no automatic UNKNOWN→REJECTED, no new
>   reservationId on restart/retry.
>
> Branch: `feature/B-W07-reconciliation-fencing` (base `4f5fbe763d795e3674124123fdffb45dc717cd3d`),
> worktree `D:/ride-hailing-dispatch-W7`, **UNCOMMITTED, UNPUSHED, NO PR**.
> Lower SHAs verified exact: main `390dfec28b5b4ced324c011bb3d50fd9fc37b4b2`,
> W4 `bac0ae10e43f0fc3e21da407b60e5f62fbce97b2`,
> W5 `ab9f8f2e3600ec4bf6bf1fedc50df60e3033218e`,
> W6 `f74861dbc79cce2f948f00e6c16a191befa52824`.

## 1. Canonical mapping (B-W07 local prerequisites)

| Requirement | Implementation | Evidence |
|---|---|---|
| B-W07-04 persist attempt intent before reservation | `READY→IN_FLIGHT` committed atomically before any future remote side effect (`MatchingAttemptClaimService.TryClaimAsync`) | `MatchingAttemptClaimTests.FirstReadyClaim`, N=2/N=10 races, SQL §3 |
| B-W07-05 UNKNOWN state | `IN_FLIGHT→UNKNOWN` durable uncertainty (`MarkUnknownAsync`); UNKNOWN is real state, never auto-rejected | `UnknownTransition_IsDurableAndIdempotent`, `UnknownOnReady/Reserved`, wrong-R |
| B-W07-08 UNKNOWN blocks next candidate | Dual gate + ordered progression; UNKNOWN in round blocks all other READY | `EarlierUnknown_BlocksLaterClaim_X3`, ordinal 0/1 race, DB defense §5 |
| B-W07-06/07 remote work | **DEFERRED**: no reconciliation client/path, no faultpoint after Driver commit, no DriverApiClient methods, no worker | Scope exclusions §11; no Driver/Trip diff |
| B-W07-11 evidence | This pack + real PostgreSQL proofs | Suites below |

B-W07-06/07 are explicitly NOT claimed as implemented.

## 2. Migration inventory

New Matching-owned EF migration (additive, historical W5 migration untouched):

- `20261009105641_AddMatchingAttemptExecution.cs` (+ Designer, updated
  `MatchingDbContextModelSnapshot.cs`).
- Up:
  - `DropCheckConstraint CK_matching_attempts_status_w5`
  - `AddColumn updated_at timestamptz NOT NULL DEFAULT 0001-01-01` +
    `UPDATE matching_attempts SET updated_at = created_at` (W5/Slice1
    backfill: existing READY rows keep identities, `updated_at=created_at`;
    fresh DBs: no-op)
  - `CreateIndex UX_matching_attempts_round_claim ON matching_attempts
    (trip_id, matching_round) UNIQUE WHERE status IN
    ('IN_FLIGHT','UNKNOWN','RESERVED')`
  - `AddCheckConstraint CK_matching_attempts_status_w7:
    status IN ('READY','IN_FLIGHT','UNKNOWN','RESERVED','REJECTED')`
- Down: drops index + new CHECK + column, restores w5 CHECK (test/schema
  reversal only; NOT a production downgrade after U1 writes).
- Round CHECK unchanged: `CK_matching_rounds_status_w5:
  status IN ('PROCESSING')`.
- Preserved: `(tripId,matchingRound)` PK, `(tripId,matchingRound,ordinal)`
  PK, `UQ_matching_attempts_reservation_id`, `FK_matching_attempts_round`,
  immutable reservationId/ordinal/driver/version columns.

Proofs:

- `MatchingAttemptMigrationTests.FreshMigration_HasExpandedCheckPartialIndexAndUpdatedAt`
  (fresh DB: CHECK has all 5 states, old CHECK absent, partial index def
  contains IN_FLIGHT/UNKNOWN/RESERVED, `updated_at` NOT NULL, round CHECK
  PROCESSING).
- `UpgradeFromW5Ready_PreservesRowsAndBackfillsUpdatedAt` (migrate to
  `AddMatchingRounds` only, seed W5 READY ledger via old-schema SQL, migrate
  to latest: 2 rows preserved, same R/driver, READY, `updated_at=created_at`).
- `MigrationHistory_ContainsBothMigrationsInOrder`.
- W5 `matching_rounds.status=PROCESSING` contract intact (no new round
  statuses, no winner/assignment/Outbox/Saga/S-stage columns).

## 3. Claim protocol (actual SQL, READ COMMITTED, predicates)

Isolation: `BeginTransactionAsync(IsolationLevel.ReadCommitted)`.
No Redis/Driver/network I/O inside. One round-row lock consistently across
claim + uncertainty. Parameterized `NpgsqlCommand` in the EF transaction
(no EF `FromSql FOR UPDATE` composition).

```sql
-- (1) Round arbitration lock (TryClaim + MarkUnknown, same order)
SELECT status FROM matching_rounds
 WHERE trip_id = $1 AND matching_round = $2 FOR UPDATE;

-- (2) Ordered ledger load (dense 0..N-1 validated, else loud)
SELECT ordinal, driver_id, reservation_id, observed_driver_version,
       status, created_at, updated_at
  FROM matching_attempts
 WHERE trip_id = $1 AND matching_round = $2 ORDER BY ordinal;

-- (3) Fenced claim write (identities untouched)
UPDATE matching_attempts SET status = $1 /*IN_FLIGHT*/, updated_at = $2
 WHERE trip_id = $3 AND matching_round = $4 AND ordinal = $5
   AND status = 'READY';
-- require affected == 1 else loud InvalidOperationException

-- (4) Fenced uncertainty write
UPDATE matching_attempts SET status = 'UNKNOWN', updated_at = $1
 WHERE trip_id = $2 AND matching_round = $3 AND ordinal = $4
   AND reservation_id = $5 AND status = 'IN_FLIGHT';
-- require affected == 1 else typed outcome (idempotent/mismatch/invalid)
```

Eligibility inside the lock:

- round exists else `RoundNotFound`; round `!=PROCESSING` else
  `InvalidTransition`; target missing else `AttemptNotFound`;
- target must be READY else `AlreadyClaimed` (IN_FLIGHT/UNKNOWN/RESERVED)
  or `InvalidTransition` (REJECTED);
- dual gate: any IN_FLIGHT → `BlockedByActiveAttempt`; any UNKNOWN →
  `BlockedByUncertainAttempt`; any RESERVED → `BlockedByConfirmedWinner`;
- ordered progression: every earlier ordinal must be REJECTED else
  `PredecessorNotConclusivelyRejected`;
- `ClaimSql_UsesRoundLockAndFencedPredicate` asserts these exact strings.

`23505` handling: only `UX_matching_attempts_round_claim` is contention
(`IsRoundClaimConflict`); it re-reads canonical state and returns the
truthful follower/blocked outcome. Every other 23505 (attempt PK,
reservation UNIQUE, unexpected) stays loud; 23505 never maps to dependency
(`MatchingClaimTaxonomyTests`, `UnexpectedUniqueness_StaysLoud`).

Cancellation: `ct` checked before tx; server 57014 with caller-cancel
propagates `OperationCanceledException`, never a business outcome.

## 4. Dual-gate proof

Per `(tripId, matchingRound)`:

| Condition | Blocks other READY? | Proof |
|---|---|---|
| IN_FLIGHT exists | YES | `EarlierInFlight_BlocksLaterClaim_X3` + `BlockedByActiveAttempt`; DB index includes IN_FLIGHT |
| UNKNOWN exists | YES | `EarlierUnknown_BlocksLaterClaim_X3` + `BlockedByUncertainAttempt`; DB index includes UNKNOWN |
| RESERVED exists | YES (permanent winner fence) | `EarlierReserved_BlocksLaterClaimPermanently_X3` + `BlockedByConfirmedWinner`; DB index includes RESERVED |
| Partial UNIQUE includes RESERVED | YES | `FreshMigration` indexdef + `PartialUniqueIndex_KeepsProtectingAfterReserved` (direct UPDATE of ordinal1 to IN_FLIGHT while ordinal0 RESERVED → 23505 on `UX_matching_attempts_round_claim`) |
| DB transactional gate | YES | Round `FOR UPDATE` + fenced predicates + affected==1; `PartialUniqueIndex_PreventsSecondWinner_WhenLockSkipped` (direct UPDATE bypassing service still 23505) |

No `UNKNOWN→REJECTED` by timeout/age/retry/`NOT_OBSERVED`; no
`IN_FLIGHT/UNKNOWN→READY` on restart (restart tests show states persist).

## 5. Ordinal ordering proof

| Earlier state | Claim later ordinal | Result |
|---|---|---|
| READY | blocked | `EarlierReady_BlocksLaterClaim` → `PredecessorNotConclusivelyRejected(0,READY)`; no mutation |
| REJECTED | permits only immediate next | `EarlierRejected_PermitsOnlyImmediateNextOrdinal_X3`: ordinal2 blocked while ordinal1 READY; ordinal1 claims; final REJECTED/IN_FLIGHT/READY |
| IN_FLIGHT | blocked | `EarlierInFlight` → `BlockedByActiveAttempt` |
| UNKNOWN | blocked | `EarlierUnknown` → `BlockedByUncertainAttempt` |
| RESERVED | blocked | `EarlierReserved` → `BlockedByConfirmedWinner` |
| Concurrent 0 vs 1 | no skip, no second owner | `CompetingOrdinal0vs1_NeverSkips_X3`: exactly 1 winner (always ordinal0), 1 blocked; final IN_FLIGHT/READY |

No S0/S1/S2 stage policy introduced; only ordered ledger progression.

## 6. Durable UNKNOWN matrix

| Transition | Result |
|---|---|
| IN_FLIGHT + same R → UNKNOWN | `MarkedUnknown`, durable, exactly once; identities frozen |
| UNKNOWN + same R replay | `AlreadyUnknown`, idempotent no-op, no write |
| Wrong R | `ReservationMismatch`, no mutation |
| READY → UNKNOWN | `InvalidTransition(READY)`, no mutation |
| RESERVED → UNKNOWN | `InvalidTransition`, no mutation (never downgraded) |
| REJECTED → UNKNOWN | `InvalidTransition`, no mutation |

Method records uncertainty only; asserts no Driver effect. No timeout
detector/HTTP adapter in U1.

## 7. Identity immutability + restart

Before/after every mutation and across restart:

- tripId, matchingRound, ordinal, driverId, reservationId,
  observedDriverVersion unchanged (asserted in `FirstReadyClaim`,
  `UnknownTransition`, restart tests). No new GUID minted in claim/UNKNOWN/
  recovery; W5 minting only on first ledger creation.
- `Restart_WithInFlight_PreservesStateAndIdentity_X3`: fresh service +
  fresh options, `InspectAttemptAsync` returns same R/driver/version,
  `IN_FLIGHT`, `reconciliation-required:remote-outcome-unknown`; single row,
  no advancement, no send.
- `Restart_WithUnknown_PreservesStateAndIdentity_X3`: same for UNKNOWN.
- `InspectAttemptAsync`/`ListRoundAttemptsAsync`: bounded single PK/round
  queries, no scan loop, no HTTP, no remint, no reset, no TTL.
- Terminal seam: RESERVED/REJECTED recognized by schema but never written
  by U1 production; tests seed them via labeled `SeedAttemptStatusFixtureAsync`
  only. No “Driver confirmed” value invented in production.

## 8. Duplicate-worker races (real PostgreSQL, final rows oracle)

All use `RaceGate` barriers, independent services/contexts, no sleeps:

- N=2 same ordinal0 ×3: exactly 1 `Claimed` + 1 `AlreadyClaimed`; final
  ordinal0 IN_FLIGHT (same R), ordinal1 READY; distinct Rs preserved.
- N=10 same ordinal0 ×3: exactly 1 `Claimed` + 9 `AlreadyClaimed`; same
  final states.
- Ordinal0 vs ordinal1 ×3: exactly 1 `Claimed` (always ordinal0), 1
  blocked (`Predecessor…` or `BlockedByActive` depending on lock order);
  final IN_FLIGHT/READY; ordinal1 never wins; no alternative owner.
- UNKNOWN-blocks-ordinal1 ×3, RESERVED-blocks-ordinal1 ×3,
  REJECTED-allows-only-next ×3, restart IN_FLIGHT ×3, restart UNKNOWN ×3:
  all green, final DB oracles asserted per run.

Reports per run include candidate ordinal, winner/follower counts, final
attempt statuses, reservationIds, round PROCESSING (see test bodies).

## 9. W5 GetOrCreate compatibility

No production change to `MatchingRoundService` required (replay path is
load-first, status-agnostic, snapshot/ledger coherence only on
ordinal/driver/version). Proofs:

- `W5GetOrCreate_AfterClaim_DoesNotRegenerateIdentitiesOrSnapshot`
  (ordinal0 UNKNOWN, ordinal1 READY): replay with exploding discovery
  (0 calls) returns same Rs/drivers; statuses preserved UNKNOWN/READY.
- `W5GetOrCreate_AfterInFlight_PreservesLedger`: same for IN_FLIGHT.
- Snapshot JSON never used as workflow cursor (ledger is the cursor).

## 10. Production DI / readiness

- `Matching/Program.cs`: `MatchingAttemptClaimService` registered scoped
  behind the existing `ConnectionStrings:MatchingDatabase` gate, using the
  shared `TimeProvider` singleton. No new DriverApiClient method, no route,
  no credentials, no worker, no auto-migration.
- `MatchingClaimHostTests`: resolves with DB config (plus round service,
  discovery, System clock); throws without DB config; `/health/ready` 200
  with config; boot performs no auto-migration (fresh DB stays empty).
- Readiness doctrine preserved (`not-ready` 503 without DB).

## 11. Test counts (real runs, Testcontainers postgres:18.6 redis:8.10.2)

| Suite | Result |
|---|---|
| Matching.Tests (W5 159 + U1 51) | **210/210 PASS** |
| Driver.Tests (W4+W6+W7-Slice1) | 207/207 PASS |
| Trip.Tests | 11/11 PASS |
| Messaging.Tests | 10/10 PASS |
| Security.Tests | 13/13 PASS |
| Gateway/Identity/Payment/Notification | 2+2+2+1 PASS |
| **Full backend** | **458/458, 0 failures** |

U1-focused (all PASS, real PG unless noted):

- `MatchingAttemptClaimTests` (24 tests incl. ×3 races, gating, UNKNOWN,
  restart, replay, outage, cancel, SQL, DB defenses)
- `MatchingAttemptMigrationTests` (3: fresh, upgrade, history)
- `MatchingClaimHostTests` (3: resolve, no-DB, no-automig)
- `MatchingClaimTaxonomyTests` (5 theories/facts, no containers)

Repeatability: every race/ordering/restart scenario loops ×3 with fresh
tripIds in-test; standalone `Matching.Tests` rerun green. First-attempt
failures fixed and rerun (never hidden): upgrade backfill predicate
(`WHERE updated_at=placeholder` never matched → unconditional
`SET updated_at=created_at`) and SQL-capture via EF interceptor (raw
commands bypass interceptors → assert exact SQL strings + behavior proof).

Repro (env-only overrides, never committed):

```sh
docker run --rm -v <repo>:/repo -v w7-nuget:/root/.nuget \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -e TESTCONTAINERS_RYUK_DISABLED=true \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal \
  -e POSTGRES_TEST_HOST=host.docker.internal \
  -e REDIS_TEST_HOST=host.docker.internal \
  -w /repo/backend mcr.microsoft.com/dotnet/sdk:10.0 bash -c "
    dotnet restore RideHailing.Backend.slnx
    dotnet build RideHailing.Backend.slnx -c Release --no-restore
    dotnet test RideHailing.Backend.slnx -c Release --no-build"
```

Focused:

```sh
dotnet test tests/Matching.Tests -c Release --filter FullyQualifiedName~MatchingAttemptClaimTests
dotnet test tests/Matching.Tests -c Release --filter FullyQualifiedName~MatchingAttemptMigrationTests
dotnet test tests/Matching.Tests -c Release --filter FullyQualifiedName~MatchingClaimHostTests
dotnet test tests/Matching.Tests -c Release --filter FullyQualifiedName~MatchingClaimTaxonomyTests
```

Also verified: `docker compose config --quiet` (with local-only `.env`
from `.env.example`, removed afterward), `git diff --check` clean, service
isolation (no cross-service `ProjectReference`), no package drift
(`postgres:18.6 redis:8.10.2 Testcontainers 4.15.0 EF 10.0.12 Npgsql
10.0.3`), migration Up/Down present, no committed secrets/dumps/bin/obj.

## 12. Scope exclusions (explicit absence)

No production: Driver calls, Driver HTTP endpoints, DriverApiClient
reservation implementation, reconciliation worker, automatic HTTP retries,
post-commit HTTP faultpoint, Trip writes, Trip epoch/cancel decisions,
RabbitMQ, Outbox/Inbox, Saga, DLQ, S0/S1/S2, terminal NO_DRIVER,
`NOT_OBSERVED`-as-rejection, new-R-on-restart, A/C approvals.

Changed-file inventory (uncommitted):

- M `backend/src/Services/Matching/Infrastructure/Persistence/MatchingDbContext.cs`
- M `backend/src/Services/Matching/Infrastructure/Persistence/MatchingRecords.cs`
- M `backend/src/Services/Matching/Infrastructure/Persistence/Migrations/MatchingDbContextModelSnapshot.cs`
- M `backend/src/Services/Matching/Program.cs`
- A `backend/src/Services/Matching/Application/MatchingAttemptClaimOutcome.cs`
- A `backend/src/Services/Matching/Application/MatchingAttemptClaimService.cs`
- A `backend/src/Services/Matching/Infrastructure/Persistence/Migrations/20261009105641_AddMatchingAttemptExecution.*`
- A `backend/tests/Matching.Tests/MatchingAttemptClaimTests.cs`
- A `backend/tests/Matching.Tests/MatchingAttemptMigrationTests.cs`
- A `backend/tests/Matching.Tests/MatchingClaimHostTests.cs`
- A `backend/tests/Matching.Tests/MatchingClaimTaxonomyTests.cs`
- A `evidence/member-b/w07-matching-foundation/README.md` (this file)

No Driver/Trip/Gateway/Identity/Payment/Notification production changes.
No new cross-service references. No `.env`/credentials/bin/obj/logs.

## 13. A/C dependencies (all PENDING, none fabricated)

- Member A Trip epoch/cancellation: PENDING
- Member A Trip-side review B-W06-10: PENDING
- Member A Trip-side review B-W07-10: PENDING
- Member C service identity/auth: PENDING
- Member C Driver internal HTTP contract: PENDING
- Member C timeout/circuit/retry policy: PENDING

Coordination requests NOT SENT unless authorized separately.

## 14. Review readiness

- `W7_U1_READY_FOR_FRESH_INDEPENDENT_REVIEW: YES`
- `W7_PRODUCTION_SLICE2_INTEGRATION_READY: NO`
- No commit, no push, no PR mutation, no merge; main/W4/W5/W6/Slice-1
  checkpoints unchanged; U1 uncommitted.
