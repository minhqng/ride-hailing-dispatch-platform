# Member B — W7 Slice 1 Evidence: Driver Authority, Release Fencing, History

> **Slice label:** Slice 1 — Driver-local recovery and reservation fencing
> (B-W07-01 GoOffline-vs-Reserve, B-W07-02 guarded ReleaseDriver, B-W07-03
> stale-release fencing + reservation-history + read-only outcome lookup).
> This pack does **NOT** claim any UNKNOWN/reconciliation (Slice 2,
> B-W07-04…B-W07-08) proof: no `IN_FLIGHT`/`UNKNOWN` matching states, no
> reconciliation worker, no remote reservation calls were implemented.

**Branch:** `feature/B-W07-reconciliation-fencing` (from exact W6
`f74861dbc79cce2f948f00e6c16a191befa52824`), worktree
`D:/ride-hailing-dispatch-W7`, **UNCOMMITTED — pending fresh independent
review**. No commit, no push, no PR, no merge.

## 1. What was built

- `driver_reservation_history` table + `AddDriverReservationHistory`
  migration (PK `reservation_id`, driver index, 3 CHECKs, scoped Down) with
  explicit W6→W7 backfill (`updated_at` as migration-observed `reserved_at`;
  backfilled rows always active — W6 APIs could never release).
- `ReserveDriverService` extension: in-tx history pre-check, atomic
  history-INSERT + driver-UPDATE, history-PK 23505 post-collision
  classification from committed data, coherence probes on replay.
- New Driver-local services: `ReleaseDriverService` (fenced
  driverId+tripId+reservationId release → AVAILABLE, replay, stale fencing),
  `GoOfflineService` (persisted AVAILABLE→OFFLINE OCC), and read-only
  `QueryReservationOutcomeService` (`REPEATABLE READ`, `NOT_OBSERVED` is
  non-terminal). No HTTP routes, no cross-service access, no auto-migration.
- `DriverAggregate.TryReleaseExact(R,T)` fenced domain guard
  (RESERVED(R,T) → AVAILABLE, identity cleared, exactly +1).
- Production DI: all four services registered scoped behind the existing
  `ConnectionStrings:DriverDatabase` gate; `/health/ready` 503 without it.

## 2. How to reproduce

Environment-only Testcontainers overrides (never committed):

```sh
docker run --rm \
  -v <repo>:/repo -v w7-nuget:/root/.nuget -v /var/run/docker.sock:/var/run/docker.sock \
  -e TESTCONTAINERS_RYUK_DISABLED=true \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal \
  -e POSTGRES_TEST_HOST=host.docker.internal \
  -e REDIS_TEST_HOST=host.docker.internal \
  -w /repo/backend mcr.microsoft.com/dotnet/sdk:10.0 bash -c "
    dotnet restore RideHailing.Backend.slnx
    dotnet build RideHailing.Backend.slnx -c Release --no-restore
    dotnet test RideHailing.Backend.slnx -c Release --no-build"
```

Pinned infrastructure: `postgres:18.6`, `redis:8.10.2`,
`Testcontainers.PostgreSql/Redis 4.15.0`, EF `10.0.12`, Npgsql `10.0.3`.

Focused suites:

```sh
dotnet test tests/Driver.Tests -c Release --filter FullyQualifiedName~ReservationHistoryTests
dotnet test tests/Driver.Tests -c Release --filter FullyQualifiedName~ReleaseDriverServiceTests
dotnet test tests/Driver.Tests -c Release --filter FullyQualifiedName~GoOfflineReserveRaceTests
dotnet test tests/Driver.Tests -c Release --filter FullyQualifiedName~ReleaseConcurrencyTests
dotnet test tests/Driver.Tests -c Release --filter FullyQualifiedName~NotObservedRaceTests
dotnet test tests/Driver.Tests -c Release --filter FullyQualifiedName~HistoryMigrationTests
```

## 3. Release / ABA matrix (final DB rows are the oracle)

| Sequence | Outcome | Final DB |
|---|---|---|
| Release exact (R,T) | `Released`, v+1 | AVAILABLE v+1, identity NULL, history released + reason |
| Release wrong R | `StaleReservationConflict(stale-reservation)` | RESERVED(R1) unchanged |
| Release same R wrong T | `StaleReservationConflict(trip-mismatch)` | RESERVED(R1,T1) unchanged |
| Release replay | `ReplayAlreadyReleased`, version frozen | released_at/reason unchanged (single completion) |
| ABA: R1 → release → R2 → late R1 | `StaleReservationConflict` | RESERVED(R2,T2) at R2 version; R2 active; R1 released |
| Dual concurrent Release(R1) | 1 × Released + 1 × ReplayAlreadyReleased | one transition, one increment |
| Release on AVAILABLE, no history | `NotApplicable(not-reserved)` | unchanged |
| Release contradictory history | loud `InvalidOperationException` | unchanged, never auto-healed |

## 4. GoOffline race matrix

| Schedule | Winner | Loser | Final DB |
|---|---|---|---|
| GoOffline locks first (gated) | OFFLINE v+1 | Reserve → `NotAvailable(OFFLINE)`, no history R | OFFLINE v+1 |
| Reserve locks first (gated) | RESERVED(R,T) v+1 + history | GoOffline → `NotAvailable(RESERVED)` | RESERVED(R,T) v+1 |
| True race ×3 (start gate) | exactly one at v+1 | canonical conflict, no side write | matches winner |
| Stale GoOffline expectedVersion | — | `VersionConflict`, no mutation | AVAILABLE unchanged |
| Already OFFLINE | `AlreadyOffline`, no increment | — | OFFLINE unchanged |
| GoOffline on RESERVED | `NotAvailable`, no detach/release | — | RESERVED(R) + active history intact |

## 5. History-uniqueness proof

- Fresh reserve inserts history(R,D,T,active) atomically with the driver
  row; exactly one history row per committed reservation.
- Released R reused on same D (even with current version) →
  `DifferentReservationConflict(already-consumed)`; row stays AVAILABLE.
- Same R on another driver → `DifferentReservationConflict` via history
  evidence (`reservation-identity-unique` — same token for pre-check and
  post-collision paths, so timing never changes the observable outcome).
- Same R contradictory T → `contradictory-trip-binding`, never replay.
- Concurrent same-R cross-driver race: history PK arbitrates; loser rolls
  back whole (driver AVAILABLE v0, no loser history), stable unique token,
  never `ReplaySuccess`.
- Coherence contradictions (current-without-history, active-history with
  AVAILABLE row, current-but-historically-released) are loud
  `InvalidOperationException`, never fabricated truth.
- Atomicity (temporary CHECK fault injection, always removed): driver-UPDATE
  failure → no history survives; history-completion failure → driver stays
  RESERVED. Real rollback, both directions, reserve and release.

## 6. Query / NOT_OBSERVED proof

- Current + active history → `CurrentlyOwned`; exact released history →
  `HistoricallyReleased` (even with a newer R2 current); other owner →
  `CurrentlyOwnedByOther`; wrong D/T for a known R →
  `ContradictoryIdentity`, never success.
- Gated race: query during another transaction's UNCOMMITTED reserve →
  `NotObserved`; same query after commit → `CurrentlyOwned`.
  `NotObserved` is documented non-terminal and must not advance Slice 2.
- No lookup mutates (version frozen, no history written).

## 7. Observed results (final code)

| Suite | Result |
|---|---|
| Driver.Tests (W4 + W6 + W7 Slice 1) | 207/207 PASS |
| Matching.Tests (W5) | 159/159 PASS |
| Trip.Tests | 11/11 PASS |
| Messaging.Tests | 10/10 PASS |
| Security.Tests | 13/13 PASS |
| Gateway/Identity/Payment/Notification | 2+2+2+1 PASS |
| **Full backend total** | **407/407, 0 failures** |

- W6 contention regression preserved: Different-R N=2/10/50/100 (1 winner,
  version +1), Same-R N=10/50 (1 mutation + replays), two-driver same-trip
  (`active-trip-owned`), two-driver same-R (`reservation-identity-unique`),
  lock-wait post-commit replay/conflict, ambiguous-commit → replay. Two
  legacy fixtures adjusted narrowly to seed the REQUIRED history row
  alongside their raw RESERVED write (business assertions unchanged).
- Race suites repeat 3 controlled times in-test with fresh identities;
  standalone rerun of all race suites green (18/18).
- `docker compose config` valid; `git diff --check` clean; Driver production
  references unchanged (no new ProjectReference, no new package pins);
  no committed secrets; zero skipped tests.
- First-attempt failures fixed and rerun (never hidden): seed-clock vs
  container-clock CHECK ordering in two test setups, missing explicit
  connection open on the fresh collision-classification context, and query
  precedence (history-contradiction now precedes other-owner).

## 8. Known future integration dependencies (all PENDING, none fabricated)

- Member A Trip epoch/cancellation contract: PENDING.
- Member A Trip-side review of reservation/release/query semantics: PENDING.
- Member C internal auth/transport: PENDING.
- Slice 2 (B-W07-04…B-W07-08: Matching IN_FLIGHT/UNKNOWN, reconciliation
  worker, remote DriverApiClient calls): explicitly NOT implemented.

## 9. Coordinated W6 → W7 Driver deployment (F-MEDIUM-01 closure, docs-only)

This Slice 1 artifact is a **coordinated writer cutover, not a
zero-downtime mixed-version migration**. The W6 and W7 Driver binaries
must never write concurrently against the same database. This section
changes no production behavior.

Actual incompatibility (verified against source):

- W6 `ReserveDriverService` at `f74861d` writes only the current
  `drivers` row (`AVAILABLE → RESERVED(R,T)`); it never inserts
  `driver_reservation_history` (zero history references in the
  committed implementation).
- W7 `ReserveDriverService` writes **both** the history row
  (`INSERT INTO driver_reservation_history`) **and** the current
  driver row (`UPDATE drivers`) inside one Driver-local transaction,
  and fails loudly when a current `RESERVED(R,T)` row lacks its
  matching active history row.
- W7 `AddDriverReservationHistory` creates `driver_reservation_history`
  (`PK_driver_reservation_history`) and backfills one active history
  row per existing valid W6 `RESERVED(R,T)` row.
- W7 `ReleaseDriverService` requires the current `RESERVED(R,T)` row
  plus the matching active history row before completing both writes
  atomically; `QueryReservationOutcomeService` reports
  current/history contradictions as `ContradictoryIdentity`.
- `Driver/Program.cs` performs **no auto-migration at startup**:
  tests migrate explicitly and deployment migration strategy belongs
  to the established deployment mechanism.

### 9.1 Unsafe order A — migrate while W6 writers remain active: NOT PERMITTED

```text
W7 migration creates/backfills history.
Old W6 binary continues ReserveDriver and commits
  Driver RESERVED(R,T) without history R.
New W7 binary later reads R.
```

Consequence: the current driver row and the history table are
inconsistent. W7 replay/release/lookup for that R fails loudly
(`InvalidOperationException` on reserve/release paths,
`ContradictoryIdentity` on the query path). The history table does
**not** automatically intercept or repair old W6 writes. This is not
a permitted mixed-version write state.

### 9.2 Unsafe order B — deploy W7 binary before migration: NOT PERMITTED

```text
New W7 ReserveDriver tries inserting history.
History table does not exist.
```

Consequence: schema error / operation failure (`42P01`-class loud
failure, never a business outcome). Production application startup
does **not** automatically run migrations, so deploying the binary
first does not create the table.

### 9.3 Safe coordinated rollout

```text
STEP 1 — QUIESCE. Stop admitting new Driver mutations through W6.
Drain or terminate all in-flight W6 Driver write operations safely.
Prevent any old W6 binary from resuming writes during
migration/deployment. Do not rely only on a load balancer removing
one instance if other old writers remain active.

STEP 2 — VERIFY QUIESCENCE. Confirm no old W6 Driver writers are
running or able to reconnect and write. Confirm the deployment
window has exclusive writer-version control. Preserve the Driver DB
state and the approved backup/recovery procedure.

STEP 3 — MIGRATE. Apply the reviewed W7 Driver EF migration through
the established deployment mechanism. Migration must complete
successfully. No production auto-migration. No application traffic
may resume yet.

STEP 4 — VERIFY BACKFILL. For each existing valid W6 RESERVED(R,T)
row, verify a matching active history R exists
(history.driver_id = driver id, history.trip_id = current trip id,
history.released_at IS NULL), with driver status/version/R/T
unchanged and no contradictory active history. See §9.4.

STEP 5 — DEPLOY NEW CODE. Start only the W7 Driver binaries against
the migrated schema. Ensure all old W6 writers remain disabled. Do
not reopen traffic based merely on process liveness or presence of
a connection string.

STEP 6 — CANARY VERIFICATION. Using authorized deployment/test
fixtures, verify the W7 path can Reserve → Query CurrentlyOwned →
Release → Query HistoricallyReleased, and that same-R replay plus
stale-release fencing preserve version/ownership invariants.

STEP 7 — RESUME. Re-enable Driver mutation traffic only after schema
verified, new binaries deployed, all old writers excluded,
coherence checks pass, and canary checks pass.
```

### 9.4 Backfill verification (read-only, aggregate counts)

Table/column names below match the actual schema (`drivers`:
`driver_id, status, version, reservation_id, reserved_trip_id,
updated_at`; `driver_reservation_history`: `reservation_id,
driver_id, trip_id, reserved_at, released_at, release_reason,
version_at_reserve`). Run as a deployment operator with read access;
no write SQL is needed. Prefer counts over raw identifiers; no
credentials are embedded here.

```sql
SELECT COUNT(*) AS reserved_without_active_history
FROM drivers AS d
LEFT JOIN driver_reservation_history AS h
  ON h.reservation_id = d.reservation_id
 AND h.driver_id = d.driver_id
 AND h.trip_id = d.reserved_trip_id
 AND h.released_at IS NULL
WHERE d.status = 'RESERVED'
  AND h.reservation_id IS NULL;
```

Expected: `0`.

```sql
SELECT COUNT(*) AS active_history_without_current_owner
FROM driver_reservation_history AS h
LEFT JOIN drivers AS d
  ON d.driver_id = h.driver_id
 AND d.status = 'RESERVED'
 AND d.reservation_id = h.reservation_id
 AND d.reserved_trip_id = h.trip_id
WHERE h.released_at IS NULL
  AND d.driver_id IS NULL;
```

Expected: `0`.

A clean verification result proves the quiesced database is coherent;
it does **not** prove old writers may safely restart. They cannot —
any post-verification W6 write would recreate the §9.1 inconsistent
state.

### 9.5 Timestamp and backfill provenance

Backfill copies the existing W6 row's stored `updated_at` value into
`history.reserved_at` for each active reservation; it does not invent
a new clock reading. The W6 implementation sets `updated_at` as part
of its reservation UPDATE inside the reserving transaction, so for
rows reserved through the W6 production API the stored value is the
stored reservation-update timestamp (not a separately proven physical
COMMIT instant). W6 had no production ReleaseDriver API, so valid
backfilled rows remain active (`released_at IS NULL`); no released
history is invented for states W6 could not produce.

### 9.6 Downgrade policy: EF Down is NOT a production downgrade

The generated migration `Down` method (drop `driver_reservation_history`)
works for test/schema reversal. It is **not** equivalent to a safe
production application downgrade. Once W7 has accepted new
reservations and releases, the history table holds consumed
reservation identities and release evidence required for
anti-resurrection, release replay, and historical reconciliation.
Dropping it destroys that evidence, and an old W6 binary cannot
enforce W7 cross-generation uniqueness. Therefore **downgrading W7 →
W6 after W7 writes is UNSUPPORTED / DESTRUCTIVE** without an
explicitly designed and verified recovery or restoration procedure.
Do **not** run migration `Down`, restart W6, and resume production
traffic as a rollback plan. Preferred direction: stop writes,
preserve evidence/state, and use the organization's verified
consistent application+database restoration procedure, or apply a
reviewed forward fix. Do not restart W6 against an arbitrary post-W7
database state. No backup/restore command is invented or promised
here.

### 9.7 Failure handling during rollout

- Migration fails → keep mutation traffic quiesced; do not reopen W6
  traffic; investigate under the established deployment mechanism.
- Backfill verification fails (either count nonzero) → keep quiesced;
  do not drop history and do not fabricate missing history rows
  without authoritative evidence. A missing history row for a current
  `RESERVED(R,T)` row means the database does not prove that R was
  ever durably reserved for that binding; inventing one could mask an
  old-writer intrusion (§9.1) or corrupt fencing. Investigate exact
  current ownership and transaction evidence under a separately
  reviewed, data-preserving recovery procedure.
- W7 canary fails → keep quiesced; do not fall back to W6 writers.
- An old W6 writer is discovered during/after migration → stop it,
  keep traffic quiesced, re-verify §9.4 from a quiesced state, and
  recover through a reviewed procedure. Never silently treat the
  resulting state as coherent business data.

### 9.8 Readiness limitation

`/health/live` reports process bootstrap; `/health/ready` reports
required `ConnectionStrings:DriverDatabase` configuration presence
(503 without it). Neither proves the migration was applied, the
backfill is complete, old W6 writers are absent, or
driver/history coherence is valid. Rollout requires the explicit
DB/coherence checks (§9.4), writer-exclusion checks (§9.3 steps
1–2), and canary checks (§9.3 step 6). Production health endpoints
are unchanged by this docs-only repair.

### 9.9 Rollout checklist answers

```text
D1  Can W6 writers run during/after W7 migration? NO.
D2  Can W7 writers run before history migration? NO.
D3  Must in-flight old writes be drained? YES.
D4  Is history backfill verified before traffic resumes? YES.
D5  Are old W6 writers excluded after deployment? YES.
D6  Does readiness alone prove schema compatibility? NO.
D7  Does EF migration Down imply production-safe downgrade? NO.
D8  Can consumed reservation history be dropped safely after W7 releases? NO.
D9  Does rollout require coordinated writer cutover? YES.
D10 Does this repair change production behavior? NO.
```
