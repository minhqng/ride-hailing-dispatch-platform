# Permission and foreground-service acceptance

The full canonical permission matrix remains NOT_RUN until every OS case below
has executed. A task-owned API 36 image was provisioned after the initial API
37.2 instrumentation incompatibility. Its verified image revision, emulator
configuration and fresh API 36 results are recorded in validation-summary.md.
No physical device, backend session or real location upload is claimed.

## Runnable matrix

Install the current debug APK on an isolated authorized API 36 emulator. Select
one serial with `adb -s SERIAL`; record `getprop ro.build.version.sdk`, model,
`wm size` and `wm density`. Use DriverPlatformHarnessActivity for OS state
inspection and the authenticated Driver Home only when real credentials/services
are provisioned. Always restore settings and revoke test grants after execution.

| Case | Procedure | Independent expected observation | Canonical result |
|---|---|---|---|
| No permission | Clean test install, open Driver Home | No capture/FGS; explain grant requirement | NOT_RUN |
| Approximate | Grant COARSE only through OS prompt | APPROXIMATE capability; no precise claim | NOT_RUN |
| Precise | Grant FINE + COARSE | PRECISE capability; backend GoOnline remains separate | NOT_RUN |
| Denied | Deny prompt once | Rationale/retry, no capture | NOT_RUN |
| Permanently denied | Repeat denial / OS user-fixed setting | App Settings path, no repeated prompt loop | NOT_RUN |
| Revoke active | Start legal fixture capture then revoke via Settings | Capture interrupted; no stale-session upload or availability claim | NOT_RUN |
| Services off | Toggle Location in system Settings | Disabled services notice and no legal capture claim | NOT_RUN |
| Settings return | Grant/revoke while Settings foreground then return | Fresh OS permission/service inspection, no implicit GoOnline | NOT_RUN |
| Foreground/background | Legal visible start, Home, resume | Truthful tracking state, no unauthorized background start | NOT_RUN |
| Session switch/logout | End session during pending upload | Grant/epoch fenced, samples cleared, no old-account upload | NOT_RUN |

Existing PermissionCoordinator tests cover grant/denial state mapping, not OS
permission behavior. Existing DriverHomePermissionScreenTest covers presentation.
DriverTrackingCoordinator, DriverSessionGrantStore and RealDriverLocationUploader
tests cover local lifecycle/session fences. JVM PASS is not a permission grant.

## Source review

- App manifest requests foreground COARSE/FINE, FOREGROUND_SERVICE,
  FOREGROUND_SERVICE_LOCATION and POST_NOTIFICATIONS; no background location.
- LocationForegroundService is non-exported and declares location type. It
  promotes with ServiceCompat, uses a notification and START_NOT_STICKY, and
  refuses null/unknown restart intents. Start errors become visible failure.
- Production NavHost observes the retained tracking coordinator; the action
  mapping avoids a second service start after Activity recreation. Non-running
  tracking releases a stale service. The service itself is not assignment authority.
- Driver Home's mutation fence checks canonical state, permission, services,
  reconciliation and session status; session/assignment fencing stays unchanged.
- Existing active-FGS process evidence uses a DEBUG fixture sample and no real
  uploader. A location ServiceRecord with isForeground=true and type 0x8 is
  stronger evidence than the local running boolean, but not backend availability.

Invariants preserved: FGS_RUNNING != DRIVER_AVAILABLE;
BACKEND_AVAILABLE != TRACKING_RUNNING; LOCAL_LOCATION is not assignment authority;
NO_STALE_SESSION_UPLOAD; NO_UNAUTHORIZED_BACKGROUND_START.

The old active-FGS receipt proves force-stop cleanup, not OS background rejection.
Use the existing process harness for that boundary and retain NOT_RUN for any
restriction or permission case not actually exercised.

## Fresh bounded OS evidence, 2026-11-25

TrackingWindowResizeTest passes 2/2 on the final debug candidate. Actual
AppNavHost wiring starts the real OS location FGS from a visible test Activity
under explicitly simulated Driver authority. Dumpsys verifies isForeground=true,
stable service identity/lastStartId=1 across width823->658dp, one collector and
zero repository mutations. The recreation case replaces Activity while retaining
ViewModel; the in-place case retains both. Each test verifies service shutdown
and window restoration. These are fixture authority plus real OS service/window
observations, not authenticated Driver availability or real location uploads.

The existing active-FGS process harness also passes freshly: pre-kill PID4112,
verified absence after force-stop, new PID4201, fixture Driver refetch count1,
GoOnline/GoOffline counts0, stopped tracking and OS FGS absence after relaunch.
Its production-session control remains fail-closed. Cleanup passes and revokes
all three fixture grants. It proves force-stop, not system LMK or OS rejection
of an illegal background start. Full canonical lifecycle and permission matrix
rows above remain NOT_RUN. Raw receipts are under artifacts/process/ and the
FGS resize XML/Logcat; final source/artifact hashes are in the manifest.
