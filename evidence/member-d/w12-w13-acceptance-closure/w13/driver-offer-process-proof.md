# D-W13-05A Driver OFFER process-death proof

Receipt: `w13/harness/process-kill-summary-DRIVER_OFFER-20261125-102027.md`
(plus the seed/relaunch UI dumps in the same directory).

## Scenario

- Device: `sdk_gphone64_x86_64`, API 36, serial `emulator-5556`.
- Profile: 1920×720 override at 320 dpi = 960×360 dp, gesture navigation.
- Authority: local SharedPreferences fixture (`FIXTURE_AUTHORITY`); simulated
  DEBUG-ONLY Driver session.
- Kill: `adb shell am force-stop dev.ridehailing.mobile`; PID absence was
  established as NOT_RUNNING via transport-confirmed `pidof`, not inferred.
- New PID after relaunch: yes (recorded in the summary).
- Source: Phase 2 worktree at the tested source checkpoint.

## Observations

| Item | Seed launch | Relaunch |
|---|---|---|
| Plan | `DriverDefault(driverStateValidated=true, assignedTripId=null)` | same |
| Destination | DriverHome | DriverHome |
| Driver reads | 1 | 1 |
| Trip reads | 0 | 0 |
| UI | `OfferReady` | `OfferReady` |
| Offer reads | 1 | 1 (fresh canonical query, no cache) |
| Mutations | start/complete/unable/online/offline = 0 | all 0 |
| Accept/Reject | NOT_INSTRUMENTED (no wire) | NOT_INSTRUMENTED |
| Tracking / FGS | none / absent (OS dumpsys) | none / absent |

The persisted offer fixture is the canonical query result; the recovery plan
contains **no assignment**, so a cached/refetched offer is never treated as a
confirmed trip assignment. The Offer port carries no expiry field, so expiry
is honestly reported `NOT_IN_PORT`; no local expiration policy was invented.

## Limitation

This is a real-process fixture test of the production `DriverOfferViewModel`.
It is not authenticated offer acceptance, not an Accept/Reject replay proof,
and not a system-LMK proof.
