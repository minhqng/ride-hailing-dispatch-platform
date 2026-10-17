# Trip

Authority: Trip FSM, FareSnapshot, assignment reference, Rescue, PickupChallenge, Saga.

Database: trip_db.

Dependencies: BuildingBlocks only; never another deployable service.

Owner: A. Deferred: all lifecycle behavior.

## W7 cancellation contract

`POST /rides/{tripId}/cancel` accepts `{ "expectedVersion": 1 }` from an authenticated Rider.
The Trip id is the stable cancellation identity. A replay of CANCELLED succeeds even with the original version.
Conflict means refresh the resource; UNKNOWN/503 means refetch this same Trip, never create another ride.

| State | Cancel | Driver release | Payment void |
| --- | --- | --- | --- |
| MATCHING | CANCELLED | Late confirmed reservation becomes cleanup | No known authorization |
| DRIVER_RESERVED | CANCELLED | Exact retained reservation | No known authorization |
| DRIVER_ACCEPTED | CANCELLED | Exact retained reservation | Late authorization requires reconciliation |
| READY_TO_START | CANCELLED | Exact retained reservation | Exact authorization operation key |
| RECOVERING | Conflict; rescue policy owns progress | Existing rescue lineage | Existing rescue lineage |
| IN_PROGRESS | Conflict; start is the point of no return | No pre-start release | No pre-start void |
| CANCELLED | Replay | Preserve obligation | Preserve obligation |
| COMPLETED / MATCH_FAILED | Conflict | Preserve terminal state | No new cancel effect |

Trip and `trip_cleanup_intents` commit atomically. Late confirmed reservations on CANCELLED/MATCH_FAILED
persist an idempotent exact obligation without changing the Trip version or assignment. Migration backfills
retained terminal identities. The table is an observable pending-work ledger; W7 does not claim a running
Saga/Outbox cleanup dispatcher. B must release by tripId + reservationId; a newer reservation must survive.
