# R-02 — Rider window-resize proof repair

## Review failure

`RiderHomeWindowResizeTest` failed both positive tests by 20 s timeout on the API36
1080x1920 @420 profile while passing on the historical 1920x720 profile.

## Source-level root cause (confirmed by the leader's inspection)

The published target selection was:

```kotlin
fun targetSize(): String {
    val base = parseOverride(shell("wm size")) ?: physicalSize()
    return if (base == "1080x2400") "1200x2000" else "1080x2400"
}
```

On a portrait 1080x1920 display the target becomes `1080x2400`: physical height changes,
**measured configuration width does not** (1080 px stays 1080 px), so
`configurationWidth(scenario) != before.configurationWidthDp` can never become true. The
test waited the full 20 s and failed. The assertion was correct; the stimulus was
ineffective.

Device confirmation (run-20261126-1225-resize-root-cause/observation.txt):

```text
baseline:  init=1080x1920 420dpi ... cur=1080x1920 app=1080x1920
legacy target 1080x2400: Override size: 1080x2400 ... cur=1080x2400 app=1080x2400
```

The application window width (and therefore `screenWidthDp` = 1080×160/420 = 411) is
identical before and after the legacy target; only the height changes.

## Production-style repair (test harness, same for both hosts)

- `targetSize()` now derives the target from the live display size **and density**:
  width delta ≥ max(240 px, 48 dp at the current density), with the height scaled
  proportionally so the aspect ratio and orientation stay stable.
  - 1080x1920 @420 → **840x1493**, widthDp **411 → 320** (measured).
  - 1920x720 @320 → **1680x630**, widthDp **960 → 840** (measured).
- The existing width-change oracle is kept (not deleted, timeout not increased).
- Cleanup now returns an explicit failure when `wm size` does not converge; the test fails
  instead of reporting a completed device proof with a leaked override. Any earlier
  failure is preserved with the cleanup error suppressed onto it.
- New negative control `ineffectiveNoOpResizeDoesNotChangeConfigurationWidth`: re-requests
  the *current* display size and asserts the same bounded wait times out with no width
  change. This proves the positive oracle cannot pass on an ineffective resize. Android
  does not surface an “Override size” line when the requested size equals the active
  display, so the no-op path deliberately skips the override assertion.

## Preserved guarantees

Activity/ViewModel identity assertions, canonical Trip identity, exactly one canonical
read, zero create/cancel/byId reads, zero recovery mutations, the real “View active trip”
navigation interaction, and restoration of the original display state are all unchanged.

## Device results

| Profile | default-resize recreate | in-place resize | no-op negative control |
|---|---|---|---|
| API36 1080x1920 @420 (swiftshader_indirect) | PASS | PASS | PASS |
| API36 1920x720 @320 override (swiftshader_indirect) | PASS | PASS | PASS |

Measured metrics (`RiderHomeResizeProof` logcat):

```text
focused 420 run:
resize-in-place verified widthDp=411->320 target=840x1493 densityDpi=420
full-suite 420 run (presentation-connected-metrics.txt):
resize-recreate  verified widthDp=411->320 target=840x1493 densityDpi=420 (creations=3, gets=1)
no-op-resize     verified widthDp=411 unchanged size=1080x1920
focused 320 run:
resize-recreate  verified widthDp=960->840 target=1680x630 densityDpi=320  (creations=3, gets=1)
resize-in-place  verified widthDp=960->840 target=1680x630 densityDpi=320
no-op-resize     verified widthDp=960 unchanged size=1920x720
window size restored to physical / 1920x720 (both runs)
```

Raw XML and logs: `run-20261126-1142-focused-resize-1080x1920-420/`,
`run-20261126-1147-focused-resize-1920x720-320/` (XML preserved immediately after each
run). Device dumps confirm the emulator was restored to physical 1080x1920 @420 after the
second profile.
