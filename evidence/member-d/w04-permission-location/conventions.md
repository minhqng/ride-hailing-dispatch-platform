# Member D — Week 4 Architectural Conventions & Platform Contracts

## 1. Module Boundaries & Dependency Inversion

```
:app (Composition Root & Platform Services)
 ├── LocationForegroundService (FGS skeleton, ServiceCompat, notification)
 ├── DriverPlatformHarnessActivity (Debug-only platform testbed in app/src/debug)
 ├──> :presentation (Jetpack Compose, ViewModels, UI State/Actions)
 │     ├── PermissionCoordinator (Permission state machine & rationale disambiguation)
 │     ├── DriverTrackingCoordinator (Legal tracking lifecycle coordinator)
 │     ├── DriverHomeViewModel / DriverHomeScreen (4-dimensional platform UI)
 │     └── RiderBookingViewModel / RiderBookingScreen (Coordinate validation & FarePreviewState)
 ├──> :data (Android SDK Adapters, DataStore, Retrofit)
 │     ├── AndroidLocationSource (LocationManager adapter, GPS/Network/Passive fallback)
 │     └── AndroidLocationServicesChecker (LocationManagerCompat.isLocationEnabled)
 └──> :domain (Pure Kotlin JVM, Entities, Ports, Invariants)
       ├── DriverPlatformState, PermissionState, LocationServiceState, TrackingState
       ├── LocationSample, LocationCaptureConfig, DriverLocationSource
       └── LocationServicesChecker
```

- **`:domain`**: Strictly pure Kotlin JVM. Zero Android framework (`android.*`), Zero LocationManager, Zero Context.
- **`:data`**: Implements domain ports (`LocationServicesChecker`, `DriverLocationSource`). Provides fallback providers and maps framework `Location` to domain `LocationSample`.
- **`:presentation`**: Coordinates UI presentation. Strictly consumes domain types and coordinates permission and tracking lifecycle without direct dependency on `:data` or background services.
- **`:app`**: Composition root. Owns `LocationForegroundService` and `DriverPlatformHarnessActivity` (in `src/debug`).

---

## 2. Driver Platform State: 4 Independent Dimensions

To prevent state collisions and avoid fabricating backend authority, the driver platform state strictly separates 4 orthogonal dimensions:

1. **Authoritative Backend Driver Status:**
   - Evaluated from Member B wire status.
   - While Member B wire endpoints are missing, stays `isBackendAvailable = false`, `backendStatusText = "Dispatch status unavailable"`.
   - Never fabricates `OFFLINE` or `AVAILABLE` as authoritative states.
2. **Runtime Permission State:**
   - Differentiates `NotDetermined`, `Granted(PRECISE)`, `Granted(APPROXIMATE)`, `Denied`, and `PermanentlyDenied`.
   - Before any user request has occurred, `shouldShowRequestPermissionRationale() == false` does NOT imply `PermanentlyDenied`. The `PermissionCoordinator` tracks `hasRequestedOnce` to disambiguate.
3. **Device System Location Services State:**
   - Uses `LocationManagerCompat.isLocationEnabled` across API 26-36.
   - States: `Enabled` vs `Disabled`.
4. **Local Platform Tracking State:**
   - Lifecycle: `Stopped` -> `Starting` -> `Running` -> `Stopping` -> `Stopped` (or `Error`).
   - Managed locally by `DriverTrackingCoordinator` and `LocationForegroundService`.

### Critical Invariant: Production Tracking Start Gate
In production Driver Home, `canStartTracking` is `false` if `isBackendAvailable == false`, preventing local tracking activation when dispatch cannot accept it.
For manual and automated device testing, `DriverPlatformHarnessActivity` in `app/src/debug` allows directly validating Android OS location, notification permissions, and foreground service without requiring fake backend bypass.

---

## 3. Location Permissions & Android 16 (API 36) Compliance

1. **No Background Location (`ACCESS_BACKGROUND_LOCATION`):**
   - Strictly prohibited (ARCH-RH invariant).
   - Location updates while the app is in background are legally driven by a foreground service with `foregroundServiceType="location"`.
2. **Foreground Service Permission (`FOREGROUND_SERVICE_LOCATION`):**
   - Declared in `AndroidManifest.xml` alongside `FOREGROUND_SERVICE`.
   - Required on Android 14+ (API 34+) and Android 16 (API 36).
3. **Notification Permission Decoupling:**
   - `POST_NOTIFICATIONS` (API 33+) is requested for tray visibility, but is **NOT** a technical prerequisite for starting `LocationForegroundService`.
   - If notification permission is denied, `ServiceCompat.startForeground` still succeeds legally; the system displays the running app in Task Manager. The app does NOT crash and does NOT block tracking.

---

## 4. Location Sample Domain Invariants

Every `LocationSample` satisfies:
- `latitude` in `[-90.0, 90.0]`, finite, not NaN.
- `longitude` in `[-180.0, 180.0]`, finite, not NaN.
- `capturedAt > 0` (epoch milliseconds).
- `sequenceNo >= 0` (monotonic within a tracking session).
- `messageId` and `deviceSessionId` non-blank.
- `accuracyMeters >= 0` if present, finite.

---

## 5. Rider Booking & Fare Preview Screen Contract

- Validates pickup and dropoff coordinates locally via domain `GeoPoint`.
- Enforces `pickup != dropoff` and valid geographic bounds.
- `FarePreviewState` exposes screen contract (`NotRequested`, `Loading`, `Available`, `Unavailable`).
- Because Member A has not published a `/fare/preview` endpoint in W4 (only `POST /rides`), the UI truthfully reports `FarePreviewState.Unavailable("Authoritative fare estimate is calculated by server upon ride creation.")`. Zero endpoints are fabricated.
