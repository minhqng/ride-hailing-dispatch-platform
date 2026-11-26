# Background FGS policy (F-06 §27)

## Production prevention path

`LocationForegroundService.start()` is invoked from the production tracking owner only while the Driver UI is foreground-eligible (`RideHailingNavHost` observing `DriverTrackingSession`). There is no background entry point, no notification trampoline and no exported service.

## OS-level observation (real system answer)

A debug-only probe (`app/src/debug/.../BackgroundFgsProbeActivity.kt`) is launched via adb **outside instrumentation** (instrumented processes are exempt from the background-start restriction), the app is backgrounded with `KEYCODE_HOME` (launcher is the resumed activity: `topResumedActivity=...NexusLauncherActivity`), and after 15 s in the background it invokes the unchanged production `LocationForegroundService.start(context)` exactly once.

Observed (receipt `platform/background-fgs/probe-log.txt`, `services-after.txt`, `processes.txt`):

```text
BackgroundFgsProof: launched pid=16304
BackgroundFgsProof: osRejection=ForegroundServiceStartNotAllowedException pid=16304
```

OS service dump at rejection (`services-after.txt`):

```text
infoAllowStartForeground=[... uidState: LAST; ... code:DENIED ...]
mAllowStart_noBinding=DENIED ... getFgsAllowStart=DENIED
startForegroundCount=0   app=null   createdFromFg=false
```

After force-stop no `ServiceRecord` remained; the cached-app freezer setting used only to keep the backgrounded process runnable during the window was restored to its default (`null`).

## Classification

- `OS_BACKGROUND_REJECTION: PASS` (genuine `ForegroundServiceStartNotAllowedException` from the platform).
- A client-policy prevention path also exists (only foreground-eligible UI starts tracking); it is separate from the OS proof and is not inflated into one.
- No production bypass, exported service or weakened restriction was added; the probe is debug-only and excluded from release.
