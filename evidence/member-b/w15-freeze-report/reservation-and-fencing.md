# Reservation identity and fencing (B-W15-05)

Source: `MatchingAttemptClaimService`, `MatchingReservationExecutionService`,
`RideRequestedIntakeService`, `ReserveDriverService`, `ReleaseDriverService`.

## 1. Identity tuple

Every logical reservation binds:

```text
TripId            — Trip-owned lifecycle identity
MatchingRound     — Matching-owned round (0, 1, ...)
MatchingAttempt   — dense ordinal within the round
ReservationId     — Driver-owned reservation identity, frozen at claim creation
DriverId          — exact candidate
ExpectedVersion   — observed Driver aggregate version at attempt creation
```

`matching_attempts` stores the tuple; `driver_reservation_history` stores the
positive `(DriverId, TripId, ReservationId, matchingRound)` lineage; the Trip
row stores the current `(assignedDriverId, reservationId)`. No layer invents a
new identity during retry/reconciliation.

## 2. Claim fencing

`TryClaimAsync` executes inside one transaction:

1. `SELECT ... FROM matching_rounds WHERE trip_id=$1 AND matching_round=$2 FOR
   UPDATE` and require `PROCESSING`;
2. load all attempts in ordinal order and require a dense ledger;
3. require the target ordinal is `READY`; reject if any attempt is
   `IN_FLIGHT`, `UNKNOWN` or `RESERVED`, or if a predecessor is not
   conclusively `REJECTED`;
4. `UPDATE matching_attempts SET status='IN_FLIGHT' ... WHERE ... AND
   status='READY'` and require `affected == 1`;
5. commit. A partial-unique index (`UX_matching_attempts_round_claim`) defends
   the same invariant at the schema level.

The round-row lock orders all claim/uncertainty/finalization writes for one
round. UNKNOWN blocks the next candidate even if a late decision arrives: a
successor cannot be claimed until the uncertain attempt is resolved.

## 3. Finalization fencing

`FinalizeAsync` locks the round, verifies the exact attempt identity
(driver/reservation/observed version) and the same `updated_at` snapshot used
before the authority call, then applies a guarded update:

```sql
UPDATE matching_attempts SET status = <next>
WHERE trip_id=... AND matching_round=... AND ordinal=...
  AND driver_id=... AND reservation_id=...
  AND observed_driver_version=... AND status=<snapshot status>
  AND updated_at=<snapshot updated_at>
```

`affected != 1` is a loud invariant error. RESERVED/REJECTED are terminal and
are never downgraded; a stale observation cannot overwrite a newer decision.
On RESERVED, the round and stage close in the same transaction; progress/outbox
facts carry the new workflow revision.

## 4. Exact release and stale-release timeline

Release semantics are exact-identity, not "current-by-driver". Example:

```text
t0  Driver D, version 1: RESERVED by R1/T1
t1  exact release(R1,T1): D AVAILABLE, version 2, history R1 released
t2  reserve(R2,T2): D RESERVED, version 3, history R2 active
t3  late cleanup for (R1,T1) arrives
      -> history shows R1 released
      -> row's current ReservationId is R2 (different binding)
      -> ReleaseDriverOutcome.StaleReservationConflict("stale-reservation")
      -> R2/T2 and version 3 untouched; no second release row; no ON_TRIP release
```

If D had advanced to ON_TRIP on R2, the stale release still cannot release it;
the guarded update requires `status='RESERVED'` and the exact binding. A replay
of an already-released reservation is idempotent; it cannot resurrect the old
reservation or release a newer one.

Verified by `DriverCompensationTests.LateCompensationCannotReleaseANewerReservationOrRewriteHistory`
(real PostgreSQL) and the W16 stale-release drill.

## 5. Round/rescue sequencing

- A new ordinary round N+1 is admitted only as a canonical re-entry: the
  message must name the released winner of round N (`SourceReservationId`);
  intake checks the prior round's status and exact reservation, and waits if
  the prior round is not visible yet (retryable, not a silent conflict).
- Replacement/Rescue intake additionally requires authenticated Trip authority
  permission and an observed exact cleanup of the superseded attempt, all
  before the local transaction commits.
- An old Rescue round cannot be resurrected: later-round existence and
  `superseded`/`stale` evidence prevent an old result from becoming current.
- Matching failure is Trip-owned `MATCH_FAILED`; a superseded round's
  `MatchingFailed` cannot advance a newer round (W10/W11 semantics preserved).

## 6. Invariant-to-evidence map

| Invariant | Evidence |
|---|---|
| one active reservation per Driver | E01 contention; Driver row/history uniqueness; real PostgreSQL |
| no duplicate current Trip assignment | Trip tests (386) + integration |
| no stale MatchingRound promotion | stage ordering/revision tests (`Matching.Tests`) |
| no old action accepted as current | exact-identity claim/finalize/release tests |
| no duplicate effect after redelivery | W14 redelivery/replay tests; W13 R4 control |
| no ACK before durable commit | `ManualAckConsumer` + W14 tests |
| no stale release of newer reservation | `LateCompensation...`; stale drill |
| no ON_TRIP release | guarded release requires RESERVED + exact binding |
| no Redis authority | projection guards; authority revalidation |
