# D-W13-04 ACTIVE-FGS boundary proof — final owner review package

Scenario: `DRIVER_AVAILABLE_ACTIVE_FGS`
Date: 2026-11-19 (final-proof repair session)
Worktree: `<repo>`
Branch: `feature/D-W13-process-death-api36` @ `38437652ef213c00c0aa255d1b02ea8f3f4f1e69`

## 1. The exact proof gap (owner finding, reproduced)

The previous S3 repair package's D-W13-04 device receipt proved only the
**stopped-before-kill** boundary:

```text
launch=1: tracking=Stopped
force-stop: PID_NOT_RUNNING
launch=2: tracking=Stopped
OS_FGS_STATE=FGS_ABSENT_VERIFIED
```

Here the fixture `DriverTrackingCoordinator` was never running and no
foreground service existed before termination, so the receipt proves
"no ghost FGS when no tracking was started" but NOT the
**running → dead → relaunched** boundary. Backend AVAILABLE ≠ local
tracking: the strong invariant ("a live, OS-observed location FGS is truly
gone after process death, and the relaunched process reports tracking
truthfully and takes no business mutation") was unproven.

## 2. Smallest repair (no production code changed)

Debug-only additions, consistent with the existing D-W13-04 fixtures:

- `ProcessKillRecoveryProbeActivity` (debug source set): new
  `start_tracking` boolean extra. When set together with the driver fixture
  seed, the probe starts REAL capture on a fresh `DriverTrackingCoordinator`
  with a DEBUG-ONLY single-sample `DriverLocationSource` (one deterministic
  sample, then suspends; NO uploader, nothing reaches any backend) and then
  starts the REAL production `LocationForegroundService` from the foreground
  activity — the same legal sequence the production NavHost uses
  (Running → Start while foreground). The receipt's `fgs` field now reflects
  the service's own observed process-local foreground state
  (`LocationForegroundService.isServiceRunning`), and `fgsFailure` carries
  any start failure instead of silently continuing. Without the extra the
  probe behaves exactly as before (stopped control).
- `w09-process-kill-proof.ps1`: new scenario
  `DRIVER_AVAILABLE_ACTIVE_FGS` (`Invoke-DriverAvailableActiveFgsProof`)
  plus `Wait-LocationFgsObservation` (bounded poll of the strict F1
  classifier, phase-labelled PRE-KILL / POST-RELAUNCH / POST-CLEANUP so a
  failure receipt says where the observation died) and
  `Get-LocationFgsForegroundFacts` (legality detail: inside the TARGET
  service's own ServiceRecord block only, confirm `isForeground=true` and
  the location FGS type bit `0x8` from `types=0x…`). The harness grants the
  three while-in-use permissions for the DEBUG fixture session and the
  shared cleanup revokes them and re-verifies FGS absence after teardown.
  The stopped-control scenario (`DRIVER_AVAILABLE`) is preserved unchanged.
- Wrapper contracts extended 38 → 45 (7 new: FGS_FOREGROUND_FACTS_PRESENT /
  _NON_FOREGROUND / _WRONG_TYPE / _HEADERLESS,
  DRIVER_ACTIVE_FGS_MULTI_SELECTED, DRIVER_ACTIVE_FGS_NO_PREKILL_FGS,
  DRIVER_ACTIVE_FGS_GHOST_POSTKILL). The previous 38 cases are unchanged
  and pass.

## 3. Executed device scenario (real API 36 emulator)

Device: `emulator-5554`, API 36, `sdk_gphone64_x86_64`, wm 2560x1600.

Pre-kill facts (launch 1, driver fixture session AVAILABLE + start_tracking=true):

```text
pid=24870 launch=1 session=Authenticated(role=DRIVER)
plan=DriverDefault(driverStateValidated=true, assignedTripId=null)
driverState=AVAILABLE served=AVAILABLE driverReads=1 epoch=1
tracking=Running(sessionId=116b31d9-e463-44db-aa2b-7a0aea5afedf, startedAt=1795076251940)
fgs=true fgsFailure=null lastSample=true
goOnline=0 goOffline=0 creates=0 cancels=0
```

OS-level pre-kill observation (`dumpsys activity services
dev.ridehailing.mobile`, bounded, header-validated — full capture preserved
as `fgs-dump-prekill-DRIVER_AVAILABLE_ACTIVE_FGS-20261119-151727.txt`):

```text
* ServiceRecord{472cd28 u0 dev.ridehailing.mobile/.service.LocationForegroundService c:dev.ridehailing.mobile}
  ...
  startForegroundCount=1
  isForeground=true foregroundId=4001 types=0x00000008 ...
  createdFromFg=true
```

`types=0x00000008` = `ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION`.
So before termination: PID alive, coordinator genuinely Running with a
consumed fixture sample, OS records the location FGS foreground.

Kill + relaunch (same receipt):

```text
Kill method: adb shell am force-stop dev.ridehailing.mobile (with an ACTIVE location FGS)
PID_BEFORE=24870  PID_AFTER_TERMINATION=NOT_RUNNING  PID_AFTER_RELAUNCH=24946
launch=2: driverState=AVAILABLE served=AVAILABLE driverReads=1 epoch=1
          tracking=Stopped fgs=false lastSample=false
          goOnline=0 goOffline=0 creates=0 cancels=0
OS_FGS_STATE_POST_RELAUNCH=FGS_ABSENT_VERIFIED (bounded package-scoped dumpsys,
exit 0, header-validated; no location ServiceRecord)
```

Production-session launch (launch 3, same run): `plan=RequireAuthentication,
served=null, driverReads=0, fgs=false` — fail-closed, zero repository
consultation.

Cleanup: `pm clear` + explicit `pm revoke` of the three fixture grants +
post-cleanup OS FGS absence re-verification → `CLEANUP_RESULT=PASS`,
harness exit 0.

Negative control preserved: the stopped-before-kill scenario
(`DRIVER_AVAILABLE`) was re-run after the harness change on the same device
(`process-kill-summary-DRIVER_AVAILABLE-20261119-151856.md`): PID
25150 → NOT_RUNNING → 25215, FGS_ABSENT_VERIFIED, counters 0,
CLEANUP_RESULT=PASS, exit 0.

## 4. Distinct proof levels (no overclaim)

- Real OS FGS observed (pre-kill): YES — ServiceRecord + isForeground +
  location type + startForegroundCount, from `dumpsys` on the emulator.
- Local collector actually Running (pre-kill): YES — process-local
  coordinator receipt with a consumed sample (`lastSample=true`).
- Debug fixture Driver AVAILABLE: YES — `FixtureDriverRepository` +
  `FixtureDriverSessionProvider`, DEBUG-ONLY, absent from release.
- Production authenticated Driver AVAILABLE: NO — fail-closed launch 3
  proves RequireAuthentication; live production tracking is
  `WAITING_TEAM_DEPENDENCY`.
- system-LMK / background-restriction rejection: NOT_RUN here by design
  (force-stop is the documented termination mechanism; the scenario never
  attempts an illegal background start, and no test claims OS rejection
  without executing it).

## 5. Receipts

- `process-kill-summary-DRIVER_AVAILABLE_ACTIVE_FGS-20261119-151727.md`
- `fgs-dump-prekill-DRIVER_AVAILABLE_ACTIVE_FGS-20261119-151727.txt`
- `fgs-dump-after-relaunch-DRIVER_AVAILABLE_ACTIVE_FGS-20261119-151727.txt`
- `probe-log-DRIVER_AVAILABLE_ACTIVE_FGS-20261119-151727.txt`
- `harness-console-DRIVER_AVAILABLE_ACTIVE_FGS.log` (full harness console incl. build + install + cleanup)
- `process-kill-summary-DRIVER_AVAILABLE-20261119-151856.md` (stopped control)
- `wrapper-contract/results.json` + `results.md` (45/45)

## 6. Contract-count provenance (record-accuracy reconciliation)

The pre-final-proof runner carried 38 `Run-Contract` cases: the 2026-11-19
repair-cycle receipt `results-final-37-REPAIR-20261119.json` holds 37 rows
(its last case is DRIVER_FGS_DUMPSYS_TIMEOUT_FAILS) and predates the R4
batch that added FGS_DUMPSYS_HEADERONLY_TRUNCATED (adjudicated as 38/38 in
the owner's repair audit); this final proof added 7 cases, giving the
current 45 (45 = 38 + 7, verified by both the runner case count and
results.json).
