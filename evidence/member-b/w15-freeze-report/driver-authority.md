# Driver authority, FSM and OCC (B-W15-03)

Source: `backend/src/Services/Driver` at W14 checkpoint `caced235` (source tree
identical to the W12/W13-reviewed code; W14 added tests/harness only).

## 1. Authority statement

PostgreSQL is the only authority for Driver state and reservation identity. The
service exposes reserve/release/query/start/complete through authenticated
endpoints, owns the `drivers`, `driver_reservation_history`,
`driver_reservation_decisions` and `driver_outbox` tables, and never writes
another service's database. Matching reaches Driver only through the
authenticated HTTP authority; Redis and broker events are never required to
decide a reservation.

## 2. Driver FSM (legal transitions)

`DriverAggregate` (`backend/src/Services/Driver/Domain/DriverAggregate.cs`)
enforces:

```text
OFFLINE --goOnline(valid/fresh location)--> AVAILABLE
AVAILABLE --goOffline--> OFFLINE
AVAILABLE --reserve(R, T)--> RESERVED       (R=ReservationId, T=TripId)
RESERVED --releaseExact(R, T)--> AVAILABLE  (exact identity required)
RESERVED --markOnTripExact(R, T)--> ON_TRIP (exact identity required)
ON_TRIP --completeExact(R, T)--> AVAILABLE  (exact identity required)
```

Illegal transitions return `false` and never mutate state. `ON_TRIP` is
reachable only after an exact reservation; release of `ON_TRIP` is not a legal
release transition (the canonical Start/Complete path owns it). The persisted
row stores `status`, `version`, `reservation_id`, `reserved_trip_id`; a
`RESERVED` row without identity is a loud invariant violation, never a
recoverable conflict.

## 3. Reserve path: why a plain SELECT-then-UPDATE is unsafe

`ReserveDriverService` performs, in one `READ COMMITTED` transaction:

1. a transaction-scoped advisory lock keyed by the proposed `ReservationId`
   (`ReservationDecisions.LockAsync`), and a row-idempotency check of prior
   decisions/history;
2. a parameterized locking read:
   `SELECT ... FROM drivers WHERE driver_id = $1 FOR UPDATE`;
3. validation against the locked row (status/version/reservation/trip);
4. a guarded write:
   `UPDATE drivers SET status='RESERVED', reservation_id=$2, reserved_trip_id=$3,
   version=$4, updated_at=$5 WHERE driver_id=$6 AND status='AVAILABLE'
   AND version=$7`;
5. an exact `affected == 1` assertion (any other cardinality throws);
6. history insert with the exact identity, then commit; Redis projection is
   refreshed only after commit.

A naive `SELECT status/version` followed later by an unconditional `UPDATE`
is unsafe under contention: two callers can read the same AVAILABLE row/version
and both write, overwriting one reservation or leaving a Driver "reserved" by
two trips. Even a conditional UPDATE without a locked read can misclassify
conflicts or lose identity between validation and write. The actual design uses
both a row lock (serializing writers) and a status/version predicate with a
cardinality assertion (defense in depth), so exactly one caller transitions
`AVAILABLE -> RESERVED`; all others receive typed conflicts
(`different-reservation`, version mismatch, already reserved, etc.).

`affected_rows = 0` on the guarded write means the preconditions observed under
the lock no longer hold (or the write is wrong); the service treats it as a
loud invariant violation rather than a silent conflict, because the lock should
make it impossible. Rejections are recorded as durable
`driver_reservation_decisions` without minting a reservation or bumping the
Driver version; positive history is never rewritten as a never-committed
decision.

## 4. Release and lifecycle fencing

`ReleaseDriverService` locks the Driver row, then:

- validates the exact `(DriverId, TripId, ReservationId)` binding and expected
  lineage/version;
- for a current `RESERVED` row under the same binding, applies
  `TryReleaseExact(R, T)` and the guarded
  `UPDATE ... WHERE status='RESERVED' AND reservation_id=$5 AND
  reserved_trip_id=$6 AND version=$7` with `affected == 1`;
- updates exactly one active history row
  (`WHERE reservation_id=$3 AND released_at IS NULL AND started_at IS NULL
  AND completed_at IS NULL`);
- if the row is currently bound to a different/newer reservation, returns
  `StaleReservationConflict("stale-reservation")` without touching the newer
  reservation;
- if history proves the reservation was historically released, a replay is
  idempotent; a late release cannot resurrect or release a newer binding.

This is the stale-release defense: cleanup evidence is exact-identity evidence,
not "release whatever is current for this Driver".

## 5. Versioning and observable state

Every successful legal transition increments `version` exactly once; replays
preserve the version. APIs expose the version; callers must present the
expected version for lifecycle commands. Matching records
`observed_driver_version` on each attempt, so a stale observation cannot be
used to claim or release a newer reservation.

## 6. Verified evidence

- `Driver.Tests`: 380+ tests including `DriverDeterministicFaultTests`,
  `DriverCompensationTests` (`LateCompensationCannotReleaseANewerReservationOrRewriteHistory`),
  `DriverOutboxAtomicityTests`, Redis projection race tests.
- `DriverMatching.Integration`: real PostgreSQL reserve/release/reconciliation
  paths, including commit-then-lost-response and competing reconcilers.
- W14 identity set: 6/6 passing (see `../w14-ha-mobile/reservation-identity-audit.md`).
- Benchmarks: E01 contention curve (real PostgreSQL) shows one winner and
  `N-1` typed conflicts at every level; see the W13 evidence referenced in
  `performance-results.md`.

Limits: single-host Docker Desktop; in-process service for most tests; no
production network/gateway; physical mobile acceptance is separate.
