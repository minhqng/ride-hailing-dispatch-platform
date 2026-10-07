# Member D — Week 5 Architectural Conventions & Platform Contracts

**Worktree / Branch:** `feature/D-W05-driver-online-location-integration`  
**Delivered Base (W4):** `82185379ace3fc641575e0b49751f724624cdaf6`  
**Target Environment:** Android 16 / API 36 (compileSdk 37, targetSdk 36, minSdk 26)  
**Status:** UNCOMMITTED for independent cumulative review  

---

## 1. Week 5 Scope and Authority Boundary

Member D owns the Android Driver mobile client platform. The primary responsibility of Week 5 is to establish the driver online/offline presentation orchestration, integrate location upload telemetry buffering and failure states, and align shared mobile platform conventions across teams.

### Authority Invariants:
- **Server Authority Finality:** Authoritative driver operational status (e.g. Offline, Online, Available, OnTrip) is exclusively determined by backend authority. Android never fabricates or optimistically advances authoritative driver state locally.
- **Fail-Closed Boundary:** Because backend driver wire endpoints are not yet mapped on the backend, the mobile platform operates with fail-closed production adapters (`UnavailableDriverRepository`, `UnavailableDriverLocationUploader`), surfacing truthful unavailable states rather than mocking network responses.
- **Local State Boundaries:** UI loading states, permission grants, location service status, and local tracking foreground service states are Android-owned lifecycle concerns and never substitute for backend business truth.

---

## 2. Four-Module Dependency Boundaries

The codebase strictly adheres to clean architectural separation across four Gradle modules:

```
:app (Composition Root & Application Host)
 ├── RideHailingApp (Application entrypoint, injects TransportConfig based on ApplicationInfo.FLAG_DEBUGGABLE)
 ├── DefaultAppContainer (Wires repositories and data sources; enforces fail-closed production bindings)
 ├── LocationForegroundService (Android Foreground Service, ongoing notification, ServiceCompat)
 └── DriverPlatformHarnessActivity (Debug-only testbed in app/src/debug)
     ├──> :presentation (Jetpack Compose, ViewModels, UI State & Actions)
     │     ├── PermissionCoordinator (Android runtime permission state machine)
     │     ├── DriverTrackingCoordinator (Legal tracking lifecycle coordination)
     │     ├── DriverHomeViewModel / DriverHomeScreen (Driver Home presentation layer)
     │     └── RiderBookingScreen / RiderBookingViewModel (Rider booking flow)
     ├──> :data (Android SDK Adapters, DataStore, Retrofit, HTTP Networking)
     │     ├── BoundedLocationBuffer (In-memory finite FIFO telemetry queue with conflation)
     │     ├── AndroidLocationSource (LocationManager adapter, GPS/Network/Passive fallback)
     │     ├── AndroidLocationServicesChecker (LocationManagerCompat.isLocationEnabled)
     │     ├── UnavailableDriverRepository / UnavailableDriverLocationUploader (Production fail-closed seams)
     │     └── FixtureDriverRepository / FixtureDriverLocationUploader (Debug test doubles)
     └──> :domain (Pure Kotlin JVM, Entities, Ports, Invariants)
           ├── DriverState, DriverStatus, LocationUploadState
           ├── DriverPlatformState, PermissionState, LocationServiceState, TrackingState
           ├── LocationSample, LocationCaptureConfig, GeoPoint
           ├── DriverRepository, DriverLocationUploader
           └── LocationServicesChecker, DriverLocationSource
```

### Module Rules:
1. **`:domain`**: Pure Kotlin JVM. Zero Android framework dependencies (`android.*`), zero Context, zero LocationManager.
2. **`:data`**: Implements domain ports (`DriverRepository`, `DriverLocationUploader`, `DriverLocationSource`, `LocationServicesChecker`). Exposes concrete infrastructure and in-memory buffering without leaking into presentation.
3. **`:presentation`**: Consumes only domain ports and models. Emits typed `UiAction` events upward and exposes immutable `StateFlow<UiState>` downward. Never imports concrete data adapters or background services directly.
4. **`:app`**: Composition root. Assembles `:presentation`, `:data`, and `:domain`. Enforces production/debug configuration and provides the application dependency container.

---

## 3. Driver Home Separated State Dimensions

To prevent state collisions and ensure that UI state never corrupts business truth, `DriverHomeUiState` separates distinct, orthogonal concerns into dedicated state dimensions:

1. **Authoritative Driver State:** Domain aggregate state (`DriverState`) reflecting backend dispatch authority.
2. **Backend/Service Reachability:** Distinguishes reachable backend operations from unreachable/unavailable platform conditions.
3. **Android Permission State:** Differentiates `NotDetermined`, `Granted(PRECISE)`, `Granted(APPROXIMATE)`, `Denied`, and `PermanentlyDenied` using `hasRequestedOnce`.
4. **Location Service State:** System-level location provider availability verified via `LocationManagerCompat.isLocationEnabled` (`Enabled` vs `Disabled`).
5. **Local Tracking State:** Foreground service tracking status (`Stopped`, `Starting`, `Running`, `Stopping`, `Error`) managed via `DriverTrackingCoordinator`.
6. **Telemetry Upload Health:** Operational upload state (`LocationUploadState`: `Idle`, `Uploading`, `Failed`, `Unavailable`) reflecting telemetry transmission health without altering authoritative driver operational state.
7. **Mutation / Loading State:** Transient operation indicators (`isRefreshing`, `isSubmittingGoOnline`, `isSubmittingGoOffline`) gating user interactions.
8. **Transient User-Facing Error State:** Error messages or banners surfaced for user feedback without mutating aggregate state.

---

## 4. BoundedLocationBuffer Policy

Telemetry capture buffering is managed by `BoundedLocationBuffer` in `:data` (`dev.ridehailing.mobile.data.location.BoundedLocationBuffer`):

- **Bounded Capacity:** Fixed upper bound capped at `DEFAULT_CAPACITY = 50` samples (`maxCapacity`). Classified as `PROPOSED_D_IMPLEMENTATION_DECISION` (a tunable mobile client engineering constraint, not a backend wire contract).
- **In-Memory Storage:** Strictly in-memory `ArrayDeque` with mutual exclusion synchronization (`synchronized(lock)`). Zero disk or DataStore persistence.
- **Overflow Eviction:** Strict FIFO eviction dropping the oldest unsent sample (`queue.removeFirst()`) when capacity is reached.
- **Stationary Conflation:** Consecutive samples within the same session having identical coordinates replace the tail sample (`queue.removeLast(); queue.addLast(sample)`), preserving fresh timestamps and non-decreasing monotonic sequences without exhausting buffer capacity on stationary telemetry.
- **Integrity:** Never mutates physical `messageId` or timestamps of retained telemetry samples.

---

## 5. Fail-Closed Repository and Uploader Composition

Because backend HTTP endpoints for driver operations are not yet available on the backend, the mobile platform enforces strict fail-closed composition:

- **`UnavailableDriverRepository`**: Implements `DriverRepository`. Returns fail-closed `Result.failure(AppErrorException(AppError.NetworkUnavailable(...)))` for queries and transition intents.
- **`UnavailableDriverLocationUploader`**: Implements `DriverLocationUploader`. Emits `LocationUploadState.Unavailable` and drains unsent buffered samples cleanly without claiming successful wire transmission.
- **Production Safety:** `DataModule` binds `UnavailableDriverRepository` and `UnavailableDriverLocationUploader` for release builds and normal debug builds.

---

## 6. Debug and Test Fixture Isolation

To prevent test doubles and mock configurations from leaking into production:

- **`FixtureDriverRepository` & `FixtureDriverLocationUploader`**: In-memory test doubles designed exclusively for unit tests and the debug harness.
- **Gating Invariant:** In `AppContainerWiringTest`, release builds strictly ignore any `useFixtures=true` configuration and unconditionally bind `UnavailableDriverRepository` and `UnavailableDriverLocationUploader`.
- **Debug Harness:** `DriverPlatformHarnessActivity` resides in `app/src/debug` and is completely stripped from release APK packaging.

---

## 7. No Real Driver HTTP Wire Implemented

Week 5 strictly honors boundary discipline:
- Zero real Driver HTTP Retrofit/wire services implemented (`DriverApiService` = absent).
- Zero concrete real driver repositories connecting to external networks (`RealDriverRepository` = absent).
- Zero concrete real HTTP telemetry uploaders connecting to external networks (`RealDriverLocationUploader` = absent).
- Zero guessed or unapproved HTTP routes added to the codebase.
- No Gateway or backend service routes mutated by Member D.

---

## 8. Cross-Team Mobile Review Conventions (D-W05-09)

As part of D-W05-09, Member D completed an independent platform review of Member A's Rider Booking vertical on `origin/feature/A-W04-trip-authority` (`ee3b477ba7c5663f91ea47b80f39cabd3ff2c2ff`).

### Bounded Review Finding:
- **Architecture Bounded Assessment:** No applicable ARCH-RH-001..006 violations were found within the reviewed Rider booking slice.
- **UDF & Compose Standards:** Verified unidirectional data flow (`RiderBookingUiState` down, `RiderBookingUiAction` up), proper state hoisting, and stateless screen content composables.
- **Type-Safe Navigation:** Verified destination routing passes primitive identifiers only (`tripId: String`), avoiding passing mutable business aggregates through routes.
- **Idempotency & Resilience:** Verified single-key lifecycle in `CreateRideUseCase`, double-tap prevention, and same-key retry upon network uncertainty.
