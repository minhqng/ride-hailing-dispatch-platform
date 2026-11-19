# W13 rider process-death harness — runbook (D-W13-01)

One smoke-ready proof run per scenario, on the API 36 AVD (`Pixel_8`),
adapter-free (adb + debug app only).

## 0. Prerequisites

```text
adb        %LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe
AVD        Pixel_8, API 36 / Android 16
package    dev.ridehailing.mobile (debug variant; probe in app/src/debug only)
worktree   the isolated Member D W13 worktree (sibling of the primary checkout;
           never run against the primary checkout or another member's worktree)
```

## 1. Start the emulator + verify the target

```text
emulator -avd Pixel_8            (or reuse an already-running instance)
adb devices                      exactly one line `serial\tdevice`.
                                 >1 online => pass -AdbSerial <serial>
                                 explicitly; ambiguity refuses to guess.
adb -s <serial> shell getprop ro.build.version.sdk   # must print 36
```

## 2. Build + install (or skip with -SkipBuild)

```text
cd <the isolated Member D W13 worktree>/android
./gradlew :app:assembleDebug --console=plain
adb -s <serial> install -r app/build/outputs/apk/debug/app-debug.apk
```

## 3. Run a scenario

```text
powershell -NoProfile -ExecutionPolicy Bypass -File android/scripts/w09-process-kill-proof.ps1 `
  -Scenario MATCHING -AdbSerial <serial>
powershell -NoProfile -ExecutionPolicy Bypass -File android/scripts/w09-process-kill-proof.ps1 `
  -Scenario RECOVERING -AdbSerial <serial>
powershell -NoProfile -ExecutionPolicy Bypass -File android/scripts/w09-process-kill-proof.ps1 `
  -Scenario IN_PROGRESS -AdbSerial <serial> # control; default scenario
```

Optional: `-SkipBuild` (reuse the installed APK), `-EvidencePath <dir>`
(default: W13 harness-artifacts for every scenario),
`-Adb <path>` (non-default SDK location).

## 4. Per scenario, expect exactly

```text
Resetting app data and log buffer...       (pm clear + logcat -c; this app ONLY)
Seed launch ...                            (marker + fixture Trip in state <scenario>)
Force-stopping PID <N> ...                 (am force-stop; PID must reach empty AFTER)
Relaunch in a new process ...              (new PID asserted != old PID)
Production-session launch (fail-closed...) (RequireAuthentication; repositories untouched)
Summary written to ...                     (recovery assertions passed)
Cleaning probe app data ...                (finally: pm clear + settings restore)
CLEANUP_RESULT=PASS                        (exit 0 only after cleanup)
```

PASS = exit 0 AND cleanup PASS AND the summary's structural assertions all held (same Trip,
same marker, `refetched=<scenario>` from the canonical refetch, zero
CreateRide/CancelRide, production fail-closed with no repository consulted).

## 5. Device-state footnotes

- The harness touches ONLY `dev.ridehailing.mobile` app data (`pm clear`),
  the logcat buffer, and (only if not already `1`) the global
  `hide_error_dialogs` setting — restored to the exact original value in the
  `finally` path (unset values are deleted, not set to a literal).
- Historical W09 evidence is never appended to by default. All scenarios
  write to the W13 tree; `-EvidencePath` may select another output directory.
- Exit 1 means proof failure; exit 2 means recovery assertions passed but
  cleanup failed. A summary alone does not establish a successful run.
- Empty successful Logcat reads are polled until the launch deadline.
  Transport errors, command timeouts and incomplete pipe reads fail closed.
- PID absence requires exit 1, empty stdout/stderr and healthy transport
  before and after the query. Offline ADB is never process-death evidence.
- NOT proven by this harness: system-initiated LMK kills, live-backend
  recovery, real-device/OEM conditions, two-device flows.

## 6. Wrapper contracts (host only)

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File android/scripts/test/w09-harness-contract/run-wrapper-contract-tests.ps1
# Isolate one case before a full rerun:
# ... -Case COMMAND_TIMEOUT -EvidenceDir <external-output-directory>
```

The runner uses a fresh temporary state per case and supervises each worker
with a 100-second outer deadline. Fixture processes and temporary state are
removed; portable diagnostic receipts remain in the selected evidence directory.
These tests do not establish Android lifecycle or production backend behavior.
