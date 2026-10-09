# Member B — W6 Reservation Guard / Single-Writer Contention Evidence

**Branch:** `feature/B-W06-reservation-guard` (from exact W5 `ab9f8f2e3600ec4bf6bf1fedc50df60e3033218e`)
**Worktree:** sibling `D:/ride-hailing-dispatch-W6` (UNCOMMITTED — pending fresh independent review)
**Scope:** B-W06-01…B-W06-11 — one Driver-owned `ReserveDriver` application primitive,
real PostgreSQL row locking, reservation identity fencing, N-way concurrency proof.

## 1. What was built

- Driver-owned `drivers` table + `AddDriverReservationGuard` migration
  (PK, `UNIQUE(reservation_id)`, partial `UNIQUE(reserved_trip_id)`
  over `RESERVED/ON_TRIP`, 3 CHECKs, scoped Down).
- `ReserveDriverService`: `BEGIN READ COMMITTED` + one-row `SELECT … FOR UPDATE`
  via a dedicated parameterized `NpgsqlCommand` in the same EF transaction,
  fresh-locked-row decision precedence (NotFound → Replay → contradictory →
  different-R → NotAvailable → VersionConflict → reserve v+1 exactly once),
  narrow 23505/taxonomy mapping, post-commit deferred-projection seam.
- Production DI in `Driver/Program.cs` (resolvable only with
  `ConnectionStrings:DriverDatabase`; `/health/ready` 503 without it) +
  minimal compose wiring for the driver service.
- No Redis authority, no fabricated location/session, no W7/W8 behavior.

## 2. How to reproduce

Environment-only Testcontainers overrides (never committed):

```sh
docker run --rm \
  -v <repo>:/work -v /var/run/docker.sock:/var/run/docker.sock \
  -e TESTCONTAINERS_RYUK_DISABLED=true \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal \
  -e POSTGRES_TEST_HOST=host.docker.internal \
  -e REDIS_TEST_HOST=host.docker.internal \
  -w /work/backend mcr.microsoft.com/dotnet/sdk:10.0 bash -c "
    dotnet restore RideHailing.Backend.slnx
    dotnet build RideHailing.Backend.slnx -c Release --no-restore
    dotnet test RideHailing.Backend.slnx -c Release --no-build"
```

Pinned infrastructure: `postgres:18.6`, `redis:8.10.2`,
`Testcontainers.PostgreSql/Redis 4.15.0`, EF `10.0.12`, Npgsql `10.0.3`.

Focused suites:

```sh
dotnet test tests/Driver.Tests -c Release --filter FullyQualifiedName~ReserveDriverConcurrencyTests
dotnet test tests/Driver.Tests -c Release --filter FullyQualifiedName~ReserveDriverLockWaitTests
dotnet test tests/Driver.Tests -c Release --filter FullyQualifiedName~W5LedgerHarnessTests
dotnet test tests/Driver.Tests -c Release --filter FullyQualifiedName~StaleRedisProofTests
```

## 3. Contention matrix (final DB row is the oracle)

| Scenario | N | Winners | Conflicts/Replays | Final DB |
|---|---:|---|---|---|
| Different R, same driver | 2/10/50/100 | 1 | n−1 `DifferentReservationConflict` | RESERVED, version +1 |
| Same R/T, same driver | 10/50 | 1 mutation | 1 Reserved + (n−1) ReplaySuccess | version +1, identity stable |
| Same R sequential replay | 2 calls | 1 | 1 replay, no 2nd write | version unchanged after replay |
| Same R, contradictory T | 2 calls | 1 | `contradictory-trip-binding`, never replay | original R/T intact |
| Stale expectedVersion | 1 | 0 | `VersionConflict`, no mutation | AVAILABLE unchanged |
| OFFLINE / ON_TRIP | 1 each | 0 | `NotAvailable`, no mutation | unchanged |
| Driver missing | 1 | 0 | `NotFound` | n/a |
| Redis stale AVAILABLE | 1+ | 0 second owners | conflict, then original replays | R1/T1, version unchanged |
| Two drivers, same trip | 2 | 1 | `active-trip-owned` (narrow) | exactly one active owner |
| Two drivers, same R | 2 | 1 | `reservation-identity-unique` (narrow) | exactly one owner, loser clean |

Each load-bearing race repeats 3 controlled times with fresh identities
(loops inside the test); first-attempt failures are reported, never
retried-until-green.

## 4. Lock-wait proof

Actor A holds `AVAILABLE v` via `FOR UPDATE`; actor B (production path)
is observed waiting via `pg_locks` (`NOT granted` — row waits surface as
transaction-id waits, not relation waits), then A commits `RESERVED R1/v+1`:
B with R2 → `DifferentReservationConflict`; B with R1/T1 → `ReplaySuccess`.
No stale-AVAILABLE decision, no timing-threshold assertions.

## 5. W5 ledger harness (test-only boundary)

Real `MatchingRoundService` persists a canonical round; `Attempts[0]`
(driverId/tripId/reservationId/observedDriverVersion) feeds
`ReserveDriverService` verbatim — snapshot JSON never read, no new
reservationId minted, Matching rows stay `PROCESSING/READY`. The only
cross-service touchpoint is this test file (aliased `MatchingSvc`
reference); production services reference nothing outside BuildingBlocks
(CI service-isolation check green).

## 6. Results (final code, `dotnet test RideHailing.Backend.slnx -c Release`)

| Suite | Result |
|---|---|
| Driver.Tests (W4 FSM/projection/Redis + W6 reservation) | 116/116 PASS |
| Matching.Tests (W5 ranking/ledger/concurrency/DI) | 159/159 PASS |
| Trip.Tests | 11/11 PASS |
| Messaging.Tests | 10/10 PASS |
| Security.Tests | 13/13 PASS |
| Gateway/Identity/Payment/Notification | 2+2+2+1 PASS |
| **Full backend total** | **316/316, 0 failures** |

- `docker compose config` valid; driver `ConnectionStrings__DriverDatabase`
  wired (driver_app only); all ports loopback.
- Service isolation check green; no new package pins; `git diff --check` clean.
- W7/W8 exclusion audit: all NO (see final report §Z).

## 7. Field mapping (persisted row ↔ aggregate ↔ outcome ↔ W4 projection)

| `drivers` row | `DriverAggregate` | Outcome carries | W4 projection input |
|---|---|---|---|
| `driver_id` (PK) | `DriverId` | `DriverId` | meta key member |
| `status` | `Status` | `NotAvailable` reason / refresh status | `derivedStatus` (only with valid location — W6 never sends) |
| `version` | `Version` (v → v+1 once) | `Reserved/ReplaySuccess.Version`, `VersionConflict.CurrentVersion` | `aggregateVersion` (only with valid location — W6 never sends) |
| `reservation_id` | `ReservationId` (set by fenced `TryReserve(R,T)`) | `ReservationId` / conflict reasons | not a projection field |
| `reserved_trip_id` | `ReservedTripId` | `TripId` | not a projection field |
| `created_at/updated_at` | n/a (persistence metadata) | n/a | `capturedAt` comes from location samples, never these |

W6 projection seam is explicitly `Deferred` (no authoritative location
exists, so no valid W4 command can be issued and none is fabricated).

## 8. Repeatability log

- Contention suites (`DifferentReservations` N=2/10/50/100,
  `SameReservation` N=10/50, trip/reservation uniqueness) loop 3× with
  fresh identities inside each test; standalone reruns all green.
- One full-suite N=100 timeout observed under whole-solution load on
  Docker Desktop (2-min watchdog fired; no wrong-winner state — the run
  contributed no reservation corruption, and standalone reruns pass in
  seconds). Harness changed from thread-blocking `Barrier` to an async
  start gate so runner thread starvation cannot masquerade as database
  behavior; watchdogs kept bounded, never raised to force green.
- Environment-only Testcontainers overrides documented in §2; nothing
  committed; no production code differs between test and prod paths
  (same SQL, same precedence, same taxonomy).
