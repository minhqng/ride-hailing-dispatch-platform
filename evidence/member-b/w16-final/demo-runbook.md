# Member B live demo runbook

Purpose: one operator can run the canonical B demonstration end to end without
A/C taking control. Two lanes are provided: a **real local service lane** for an
interactive demo and a **deterministic harness lane** for reproducibility. The
human rehearsal itself remains pending until actually performed.

## 0. Prerequisites

- Docker Desktop running (Linux containers), .NET SDK 10.0.4xx, PowerShell/Git
  Bash, Python 3.
- Worktree/branch: W15 source `e97dbaa` (or the W16 checkpoint descendant).
- No production credentials are used. All databases/queues are disposable.
- Versions: PostgreSQL 18.6, Redis 8.10.2, RabbitMQ 4.3.6-management.
- `adb` is not required; device proof is a separate team step.

## 1. Deterministic harness lane (5–10 minutes)

```bash
cd backend

# Contention: exactly one winner, N-1 typed conflicts, one active reservation
TESTCONTAINERS_RYUK_DISABLED=true dotnet test \
  tests/Driver.Tests/Driver.Tests.csproj -c Release \
  --filter "FullyQualifiedName~E01_ContentionCurve_ExactlyOneWinner_AtEveryLevel"
# raw JSON appears under the configured W13_EVIDENCE_DIR/contention/raw-results

# UNKNOWN: driver commit, response suppressed, UNKNOWN, next blocked, same R resolves
TESTCONTAINERS_RYUK_DISABLED=true dotnet test \
  tests/DriverMatching.Integration/DriverMatching.Integration.csproj -c Release \
  --filter "FullyQualifiedName~CommitThenLostResponse_DurableR1BlocksD2_AndSameR1Reconciles"

# Stale release: late cleanup cannot release a newer reservation
TESTCONTAINERS_RYUK_DISABLED=true dotnet test \
  tests/Driver.Tests/Driver.Tests.csproj -c Release \
  --filter "FullyQualifiedName~LateCompensationCannotReleaseANewerReservationOrRewriteHistory"

# Progressive deterministic fixture (writes fixtures/raw results when set)
W13_EVIDENCE_DIR="<path>" TESTCONTAINERS_RYUK_DISABLED=true dotnet test \
  tests/Matching.Tests/Matching.Tests.csproj -c Release \
  --filter "FullyQualifiedName~M01_M05_FrozenDatasets_NearestOnly_Versus_Progressive"
```

Each command prints the assertion failure if the invariant breaks; exit 0 is
only a first gate—inspect the test output and raw JSON/database assertions.

## 2. Real local service lane (interactive)

### 2.1 Boot the isolated integration stack

```bash
# From the repo root; requires an untracked .env with test-only secrets.
docker compose -p ride-hailing-mobile-integration \
  -f compose.yaml -f compose.integration.yaml \
  up -d --build postgres redis rabbitmq trip driver matching gateway
```

Wait for all services to report healthy; the Matching intake/executor and
relay are opt-in via the integration overlay.

### 2.2 Seed D1 and inspect the projection

```sql
-- Driver DB (example; use your .env values)
INSERT INTO drivers (driver_id, status, version, created_at, updated_at, session_epoch)
VALUES ('demo-D1', 'AVAILABLE', 0, now(), now(), 0);
```

- Go online through the Driver API with a fresh location (or seed the projection
  in a controlled demo), then:
```bash
redis-cli HGETALL driver:demo-D1
redis-cli GEOPOS drivers:geo demo-D1
```
Show that Redis holds a projection: status, version, captured-at, coordinates.

### 2.3 Run Matching

Create a ride as a Rider via Trip `POST /rides`, or publish a `RideRequested`
envelope to `ride.commands.v1` with routing key `ride.requested`. Watch:
```sql
SELECT trip_id, matching_round, status FROM matching_rounds ORDER BY created_at DESC;
SELECT ordinal, driver_id, reservation_id, status FROM matching_attempts ORDER BY created_at DESC;
```
Show Trip `assignedDriverId`/`reservationId` and Driver row status RESERVED.

### 2.4 Force contention

Use the N-contender test lane (section 1) or issue N concurrent reserve calls
from a small script against the same AVAILABLE Driver with distinct reservation
IDs and expected version 0. Show: one `RESERVED` row, one active history row,
N−1 typed conflicts, no phantom assignment.

### 2.5 Force timeout-after-commit

Use the `CommitThenLostResponse...` test (deterministic) or, in a controlled
Demo environment, arm the fault point that suppresses the Driver reply after
commit. Show:
- Matching attempt `UNKNOWN` with the same `ReservationId`;
- `StartAsync` for the next ordinal blocked; next Driver still AVAILABLE;
- reconciliation queries the exact identity and finalizes `RESERVED`;
- one Driver history row; Trip assignment remains one.
Do **not** call UNKNOWN a rejection.

### 2.6 Inspect PostgreSQL final state

```sql
-- Driver DB
SELECT driver_id, status, version, reservation_id, reserved_trip_id FROM drivers;
SELECT reservation_id, trip_id, released_at, completed_at FROM driver_reservation_history;
-- Matching DB
SELECT trip_id, matching_round, status, winning_reservation_id FROM matching_rounds;
SELECT trip_id, matching_round, ordinal, driver_id, reservation_id, status FROM matching_attempts;
-- Trip DB
SELECT trip_id, state, assigned_driver_id, reservation_id FROM trips;
```

Check: one active reservation per Driver; no duplicate current assignment; all
UNKNOWN attempts either RESERVED or still UNKNOWN with no successor tried; the
same ReservationId end to end.

### 2.7 Explain one performance result

Use E01: at N=100, p95 ~0.59–0.66 s on this host with one winner/99 conflicts
and zero violations. Clarify it is row-lock queueing on one Driver, not
fleet-wide throughput; or use E02: 50 req/s p95 ~9 ms on the authenticated
internal reserve API, not full CreateRide latency.

## 3. What to say if something is unavailable

- No C 3-node cluster: say quorum tolerance is **not tested**; B evidence is
  single-node/transport failure only.
- No physical device: say device/API 36 tests are **not run**; JVM contract
  tests pass.
- No team release tag: say validate on the local frozen checkpoint; release
  proof remains pending.
- UNKNOWN: say the outcome is unresolved, not rejected; the next candidate is
  blocked until authoritative reconciliation.
