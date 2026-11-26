# Real two-device acceptance runbook (Phase 3/4)

This runbook is for the future authenticated run. It cannot be executed today:
`DefaultSessionProvider` returns `Unauthenticated` and the PickupChallenge
service does not exist. No result in this Phase 2 evidence pack claims these
steps ran.

## Roles and accounts

| Role | Device | Account requirement |
|---|---|---|
| Rider | Device/emulator A | Authorized isolated Rider test account |
| Driver A (old) | Device/emulator B | Authorized Driver account, eligible round |
| Driver B (replacement) | Device/emulator C (optional third) | Second authorized Driver account in the same service area |

All accounts are disposable test identities. Never use a personal/production
identity or device. Record the exact account aliases (not secrets) per run.

## Prerequisites

1. Canonical services running with authorized environment endpoints
   (`compose` or deployed test stack), Driver/Matching/Trip/Identity healthy.
2. A's PickupChallenge service and C's authenticated session are deployed and
   their contract SHAs recorded.
3. Build from the exact D candidate and record:
   ```text
   android SHA/tree of the tested source checkpoint
   APK SHA-256 and signing identity (test-only)
   emulator/device model, API, display override, density, navigation mode
   ```
4. Reset app data on every device; capture initial `adb logcat -c` and
   `dumpsys activity services` baseline.

## W06 M0 — two-device ride baseline

1. Driver A goes online (permission grant on camera).
2. Rider books a ride; both devices observe the same `tripId`.
3. Driver A accepts; Rider shows the assigned Driver/vehicle state.
4. Driver A starts (requires W12 verification success first).
5. Driver A completes; Rider shows completed/receipt state.
6. Evidence: both UI dumps with the same tripId, backend response codes,
   command counters (one Accept/Start/Complete), no duplicate operation.

## W10 G1-Mobile — Driver lifecycle

Execute on Driver A:

```text
OFFLINE → go online → AVAILABLE
Accept → RESERVED
Start (after verification) → ON_TRIP
Complete → COMPLETED/terminal
go offline → OFFLINE
```

Verify foreground-service/notification truthfulness at each step, especially:
`FGS_RUNNING != DRIVER_AVAILABLE` and `BACKEND_AVAILABLE != TRACKING_RUNNING`.

## W11 — same-trip Ride Rescue

1. Driver A accepted, Rider in active trip.
2. Driver A “Unable to Pick Up” → confirm.
3. Rider shows RECOVERING for the **same** `tripId`.
4. Driver B receives an offer for the same trip and accepts.
5. Old Driver A UI cannot Start; old PIN/challenge cannot Start the replacement.
6. Driver B verifies the new PIN and Starts.
7. Evidence: same tripId on all screens, old assignment rejected (409/412),
   old challenge revoked, one rescue cycle max.

## W12 — Pickup PIN and Start guard

1. Rider displays the current PIN for the current assignment only.
2. Driver enters a wrong PIN → no Verified, Start disabled, clear error.
3. Expired challenge → no Verified/Start; refetch shows expired.
4. Duplicate verification of the same current challenge → canonical success,
   idempotent, no second transition.
5. Revoked/superseded challenge (after reassignment/rescue) → denied.
6. Correct current PIN → Verified snapshot; Start enabled only then.
7. Start without current verification → 412, no transition.
8. Privacy: synthetic PIN absent from logcat, notifications, traces and UI
   artifacts on both devices; token absent; no precise coordinates in logs.
9. Evidence: request/response codes, challenge identity, Start outcome,
   logcat scans, notification payload dumps.

## W13 — process recovery with real accounts

For each Driver state (OFFER without mutation wire, ACCEPTED, READY_TO_START,
IN_PROGRESS) and Rider state (MATCHING, RECOVERING, IN_PROGRESS):

1. Record initial PID, session role, DriverState/Trip identity, assignment,
   reservation, matching round, challenge/verification state, FGS state.
2. `adb shell am force-stop <package>`; confirm NOT_RUNNING via `pidof` with a
   healthy transport (never infer from a timeout).
3. Relaunch; record new PID.
4. Driver: canonical DriverState + Trip refetch; Rider: canonical active-trip
   refetch. Verify the same trip/assignment and correct destination.
5. Verify zero replayed Accept/Start/Complete/GoOnline/GoOffline and zero
   VerifyPickupPin after relaunch.
6. READY_TO_START: clear PIN must be absent; Verified must come only from the
   canonical current challenge; Start disabled if unavailable.
7. IN_PROGRESS: no duplicate Start/Complete; FGS recovery must be legal and
   user-visible; tracking state must not be claimed if not running.
8. Label each run `ACTIVITY_RECREATION`, `PROCESS_FORCE_STOP`, or `SYSTEM_LMK`.
   System-LMK requires an actual LMK kill observation.
9. Evidence: PIDs, dumpsys FGS before/after, canonical responses, UI dumps,
   logcat slices (sanitized).

## W14 — platform acceptance

Execute on the authorized devices:

```text
permission matrix (no/approx/precise/denied/permanently denied/revoke while active/services off/Settings return)
FGS lifecycle (user-visible start, notification, background, revoke, session switch, GoOffline, process death)
predictive back/gesture/dialog/insets/resizable on API 36
manual TalkBack Rider and Driver checklists
```

Do not substitute automated semantics tests for the manual TalkBack walk. Do
not request background location to make the matrix easier. Restore all
permission/service settings after the run.

## Evidence and honesty rules

- Save raw originals separately from sanitized receipts; hash each file.
- Never commit clear PINs, tokens, signing material or personal data.
- Never describe fixture/in-process results as authenticated backend proof.
- Keep `W06_M0`, `W10_G1_MOBILE`, `W11_RESCUE_E2E` and `REAL_TWO_DEVICE_E2E`
  as NOT_PROVEN until this runbook is executed with real accounts.
- Stop the run on any unclassified failure; do not retry silently.
