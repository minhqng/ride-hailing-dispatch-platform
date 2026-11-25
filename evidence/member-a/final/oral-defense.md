# A W16 - oral defense answer key (22 questions)

Source: `docs/05A-member-a-rider-trip-workflow.md` §20.3.
Branch `codex/member-a-w16`, base `073513d`, release commit `TBD` (2026-11-25).

This is a prepared answer key, not a record of the oral drill. A-W16-06 (drill
with B/C/D), the 3x release rehearsal and all device/two-device runs were **not
executed**. No final pass count, Core Gate green, HA or live-FCM claim is made.

Legend: **EXECUTED** = a run observed in this checkout (Reliability folder 5/5;
`PickupChallengeApiTests` 6/6 and the 397-test full suite recorded in
`w12-pickup-challenge/core-evidence-audit.md`; no TRX retained). **CODE** =
implemented source, not executed at the release commit. **NOT EXECUTED** = needs
a run/device. Working-tree runs predate commit `TBD` and are not release numbers.

| # | Question | Answer to give | Evidence / status |
| --- | --- | --- | --- |
| 1 | Why is Trip the aggregate root? | Trip is the consistency boundary for one logical ride: it owns legal transitions, terminal monotonicity, the frozen FareSnapshot, the current assignment reference and the optimistic version. Handlers request; only Trip methods validate and mutate. | `backend/src/Services/Trip/Domain/Trip.cs`; `TripAggregateTests` - CODE |
| 2 | Why can Trip not decide Driver availability? | Availability is Driver Service authority (with Redis as read model). Trip only records a reservation that B already accepted and must not infer or invent a candidate. | `Trip.cs` assignment API; `RecordDriverReservationHandler.cs` - CODE; B owns proof |
| 3 | What guarantees one Trip has one assignment? | A single assignment slot + expected `matchingRound` + optimistic version, plus the DB unique active-assignment constraint. A different reservation is rejected, not overwritten. | `RecordDriverReservationHandler.cs`; `Second_active_trip_and_stale_different_reservation_cannot_overwrite_assignment` - EXECUTED |
| 4 | What if `DriverReserved` arrives twice? | Same trip/round/driver/reservation is a canonical no-op replay; it must not advance version or duplicate the assignment. A different identity at the same slot is rejected. | `Trip.cs` replay branch; Reliability assignment test - EXECUTED |
| 5 | What if an old round result arrives? | It is fenced by the current `matchingRound`: late accept/reserve/start/release from an older round is rejected or retained only as cleanup evidence; it cannot advance or overwrite the current round. | `LateRoundZero_CannotAssignRoundOne`; `Stale_old_accept_reserve_and_release_cannot_advance_the_new_round` - CODE |
| 6 | What does `reservationId` fence? | It is the stable logical identity of one Driver reservation: assignment, release/cleanup, compensation and stale-action checks all match on the exact `(tripId, driverId, reservationId, matchingRound)`. A retry reuses it. | `Trip.cs` fences; `TripSagaIntegrationTests` - CODE |
| 7 | Why is timeout UNKNOWN? | A timeout means no positive confirmation was observed, not that the remote effect failed. Treating it as failure would create a second effect or overwrite a real assignment; UNKNOWN stays pending under the same identity. | Outbox `Unconfirmed_attempt_stays_pending_with_stable_identity`; saga release - CODE |
| 8 | Why does a Cancelled Trip sometimes still need cleanup? | Cancellation stops the ride but may leave a Driver reservation or a Saga step to release. Trip ends `CANCELLED`; exact `ReleaseReservation` compensation still runs until conclusive release evidence exists. | `CancelTripHandler.cs`; `TripSagaIntegrationTests` - CODE |
| 9 | Why is Outbox needed? | The dangerous dual write is `update Trip -> COMMIT -> publish -> crash`, which loses the event. Trip/Saga plus the `trip_outbox` row commit in one local transaction; a relay publishes later. | `backend/src/Services/Trip/Messaging/TripOutbox.cs`; `trip_outbox` migration - CODE |
| 10 | Why can Outbox publish duplicate messages? | Delivery is at-least-once. A crash after broker confirm but before the durable `PUBLISHED` mark republishes the identical `messageId`; consumers dedup before ACK. Not exactly-once. | `Confirmed_publish_before_durable_mark_republishes_same_identity_after_restart` - CODE |
| 11 | Why ACK after local commit? | ACK before the durable effect would lose the message on a crash. The consumer commits its business/dedup receipt first, then ACKs; a redelivery is then a safe replay. | Outbox/consumer ordering; docs 05A §8 - CODE |
| 12 | Why is Saga not rollback? | There is no distributed transaction to roll back. Compensation is forward work: persist an exact new intent (release), retry it, and only then reach a legal final state. | `TripSaga.cs`; `TripSagaIntegrationTests` - CODE |
| 13 | What is the physical point of no return? | The ride itself. Once Trip is `COMPLETED`, the service was consumed; payment capture cannot rewind it and must resume forward. | `Completed_trip_never_regresses_under_capture_events` - CODE |
| 14 | Why can COMPLETED coexist with CAPTURE_PENDING? | Trip state and Payment state are separate authorities. `COMPLETED + CAPTURE_PENDING/REQUIRES_REVIEW` is a valid distributed state; forward recovery settles payment under the same operation key (RHI-023). | `Trip.cs`, Payment boundary; saga tests - CODE |
| 15 | What makes Rescue different from "match again"? | Rescue supersedes the current Driver on the **same Trip** and **same frozen FareSnapshot**, revokes the old challenge, releases the exact old reservation, then opens a newer `matchingRound`. | `RescueTripHandler.cs`; `Rescue_keeps_trip_and_fare_revokes_old_challenge_and_fences_old_start` - EXECUTED |
| 16 | Why must replacement wait for old cleanup? | While the old reservation release is UNKNOWN it may still hold the Driver. Opening the next round could end with two live claims; Trip therefore stays `RECOVERING` under the same cleanup identity. | `Unknown_release_keeps_recovering_and_never_opens_the_next_round` - CODE |
| 17 | Why does Rescue keep the same FareSnapshot? | The Rider already agreed to that price for that ride. Re-quoting on Driver replacement would change the contract mid-trip (RHI-026); the frozen fare is copied unchanged. | `Trip.cs` frozen `FareSnapshot`; rescue reliability test asserts same fare - EXECUTED |
| 18 | Why does the PickupChallenge rotate/revoke? | The PIN is bound to `(tripId, matchingRound, driverId, reservationId)`. Cancel/rescue/terminal revoke it; a replacement assignment gets a new challenge, so an old PIN cannot authorize the new Driver. | `PickupChallengeService.RevokeCurrent`, `PickupChallengeFactory` - CODE; revocation asserted EXECUTED |
| 19 | Why can the old Driver not Start after Rescue? | Start requires the exact current assignment **and** the current challenge `VERIFIED`, unexpired and bound to that assignment. After the round advances the old tuple fails the fence and returns `PICKUP_VERIFICATION_REQUIRED`. | `DriverTripEndpoints.cs` Start guard; rescue reliability test - EXECUTED |
| 20 | What survives Android process death? | Only the account-scoped `activeTripId` marker (plus the session). No authoritative status booleans. On restart the Trip is refetched by ID and the screen is re-derived from the canonical snapshot. | `StartupRecoveryCoordinator.kt`, `RecoveryPreferencesRepository` - CODE; JVM tests in progress, not claimed |
| 21 | Why is notification not truth? | FCM is at-most-once and can be delayed, lost or reordered. A notification only invalidates/triggers a refetch; the canonical GET decides state. Never show "Driver arrived" from a payload alone. | `StartupRecoveryCoordinator`, Rider home refresh - CODE; live FCM NOT EXECUTED |
| 22 | Which final-state assertion proves each flagship scenario? | See the scenario table below; each row names the exact final assertion, not an intermediate log line. | Mixed: 3 EXECUTED, rest CODE |

## Q22 scenario -> final assertion

| Flagship | Final-state assertion | Evidence / status |
| --- | --- | --- |
| One assignment | Two concurrent/stale writers leave one durable assignment; old round rejected; Version consistent | Reliability assignment test - EXECUTED |
| Outbox crash | Committed intent survives; unconfirmed row stays `PENDING` with same `messageId`; only confirmed becomes `PUBLISHED` | `OutboxRetryabilityTests` - EXECUTED |
| Saga compensation | Authorization failure -> `COMPENSATING` with exact release, no void; `CANCELLED` only on conclusive release | `TripSagaIntegrationTests` - CODE |
| Ride Rescue | Same tripId + same fare; old challenge REVOKED; `matchingRound` advances only after release; old Start fails | Rescue reliability test - EXECUTED |
| Pickup PIN | Wrong PIN rejected/attempt-bounded; replay is canonical success; expired/revoked/unverified cannot Start | Reliability PIN test - EXECUTED; `PickupChallengeApiTests` - EXECUTED in working tree (6/6 per `core-evidence-audit.md`, no TRX retained) |
| Terminal monotonicity | Stale assignment/accept/start after terminal throws; state, Version, fare, driver, reservation, UpdatedAt unchanged | `TerminalMonotonicityReliabilityTests` - EXECUTED |
| Rider recovery | Marker alone never authorizes; canonical terminal clears it; unknown keeps marker and stays on a safe screen | `StartupRecoveryCoordinator` - CODE; device proof NOT EXECUTED |

## Honest gaps to say out loud

- Release commit `TBD`; no 3x rehearsal per round; no retained TRX.
- `PickupChallengeApiTests` (6/6) and the 397-test full suite are working-tree
  runs recorded in `core-evidence-audit.md`; not re-run at the release commit.
- No two-device PIN proof, no live FCM, no system-LMK process death.
- No Core Gate green, no whole-system HA, no exactly-once transport claim.
