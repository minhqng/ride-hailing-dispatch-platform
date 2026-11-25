# Member A — W15/W16 report contribution

**Release commit:** `TBD`  
**Scope:** Trip authority, assignment/idempotency, Transactional Outbox, persisted
Saga/compensation, Ride Rescue, PickupChallenge, Rider recovery/PIN.  
**Labels:** **DESIGNED** · **IMPLEMENTED** · **MEASURED** ·
**OBSERVED LIMITATION** · **FUTURE WORK**.

No release-commit test run exists yet. The runner
`scripts/test/run-a-final-rehearsal.ps1` is written but not executed, so this
chapter states **no pass counts, no latency and no Core Gate green claim**.
`TBD` is replaced only after the release commit is frozen and the rehearsal
passes.

## 1. Trip authority and FSM

**DESIGNED.** Trip is the consistency boundary for one logical ride, not a row
whose status any handler may overwrite. The aggregate owns legal transitions,
terminal monotonicity, the frozen FareSnapshot, the current assignment reference
and the optimistic version. A handler requests; only a Trip method validates and
commits.

**IMPLEMENTED.** `backend/src/Services/Trip/Domain/Trip.cs` exposes intent methods
(`StartMatching`, `RecordReservation`, `RecordDriverAccepted`,
`MarkPaymentAuthorized`, `StartRescue`, `StartTrip`, `CompleteTrip`,
`CancelBeforeStart`). State mutation is private; a rejected transition leaves
state, version and fare unchanged. `COMPLETED`, `CANCELLED` and `MATCH_FAILED`
never return to active. A real mutation advances the version once; a same-state
replay is a no-op. Test sources: `TripAggregateTests`, `TripLifecycleTests`,
`TerminalMonotonicityTests`, `TripAuthorityPersistenceTests`.

## 2. One-assignment and idempotency

**DESIGNED.** One Trip has at most one active assignment (RHI-003); one Driver has
at most one active reservation (RHI-001, owned by B). Trip accepts a result only
if the state permits it, the result belongs to the current `matchingRound`, and
the assignment slot is empty or is the exact same replay.

**IMPLEMENTED.** CreateRide uses an idempotency key plus a request fingerprint:
same key/same payload replays the canonical Trip; same key/changed payload
conflicts; a partial unique active-Trip constraint prevents a second non-terminal
Trip. `RecordDriverReservationHandler` locks the Trip row, checks expected
round/version and rejects a different assignment instead of overwriting the
current one. Stale rounds become no-ops or cleanup evidence. Test sources:
`CreateRideConcurrencyTests`, `CreateRideSameKeyPrecedenceTests`,
`TripAssignmentHandlerTests` (`ConcurrentWriters_HaveOneDurableAssignment`,
`LateRoundZero_CannotAssignRoundOne`), `TripLifecyclePersistenceTests`.

**OBSERVED LIMITATION.** Trip-side proof does not replace B's Driver-side OCC
proof; the two-service contention run is joint work and is not claimed here.

## 3. Transactional Outbox crash window

**DESIGNED.** The dangerous dual write is `update Trip -> COMMIT -> publish ->
crash`: the event is lost. The implemented order commits Trip/Saga and a
`trip_outbox` row together, then a relay publishes:
`BEGIN -> mutate Trip/Saga -> insert outbox -> COMMIT`, then
`relay: claim -> publish -> confirm -> mark PUBLISHED`.

**IMPLEMENTED.** The row carries a stable `messageId`, aggregate identity/version,
routing data and attempt metadata. The relay claims one due row with
`FOR UPDATE SKIP LOCKED`, publishes, and marks it published only after a positive
confirm. Nack, return or unknown leaves it pending with bounded backoff. A crash
after commit but before publish restarts from the durable row; a crash after
confirm but before the mark republishes the **same** message identity. Test
sources: `TripOutboxTests`,
`Crash_after_commit_before_publish_restarts_from_durable_row`,
`Confirmed_publish_before_durable_mark_republishes_same_identity_after_restart`.

**OBSERVED LIMITATION.** RabbitMQ transport is at-least-once. Duplicate
publication/delivery is expected; consumers must commit a dedup receipt before
ACK. This is not an exactly-once or global-ordering claim.

## 4. Saga and compensation pivot

**DESIGNED.** Saga state is durable recovery state, separate from Trip. It records
step, status, step version, stable operation keys, deadline and failure code, so
restart resumes the same logical work.

**IMPLEMENTED.** Authorization failure moves to `COMPENSATING` and persists an
exact `ReleaseReservation` intent for `(tripId, driverId, reservationId,
matchingRound)`. It creates no void for an authorization that never succeeded.
Only exact release evidence completes compensation and makes the Trip
`CANCELLED`; a lost release response stays pending/UNKNOWN under the same
identity.

**Pivot.** The physical point of no return is the ride itself. Once the Trip is
`COMPLETED`, capture failure cannot rewind it. `Trip = COMPLETED` with Payment
`CAPTURE_PENDING` or `REQUIRES_REVIEW` is a valid distributed state; forward
recovery settles payment later (RHI-023). Test sources: `TripSagaIntegrationTests`
(`Authorization_failure_compensates_with_exact_release_and_no_void`,
`Completed_trip_never_regresses_under_capture_events`,
`Restart_reuses_operation_identity_and_overdue_review_settles_normally`).

**OBSERVED LIMITATION.** Compensation depends on B's exact release authority and
the Payment boundary. A review state still needs an operator workflow; automatic
resolution of every provider failure is not claimed.

## 5. Ride Rescue

**DESIGNED.** Rescue is not “match again”. It supersedes the current assignment
while preserving the same Trip and frozen FareSnapshot (RHI-026), cleans the exact
old reservation, and only then opens a newer round:

```text
verify current driver + reservation + round + pre-start state
-> Trip RECOVERING, rescueCount++ (P0 limit: one cycle)
-> revoke current PickupChallenge
-> persist exact old cleanup intent -> release old reservation
-> conclusive? no: remain RECOVERING, same identity
-> yes: matchingRound++, Trip MATCHING
-> replacement Driver becomes current, new challenge
```

**IMPLEMENTED.** `RescueTripHandler` locks the Trip row and requires the exact
current assignment. UNKNOWN release leaves the Trip `RECOVERING` and does not
increment the round. A later `DriverReservationReleased` for the exact old
identity concludes cleanup and opens the next round. Late accept/start/reserve/
release facts from the old Driver or round fail the current-assignment fence
(RHI-028). Test sources: `TripRescueDomainTests`, `TripRescueIntegrationTests`,
`TripRescueApiTests`
(`Authorized_rescue_reuses_one_trip_payment_effect_and_opens_new_round_after_release`,
`Unknown_release_keeps_recovering_and_never_opens_the_next_round`,
`Stale_old_accept_reserve_and_release_cannot_advance_the_new_round`).

**OBSERVED LIMITATION.** Replacement still depends on B's live Driver/Matching
authority and deployment configuration. No two-device Rescue demo is claimed.

## 6. PickupChallenge: current assignment, rotation and Start guard

**DESIGNED.** The clear PIN is not the business identity. `pickupChallengeId` is
bound to `(tripId, matchingRound, driverId, reservationId)`, with
`ACTIVE/VERIFIED/REVOKED/EXPIRED` states, expiry and a bounded attempt policy.
Rescue and cancellation revoke the old challenge; a replacement assignment gets a
new challenge. Wrong, expired, replayed, revoked or superseded challenges cannot
satisfy StartTrip.

**IMPLEMENTED (current checkout).** `TripPickupChallenge`, `PickupChallengeService`,
`PickupChallengeFactory` and the driver endpoints add protected PIN storage,
fixed-time verification, attempt lockout, assignment binding and revocation hooks.
The Start endpoint checks the current challenge is `VERIFIED`, unexpired and bound
to the exact current assignment before `StartTrip` runs. The clear PIN is not in
the shared Trip snapshot.

**TEST SOURCES (not a release claim).** `PickupChallengeApiTests` (6 API cases:
ownership, wrong/correct/replay verify, Start precondition, revocation/rescue,
expiry) ran 6/6 in the working tree, as recorded in
`w12-pickup-challenge/core-evidence-audit.md`. The
`Reliability/RescuePickupChallengeReliabilityTests` covers two of them; the whole
`Reliability/` folder executed 2026-11-25 (5/5). Neither is a release-commit run and no TRX is retained, so no final
PickupChallenge pass count is claimed. The Rider screen now renders
`PickupPinUiState`; driver PIN entry is D-owned, and device/two-device proof is
external to A's deliverable.

## 7. Rider recovery and PIN

**DESIGNED.** Android persists only a recovery reference, never authoritative
booleans. The account-scoped `activeTripId` is restored, the canonical Trip is
refetched by ID, and the screen is re-derived. A notification is a hint to
refetch, not a state transition.

**IMPLEMENTED.** `DataStoreRecoveryPreferencesRepository` stores the marker;
`StartupRecoveryCoordinator` resolves the destination from canonical reads;
`ProcessKillRecoveryProbeActivity` is a debug-only process recreation probe.
The Rider PIN is rendered from `PickupPinUiState` in
`RiderActiveTripScreen`, and `RiderRecoveryRouting` maps canonical states to
recovery destinations. Test sources: `StartupRecoveryCoordinatorTest`,
`StartupRecoveryIntegrationTest` and Rider home recovery convergence tests.

**OBSERVED LIMITATION.** The navigation graph still exposes a single
`RiderTrip(tripId)` destination, so the routing table documents rather than
wires distinct Matching/Rescue/Pickup/Receipt routes. Process-death evidence
here is source/test-source level; no fresh live-device run is claimed. The
Rider reads the PIN, but D's driver-side entry and two-device proof remain
open.

## 8. Limitations and open gates

- **Release gate open:** release commit `TBD`; the rehearsal has not run, so no
  final pass/fail count exists.
- **No Core Gate green claim:** this chapter covers only A's slice.
- **No whole-system HA claim:** no broker, PostgreSQL, Redis or multi-service
  failover result is asserted.
- **No live-device claim:** Rider process death, PIN entry and two-device Rescue
  need external device proof.
- **Telemetry implemented, not scraped:** `TripTelemetry` counters and gauges
  exist with workflow-only tags; no scrape, dashboard or alert artifact is
  retained.
- **PickupChallenge execution gap:** the API tests ran 6/6 in the working tree
  but not at the release commit, and no TRX is retained.
- **Rider PIN journey unproven end-to-end:** Rider display exists; D's driver
  entry and two-device proof are not executed.
- **Simulator boundary:** Payment compensation is proven against the project's
  test/simulator boundary, not a live provider.
- **FUTURE WORK:** execute the PickupChallenge API suite, complete D's driver
  PIN entry and two-device proof, capture fresh process-death/device evidence,
  and run the release-commit three-round rehearsal.
