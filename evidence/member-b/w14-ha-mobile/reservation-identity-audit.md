# W14 reservation identity audit (B-W14-04)

Date: 2026-11-21. Source `8d4f596`; W14 test delta is evidence-only (two test
additions). Stable identity under test: `TripId`, `MatchingRound`,
`MatchingAttempt` (ordinal + driver + reservation), `ReservationId`.

Raw: `raw-results/run1/identity-and-reconciliation.log`,
`raw-results/run1/w14-identity.trx` (6/6 passed).

## Fault-window distinctions

| Fault window | Deterministic evidence | What is asserted on durable state |
|---|---|---|
| Request never committed | `MatchingBrokerRedeliveryTests` first phase (handler not returned) + claim gating tests | No receipt/round/attempt is visible; message remains unacked and can be delivered again |
| Committed, reply lost (Driver commit) | `ReservationReconciliationTests.CommitThenLostResponse_DurableR1BlocksD2_AndSameR1Reconciles` (real Driver + Matching PostgreSQL) | Attempt `UNKNOWN`; next ordinal blocked; same `R1` reconciled to `RESERVED`; one Driver history row |
| Committed, reply lost (circuit-open / unknown) | `CircuitOpenReply_StaysUnknownWithSameIdentity_AndRetryNeverMintsANewReservation` | Same identity retained; a retry never mints a new `ReservationId` |
| Message redelivered after commit | `MatchingBrokerRedeliveryTests` (real broker `Redelivered=true`) | One input/round/receipt with the original `MessageId`; zero attempts/outbox; replay ACKed |
| Consumer restarted before ACK | Same test: transport closed before ACK; reconnect consumes redelivery | Durable intake survives transport loss; no second round |
| Durable message replayed after full reservation | `Replayed_ride_requested_after_reservation_keeps_one_round_attempt_and_reservation` (real Trip/Driver/Matching hosts, PostgreSQL, Redis, RabbitMQ) | Trip stays `DRIVER_RESERVED`; one round/attempt; original `ReservationId` in Matching and Driver row |
| Reconciliation completed | `OldNotObserved_ThenOriginalCommitsAndAdvances_NegativeRetryCannotEraseHistory` (release=false/true) | Negative retry cannot erase a later committed Driver state; old attempt resolves once; loser rows unchanged |
| Old winner released, newer ON_TRIP/reserved | `OldNotObserved...` (release=true), plus W16 stale-release drill | Old cleanup resolves the old identity only; a newer binding is never released by stale evidence |

## Key assertions from the executed 6-test set

1. `Consumer_restart_before_ACK_redelivers_and_keeps_one_intake_identity`:
   - real broker redelivery flag `true`;
   - `matching_inputs = matching_rounds = matching_receipts = 1` for the trip;
   - `matching_attempts = 0`, `matching_outbox = 0`;
   - round status `PROCESSING`, no winning reservation.
2. `Replayed_ride_requested_after_reservation_keeps_one_round_attempt_and_reservation`:
   - the exact committed outbox body and `MessageId` are republished and
     delivered again (queue counters increase);
   - counts remain 1/1/1; round `WinningReservationId` and attempt
     `ReservationId` remain the original `R1`;
   - Trip returns the same `assignedDriverId`/`reservationId`;
   - Driver `/driver/state` returns the same `currentReservationId` and
     `currentTripId`.
3. `CommitThenLostResponse_DurableR1BlocksD2_AndSameR1Reconciles`:
   - Driver commit happens, response is suppressed (`TimeoutException`);
   - Matching attempt is `UNKNOWN`; `StartAsync` for the next ordinal returns
     `LocalState` (blocked), next attempt stays `READY`, next Driver stays
     `AVAILABLE`;
   - reconciliation queries the original identity and finalizes `RESERVED`
     with exactly one Driver history row and unchanged attempt identities.
4. `CircuitOpenReply...`: retry never mints a new reservation identity.
5. `OldNotObserved...` (both variants): a negative "not observed" reply cannot
   erase a later durable commit or release; uncertainty clears only when
   authoritative state is re-read.
6. `OldNotObserved... (release=true)`: the old reservation's release is exact;
   the newer binding/ON_TRIP state is untouched.

## Final authority states checked

- Matching: receipt keyed by original `MessageId`; input/round uniqueness;
  attempt status/identity; no reservation minted by intake/replay.
- Driver: current reservation + history rows; exactly one positive history per
  reservation; release/complete only by exact identity.
- Trip: state/reservation/driver unchanged by duplicate or stale evidence.
- Redis: not consulted as authority in any assertion.

## Scope limits

- The executed broker failure is a **single-node** broker restart /
  transport close, not quorum node loss in C's 3-node cluster.
- C's cluster topology remains unavailable; `CANONICAL_3NODE_IDENTITY_AUDIT:
  BLOCKED_BY_C_TOPOLOGY`.
- The two new tests use real PostgreSQL/RabbitMQ/Redis and production handlers;
  controlled HTTP fault injection (timeout suppression) remains labeled as
  controlled transport behavior, not a production network emulator.
