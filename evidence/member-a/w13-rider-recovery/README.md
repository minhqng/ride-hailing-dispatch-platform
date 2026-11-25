# A W13 — Rider process recovery and resilience proof

**Status: PARTIAL (2026-11-25).**
Recovery components and JVM tests are present in the working tree. Additional
Rider recovery/PIN JVM tests are being added in parallel and are not claimed
here. No retained W13 execution output is stored in this folder, and the device
proof is an external debug/fixture harness, not a live authenticated backend
run. This is not a PASS record.

## Scope

- **RHI-020:** Android process recreation preserves/reloads stable ride identity
  and converges by authoritative refetch; process death does not create a
  second logical Trip.
- **RHL-005:** After Android process recreation and valid reauthentication, a
  valid recovery marker eventually converges to the current authoritative active
  Trip or confirms that no active Trip exists.
- **REL-20 / docs 03 §12.8:** MATCHING, RECOVERING, READY_TO_START and terminal
  cases; missed-signal refresh; not notification-as-truth.
- **A-W13-01:** Trip correctness assertions on load paths (no duplicate logical
  Trip, terminal regression or conflicting assignment).

## Current implementation

| Area | Label | Current code |
| --- | --- | --- |
| Recovery marker | IMPLEMENTED | `RecoveryPreferencesRepository.activeTripId`; atomic `clearActiveTripIdIfMatches`; no `driverAssigned`/`pickupVerified`/`completed` booleans |
| Startup pipeline | IMPLEMENTED | `StartupRecoveryCoordinator`: trusted session → authoritative role → marker → `getActiveTrip` → plan |
| Fail-closed session | IMPLEMENTED | Unauthenticated resolves `RequireAuthentication` before repositories; role only from session |
| UNKNOWN refetch | IMPLEMENTED | Keeps the marker, returns `RiderDefault`, never navigates into an unconfirmed resource |
| Canonical no-active | IMPLEMENTED | Clears only the observed marker via CAS; a newer marker survives |
| State mapping | IMPLEMENTED | `RiderActiveTripMapper`: canonical states; missing assignment or unknown state → `Inconsistent` |
| Terminal marker clearing | PARTIAL | Relies on canonical no-active; no dedicated terminal-case evidence |
| Notification absence | PARTIAL | Rider Home reconciliation/refresh tests and backend forced-FCM-failure tests exist; no retained W13 run |
| Navigation routing | PARTIAL | `RiderRecoveryRouting.kt` maps canonical states to Matching/Assigned/Live/Pickup/Rescue/Receipt/Home, but `RiderGraph` still exposes a single `RiderTrip(tripId)` destination; no device proof |
| Rider PIN display/clearing | IMPLEMENTED | `PickupPinUiState.pickupPinOrNull()` returns a PIN only for Accepted/ReadyToStart; `RiderActiveTripScreen` renders it; no device screenshot |
| Wrong-account recovery | OPEN | No explicit W13-M06 test; production Identity remains external |
| Device process death | OPEN (external) | D harness uses `am force-stop` and a local fixture, not system LMK or live auth |
| Load-path Trip assertions | OPEN | No retained A-owned load/backlog invariant output |
| Backlog/Saga/Outbox review | PARTIAL | `TripOutbox.InspectAsync` exists; no W13 review artifact |

## Invariant mapping

| Invariant | Code path | Evidence status |
| --- | --- | --- |
| RHI-020 same logical Trip after recreation | `StartupRecoveryCoordinator`, `StartupRecoveryViewModel`, `StartupRecoveryIntegrationTest` | PARTIAL: unit/integration tests present; device proof external/fixture |
| RHL-005 eventual convergence or confirmed none | coordinator CAS clear + Rider Home bounded reconciliation | PARTIAL: tests present; no retained W13 execution |

## Proof still required

1. Cold-start routing table from canonical state: MATCHING, DRIVER_ACCEPTED,
   RECOVERING, READY_TO_START, IN_PROGRESS, COMPLETED, CANCELLED, MATCH_FAILED.
2. Process death (or force-stop) in MATCHING, RECOVERING, READY_TO_START and
   after terminal; same `tripId`, no duplicate CreateRide/CancelRide.
3. RECOVERING never revives the old Driver assignment UI.
4. READY_TO_START refetches current challenge/PIN; old PIN does not survive
   Rescue.
5. Terminal canonical snapshot clears the safe marker; no stale active card.
6. Wrong-account stored `tripId` cannot authorize or render another Rider's Trip.
7. Missed notification/manual refresh converges; notification payload is only an
   invalidation hint.
8. Load/backlog run asserts zero duplicate logical Trips, zero terminal
   regressions and no conflicting assignment.
9. State-specific navigation is either implemented or explicitly documented as a
   single active-trip destination limitation.

## Planned evidence

| Artifact | Path | State |
| --- | --- | --- |
| State-to-route table | `evidence/member-a/w13-rider-recovery/routing-table.md` | PENDING |
| JVM/integration test XML | `evidence/member-a/w13-rider-recovery/startup-recovery-tests.xml` | PENDING |
| Four process-death cases | `evidence/member-a/w13-rider-recovery/process-death-cases.md` | PENDING |
| Device force-stop record | `evidence/member-a/w13-rider-recovery/device-force-stop.txt` | PENDING |
| Missed-signal/manual refresh | `evidence/member-a/w13-rider-recovery/notification-loss.txt` | PENDING |
| Wrong-account recovery | `evidence/member-a/w13-rider-recovery/wrong-account.md` | PENDING |
| Load/invariant assertions | `evidence/member-a/w13-rider-recovery/load-invariant-assertions.txt` | PENDING |
| Claim limits | `evidence/member-a/w13-rider-recovery/limits.md` | PENDING |

## Supplementary external evidence

`evidence/member-d/w09-process-recovery/process-kill-artifacts/process-kill-summary-20261025-122224.md`
records a force-stop with PID change, marker retention, fixture canonical refetch
and zero mutations. It explicitly does not prove system LMK, live Identity or a
live backend. It cannot be used as A's W13 PASS.

## Review and claim boundary

- D reviews Android lifecycle/navigation; C owns production Identity.
- No claim of a live device/two-device run, system-LMK survival, whole-app
  recovery, a green Core Gate, whole-system HA or exactly-once.
- RHI-020/RHL-005 stay PARTIAL until items 1–9 have retained output.
