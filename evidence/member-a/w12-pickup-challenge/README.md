# A W12 — PickupChallenge evidence

**Status: PARTIAL / IMPLEMENTED (committed `adf080c`, 2026-11-25).**
Branch: `codex/member-a-w16`, base `073513d`. The W12 backend and Android PIN
changes are committed; this README records the code path and the proof still
required. Working-tree runs are recorded in `core-evidence-audit.md` but are not
release-commit evidence and no TRX is retained.

## Scope

- **RHI-029:** PickupChallenge is server-authoritative, one-time/expiring and
  bound to the current `tripId + assignment/reservation`; the clear PIN is not
  a long-lived credential and is not logged/signalled generically.
- **RHI-030:** Wrong, expired, replayed, revoked or superseded challenges
  cannot satisfy StartTrip for the current assignment.
- **RHI-022:** StartTrip requires the current assignment, payment and current
  verified pickup context.
- **REL-19:** wrong, expired, old-after-Rescue, revoked and repeated PIN cases.
- Driver PIN entry UX is D-owned and not implemented here. Two-device/device
  proof is external and is not claimed.

## Current implementation

| Area | Label | Current code |
| --- | --- | --- |
| Separate challenge table + current pointer | IMPLEMENTED | `trip_pickup_challenges`; `trips.current_pickup_challenge_id`; migration `20261125162643_AddPickupChallenge.cs` |
| One current challenge per Trip | IMPLEMENTED | Unique filtered index `ux_trip_pickup_challenges_current` on `state IN ('ACTIVE','VERIFIED')` |
| Assignment binding | IMPLEMENTED | `trip_id + matching_round + reservation_id + driver_id`; `TripPickupChallenge.IsCurrentAssignment` |
| PIN generation and secrecy at rest | IMPLEMENTED | 6 digits; ASP.NET Data Protection ciphertext in `pin_protected`; `PickupPinProtector` |
| Challenge lifetime | IMPLEMENTED | `PickupChallengeFactory.Lifetime` = 30 minutes |
| Attempts / lockout | IMPLEMENTED | C-owned `PickupPinAttemptPolicy.Default`: 5 attempts, 15-minute window and lockout |
| Create with assignment | IMPLEMENTED | `RecordDriverReservationHandler` creates the row and Trip pointer in the same save |
| Rider read | IMPLEMENTED | `GET /rides/{tripId}/pickup-challenge`, Rider auth and ownership scoped |
| Driver verify | IMPLEMENTED | `POST /driver/rides/{tripId}/pickup/verify`, Driver auth, current-assignment check, fixed-time compare, replay success for the already-verified current challenge |
| Start guard | IMPLEMENTED | `IsCurrentVerifiedAsync`; mismatch returns `412 PICKUP_VERIFICATION_REQUIRED` |
| Cancel / Rescue revoke | IMPLEMENTED | `PickupChallengeService.RevokeCurrent` revokes ACTIVE/VERIFIED rows and clears the pointer |
| Backend tests | PARTIAL (source only) | `backend/tests/Trip.Tests/Integration/PickupChallengeApiTests.cs` and `Reliability/RescuePickupChallengeReliabilityTests.cs`; executed in the working tree (see `core-evidence-audit.md`), no retained TRX |
| Rider PIN display | IMPLEMENTED | `PickupPinUiState`, `RiderActiveTripScreen.PickupPinCard`, `Canonical.pickupPinOrNull()`; no device/screenshot proof |
| Driver PIN entry | OPEN (D-owned) | No Driver verification UI found |
| Two-device proof | OPEN (external) | Requires real Rider and Driver devices plus D's entry UI |

## Invariant mapping

| Invariant | Code path | Evidence status |
| --- | --- | --- |
| RHI-029 binding + secrecy | challenge entity, factory, protector, Rider read | PARTIAL: code present; DB/scan/UI proof pending |
| RHI-030 wrong/expired/replayed/revoked/superseded | `VerifyAsync` statuses, current-assignment checks, Start guard | PARTIAL: code present; negative tests pending |
| RHI-022 current verified pickup before Start | `DriverTripEndpoints` Start branch | PARTIAL: guard present; API proof pending |

## Proof still required

1. Wrong PIN, 5th/6th attempt, lockout `423`, and lockout expiry.
2. Expired challenge (30-minute boundary) cannot verify or start.
3. Old challenge after Rescue, and challenge after cancel, both return revoked
   and cannot start.
4. Replay of the already-verified current challenge returns canonical success,
   not a second effect.
5. Superseded assignment/round/reservation cannot verify even with the old PIN.
6. Start without `VERIFIED` returns `PICKUP_VERIFICATION_REQUIRED`; a client
   `pickupVerified` boolean or request field cannot bypass it.
7. DB readback: ciphertext only, no clear PIN in rows, one current row, pointer
   cleared on cancel/rescue.
8. Clear PIN absent from logs, traces, FCM payloads, analytics, snapshots and
   retained evidence.
9. Rider display refreshes after assignment change and clears the old PIN on
   Rescue.
10. Data Protection key-ring durability across restart/scale is reviewed;
    otherwise a lost key makes the current PIN unreadable (fail-closed but
    ride-blocking).

## Planned evidence

| Artifact | Path | State |
| --- | --- | --- |
| Run metadata and exact commands | `evidence/member-a/w12-pickup-challenge/run-metadata.md` | PENDING |
| Backend test output | `evidence/member-a/w12-pickup-challenge/trip-pickup-tests.trx` | PENDING (working-tree run recorded; TRX not retained) |
| Negative/start-guard matrix | `evidence/member-a/w12-pickup-challenge/start-guard-matrix.md` | PENDING |
| Final DB assertions | `evidence/member-a/w12-pickup-challenge/final-db-assertions.txt` | PENDING |
| PIN secrecy scan | `evidence/member-a/w12-pickup-challenge/pin-secrecy-scan.txt` | PENDING |
| Rider PIN screen | `evidence/member-a/w12-pickup-challenge/rider-pin-display.png` | PENDING (UI implemented; screenshot not captured) |
| Two-device record | `evidence/member-a/w12-pickup-challenge/two-device-proof.md` | PENDING |

## Review and claim boundary

- C reviews PIN privacy and the attempt policy; D reviews Rider accessibility and
  Driver entry UX.
- This folder supports no claim of a green Core Gate, whole-system HA, a live
  device/two-device run, or exactly-once effects.
- Only after items 1–10 have retained output may RHI-029/RHI-030 move from
  PARTIAL to PASS.
