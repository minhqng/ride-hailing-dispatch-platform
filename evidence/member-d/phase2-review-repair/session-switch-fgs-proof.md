# Session switch/logout and FGS fencing (F-06 §24)

Test: `android/app/src/androidTest/.../TrackingSessionFencingTest.kt`, run on `emulator-5560` (API 36) via `am instrument`; receipts `platform/tracking-session-fencing-run.txt` and `platform/fencing-rotation-metrics.txt`.

## Proven with real OS state

For both logout and principal replacement:

1. A production-observed session A starts legal user-visible tracking by binding a grant (`driverLifecycleSessionStore`) and launching the production `RideHailingNavHost` fixture host; the real `LocationForegroundService` starts and its ongoing notification exists (`dumpsys notification` contains `driver_location_tracking`).
2. Logout via the production `authRepository.logout()` (case 1) or session replacement via `driverLifecycleSessionStore.bindAuthenticatedDriver("platform-driver-b")` (case 2).
3. The coordinator stops; the real service leaves foreground; `dumpsys activity services` contains no `ServiceRecord{...LocationForegroundService}`; the old session's location sample is rejected by the real `DriverSessionGrants` (`canUpload=false` both before and after a subsequent session bind).
4. No duplicate collectors (`collectors=1`), zero business mutations (`online/offline=0`), and no sample from session A survives (`lastSample` null).

Observed log lines (verbatim):

```text
SessionFgsProof: replacement=false beforeForeground=true notification=true afterForeground=false oldSampleAuthorized=false collectors=1 businessMutations=0
SessionFgsProof: replacement=true  beforeForeground=true notification=true afterForeground=false oldSampleAuthorized=false collectors=1 businessMutations=0
```

## Honest boundaries

- Synthetic locations only; no authenticated production `GoOffline` was claimed from a fixture service stop.
- The lifecycle store/grant primitives are the existing production implementations; the fixture only supplies the session identifiers.

## Cleanup

Each case stops the service, closes the fixture, clears the store and asserts the environment returns to no-service state.
