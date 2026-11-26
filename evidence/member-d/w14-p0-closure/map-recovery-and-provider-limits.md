# Native map lifecycle and provider limits

MapLibre Compose remains pinned to 0.20.0, with its matching OpenGL runtime and
OpenFreeMap style. Provider types remain in presentation/map; domain GeoPoint,
CreateRideUseCase, stable idempotency and same-key UNKNOWN recovery are unchanged.

The [official 0.20.0 StyleLoadState contract](https://maplibre.org/maplibre-compose/api/lib/maplibre-compose/org.maplibre.compose.map/-style-load-state/index.html)
defines Ready as base style plus initial composed content, explicitly excluding
tile/animation completion. No callback or elapsed delay is treated as rendered
tile evidence. Partial/missing tiles can exist while style readiness is READY.

| Trigger | Current source behavior | Proof boundary |
|---|---|---|
| Loading remains pending | Explicit loading text; hide/reload/manual controls remain available | No timer fabricates Ready; native stall duration is not deterministically controlled |
| Style becomes Ready | Text says style ready and tiles may still be loading | No full-tile completion claim |
| Failed style/TLS/network request | Renderer callback maps Failed to unavailable notice, Retry and manual fields | Deterministic unavailable override proves presentation only; live provider outcomes recorded separately |
| Explicit reload/retry | One renderer remount per user request; readiness resets to LOADING | No automatic retry loop or new CreateRide identity |
| Pickup/dropoff reselected | Existing MapPointSelected action updates only that endpoint | Existing ViewModel map-selection tests and fixture presentation tests |
| Typed out-of-range longitude | Strict GeoPoint parse returns null; no normalized accepted marker/summary | New regression fails with original world-copy parser; canonical submit remains strict |
| Hide map / window shrinks | Native view can be removed; map height is half available height, bounded 120..340dp | Explicit outer scrolling remains; text summary/manual input do not require map gestures |
| Activity recreation | Input belongs to retained ViewModel; selection target and visibility are saveable | New test proves replacement Activity, same ViewModel, no replay; camera is not asserted |
| Background/resume | Library handles renderer lifecycle; current readiness follows real style state | Resume, camera and tile continuity require native runtime observation |

Readiness is now transient `remember` state, so saved READY from a destroyed
renderer cannot be shown before the new renderer reports its own state. Retry or
failure disposal can reset the camera; no unsupported camera persistence promise
is made. The previous source comment claiming automatic saveable camera handling
has been corrected.

The previous packaging report's MapLibre MainThreadGuard issue occurred under
the Compose instrumentation interceptor. This phase does not claim a library
fix, replace the SDK, add a credentialed tile service or suppress that failure.
The nullable readiness override remains a presentation fixture, not a native
map, retry, external TLS, camera or production CreateRide E2E oracle.

Native observations, screenshots and severity classification are in
[layout proof](map-layout-proof.md) and the [validation summary](validation-summary.md).
