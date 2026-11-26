# B-W16-07 — Mobile Progressive Matching walkthrough

Source: W15 checkpoint `2dd0cf0` (source `e97dbaa`); Android code at the same
tree. This is a contract walkthrough; no physical screen is claimed.

## 1. Visible flow and authoritative source

| Step | Backend evidence | Android rendering | Owner |
|---|---|---|---|
| searching | Trip `MATCHING`, stage `S0`, status `OPEN` | "Searching nearby…" | A (screen), B (state) |
| expanding | stage `S1`/`S2` | "Expanding search…" / "Final search expansion…" | A/B |
| unknown/rechecking | `matchingStatus=UNKNOWN` on the Trip snapshot | "Recovering search status…" while polling | B state, A copy |
| recovering | Trip `RECOVERING` (Rescue replacement pending) | nonterminal Recovering state; old assignment retained | A/B |
| no-driver | Trip `MATCH_FAILED` after S2 exhaustion | MatchFailed terminal | A/B |

Assignment-bearing screens (`Assigned`, `Accepted`, `ReadyToStart`,
`InProgress`) require both `assignedDriverId` and `reservationId` from the Trip
snapshot; partial data maps to `Inconsistent`, never a synthetic Driver.

## 2. Redis markers are projections

The map/marker layer (when D/A render it) consumes the Redis GEO/projection
built by `DriverProjectionUpdater`. A marker appearing near the pickup is not
an assignment: Matching candidates are advisory and are revalidated against
Driver authority at reserve time. The canonical assignment is the Trip
snapshot (`assignedDriverId`, `reservationId`) plus the Driver row.

## 3. Which state establishes assignment

- Matching: round/attempt ledger and `winning_reservation_id`.
- Driver: PostgreSQL row `status=RESERVED/ON_TRIP` + exact `reservation_id`.
- Trip: current assignment fields.
None of these is derived from a Redis marker or from a candidate rank.

## 4. Why delayed events are safe

Projection writes are version/session/sequence guarded; stale AVAILABLE or
location updates are ignored and cannot resurrect GEO presence after a newer
RESERVED transition. Even if a marker is delayed or reordered, the reserve
call's row lock and version predicate decide one current reservation. The
client refreshes the canonical Trip snapshot and rejects stale responses by
generation/version.

## 5. How Rescue invalidates the old Driver identity

A Rescue/replacement round requires exact cleanup evidence for the superseded
attempt plus authenticated Trip permission. The new round has a new
round/attempt/reservation identity; an old Driver acceptance/start/complete
command no longer matches the Trip assignment or Driver binding and is
rejected. Old cleanup evidence cannot release the newer reservation.

## 6. UI recovery after connectivity/process interruption

`RiderActiveTripViewModel` persists the active Trip marker, re-queries
`/rides/active` on resume, applies only newer snapshots, and never turns a
network failure into a terminal state. `StartupRecoveryCoordinator` re-enters
the appropriate screen; `DriverHomeViewModel` reconciles Driver state after
resume and fences stale reads. The UI must show UNKNOWN as rechecking, not as
rejected, and use the refreshed Trip assignment rather than cached markers.

## 7. What is pending

- A owns the Rider screen copy/visual; D owns the map/adaptive/device behavior.
- No physical screen or emulator was exercised (`adb` unavailable); the visual
  demonstration remains PENDING.
- The backend/state contract above is verified by JVM tests (643 passing) and
  the Matching/Trip tests; no fictional screenshots are provided.
