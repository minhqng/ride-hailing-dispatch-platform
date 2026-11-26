# FGS lifecycle evidence (D-W13-11 / D-W14-11)

Environment and raw data: same as `permission-matrix.md`.

## Executed

| Case | Observation | Result |
|---|---|---|
| Visible user-initiated start (precise + notifications granted) | `dumpsys activity services`: LocationForegroundService record present, `isForeground=true`; app UI `FGS Running: true`; same PID | PASS |
| Background transition (Home) | Same PID, service record still present and foreground | PASS |
| Return to app | Same PID/service; UI `FGS Running: true` | PASS |
| Explicit stop | Service record removed, `isForeground=false`; UI `FGS Running: false` | PASS |
| Revoke FINE/COARSE while FGS active | OS killed the app process; `pidof` empty; no service record | PASS |
| Process destruction with active FGS | Historical `DRIVER_AVAILABLE_ACTIVE_FGS` proof retained: real force-stop, no ghost FGS after relaunch | PASS |
| Resize/recreation | App-level `TrackingWindowResizeTest` 2/2 PASS: one service start, same service identity, ViewModel survives, no duplicate command | PASS |

## NOT_RUN

- OS-level background-start rejection (Android 12+ start restriction). It was
  not observed with a supported mechanism; no policy test is claimed as an OS
  rejection.
- Explicit production `GoOffline` (requires an authenticated Driver and
  backend); the harness stop button is not a business offline proof.
- Session switch/logout during capture (no authenticated session).
- Terminal lifecycle beyond explicit stop/force-stop.

## Invariants preserved

```text
FGS_RUNNING != DRIVER_AVAILABLE
BACKEND_AVAILABLE != TRACKING_RUNNING
LOCAL_LOCATION != BUSINESS_AUTHORITY
NO_STALE_SESSION_UPLOAD
```

The debug harness starts the foreground service from a visible foreground
activity with an explicit user action. No production tracking/relay was enabled
and no location sample was uploaded.
