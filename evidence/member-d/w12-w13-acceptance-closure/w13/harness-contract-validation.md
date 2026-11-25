# Harness integrity and contract validation (D-W13-01 / §21)

Harness: `android/scripts/w09-process-kill-proof.ps1`
Probe: `android/app/src/debug/.../DriverRecoveryProbeActivity.kt`
Wrapper suite: `android/scripts/test/w09-harness-contract/run-wrapper-contract-tests.ps1`

## Existing controls preserved

- Explicit serial selection; multiple online devices without `-AdbSerial` fail.
- PID absence is accepted only from a transport-confirmed `pidof` exit 1 with
  empty stdout/stderr and healthy `get-state` before and after; timeouts,
  offline transports, malformed output and unexpected exit codes never become
  absence.
- Bounded polling for probe launches, FGS observations and PID observations.
- Package-scoped `dumpsys` validation for FGS presence/absence.
- Cleanup targets the selected serial, verifies exit codes and reports a
  separate `CLEANUP_RESULT`; restore failures exit 2.
- Nonzero exit when a mandatory assertion fails. During Phase 2 development,
  several harness defects and one transient uiautomator failure produced exit 1
  and no summary; those failed attempts are preserved in the raw evidence.

## Wrapper contract suite

Executed against a fake-ADB fixture:

```text
All 45 supervised wrapper contracts passed.
```

Coverage includes multi-device ambiguity, ADB offline at stop, timeout during
dumpsys, malformed/truncated dumpsys payloads, missing FGS headers, ghost FGS,
wrong FGS type, hide-dialogs restore, and strict stdout/stderr classification.

## New Driver scenarios

| Scenario | What is asserted |
|---|---|
| `DRIVER_OFFER` | new PID; plan has no trip assignment; offer refetched; zero business mutations; Accept/Reject `NOT_INSTRUMENTED`; expiry `NOT_IN_PORT`. |
| `DRIVER_ACCEPTED` | new PID; same trip/reservation/round/assignment; canonical Driver+Trip reads; zero Accept/Start/Complete replay. |
| `DRIVER_READY_TO_START` | synthetic PIN 6/6 before kill, 0/6 after; local Verified lost; Start disabled; no VerifyPickupPin/Start; privacy checks. |
| `DRIVER_IN_PROGRESS` | Driver role ON_TRIP; same trip; zero Start/Complete/online/offline replay; tracking Stopped and FGS absent. |

## Negative controls

| Control | Scenario | Required result |
|---|---|---|
| Assertion machinery | inline | `Assert-Contains` rejects a missing token. |
| Missing recovery marker | `DRIVER_MISSING_MARKER` | plan assignment `none`; the stale screen alone is not treated as recovery. |
| Wrong role | `DRIVER_WRONG_ROLE` | Rider session → `RiderDefault`; zero Driver/Trip reads; destination RiderGraph. |
| Wrong/superseded assignment | `DRIVER_SUPERSEDED` | UI `Superseded`; no assignment recovered; Start disabled. |
| Unknown canonical read | `DRIVER_UNKNOWN_READ` | UI `Error`; no verification; Start disabled; no mutation. |
| Offer unavailable | `DRIVER_OFFER_UNAVAILABLE` | UI `Error`, never `NoCurrentOffer`. |
| Duplicate mutation | all | start/complete/unable/online/offline counters must be 0. Accept/Reject are not measurable (no wire), so they are reported `NOT_INSTRUMENTED`, not zero. |
| Failed process observation | wrapper suite | transport errors/timeouts never classify as process death. |
| Incomplete proof | wrapper suite + assertions | missing mandatory fields or artifacts fail with exit 1. |

## Labels kept separate

```text
ACTIVITY_RECREATION=NO
PROCESS_FORCE_STOP=YES
SYSTEM_LMK=NOT_PROVEN
FIXTURE_AUTHORITY=YES
AUTHENTICATED_BACKEND_AUTHORITY=NO
```

The driver probe never starts capture; `FGS_ABSENT_VERIFIED` is an OS dumpsys
observation after relaunch, not an app claim.
