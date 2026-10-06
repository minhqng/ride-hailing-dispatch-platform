# Member D — Week 5 Hardening Conventions & Architectural Contracts

**Worktree / Branch:** `feature/D-W05-driver-online-location-integration`  
**Base Commit (Delivered W4):** `82185379ace3fc641575e0b49751f724624cdaf6`  
**Phase:** Week 5 Pre-Feature Hardening Slice (W1–W4 Hardening)  
**Status:** UNCOMMITTED for independent review  

---

## 1. Module Boundaries & Architectural Invariants

```
:app (Composition Root & Platform Services)
 ├── RideHailingApp (Application entry point, explicitly injects TransportConfig based on ApplicationInfo.FLAG_DEBUGGABLE)
 ├── DefaultAppContainer (Factory for app-wide singletons, data sources, and repositories)
 ├── LocationForegroundService (FGS lifecycle, ServiceCompat, notification)
 └── DriverPlatformHarnessActivity (Debug-only platform testbed in app/src/debug)
     ├──> :presentation (Jetpack Compose, ViewModels, UI State/Actions)
     │     ├── PermissionCoordinator (Permission state machine & rationale disambiguation)
     │     ├── DriverTrackingCoordinator (Tracking stream lifecycle & fail-safe termination)
     │     └── DriverHomeScreen / RiderBookingScreen
     ├──> :data (Android SDK Adapters, DataStore, Retrofit, Network Transport)
     │     ├── TransportConfig (Transport parameters; fail-closed default isDebug = false)
     │     ├── AndroidLocationSource (LocationManager adapter, GPS/Network/Passive fallback)
     │     └── AndroidLocationServicesChecker (LocationManagerCompat.isLocationEnabled)
     └──> :domain (Pure Kotlin JVM, Entities, Ports, Invariants)
           ├── DriverPlatformState, PermissionState, LocationServiceState, TrackingState
           ├── LocationSample, LocationCaptureConfig, DriverLocationSource
           └── LocationServicesChecker
```

### Invariants:
1. **`:domain`**: Strictly pure Kotlin JVM. Zero Android framework dependencies (`android.*`), Zero LocationManager, Zero Context.
2. **`:data`**: Implements domain ports (`LocationServicesChecker`, `DriverLocationSource`). Provides `TransportConfig` with secure fail-closed defaults.
3. **`:presentation`**: Coordinates UI presentation. Strictly consumes domain types and coordinates permission and tracking lifecycle without direct dependency on `:data` or background services.
4. **`:app`**: Composition root. Owns `RideHailingApp`, `LocationForegroundService`, and `DefaultAppContainer`. Explicitly computes and passes environment-derived flags to dependencies.

---

## 2. Hardening Slice Implementation Details

### 2.1 FIND-D04-06: DriverTrackingCoordinator Stream Termination Lifecycle
- **Vulnerability / Defect:** `DriverTrackingCoordinator.startTracking()` previously set `_trackingState` to `TrackingState.Running(sessionId, startedAt)` and collected `locationSource.updates(captureConfig)`. If the upstream location stream finished normally (e.g. empty flow, finite sequence, or explicit source completion), the coroutine finished while `_trackingState.value` remained indefinitely in `TrackingState.Running`.
- **Architectural Fix:**
  - Wrapped collection loop in a `try ... finally` block.
  - In `finally`, if `_trackingState.value is TrackingState.Running`, atomically transitions to `TrackingState.Stopped`.
  - If the flow terminated abnormally due to an exception caught by `.catch { ... }`, `_trackingState` is set to `TrackingState.Error(...)`, which is preserved without being overwritten by `finally`.
- **Contracts Preserved:**
  - `startTracking()` returns `true` on valid transition, `false` if prerequisites are not met.
  - Explicit `stopTracking()` cancels tracking job and transitions to `TrackingState.Stopped`.
  - Normal stream exhaustion guarantees return to `TrackingState.Stopped`.

### 2.2 FIND-D03-01: TransportConfig Fail-Closed Default & Explicit App Composition
- **Vulnerability / Defect:** `TransportConfig.isDebug` previously defaulted to `true`. Because `:app` had `buildFeatures { buildConfig = false }`, `RideHailingApp.onCreate()` initialized `DefaultAppContainer(this)` without an explicit `TransportConfig`, causing release builds to inherit `isDebug = true` (enabling HTTP logging interceptors and insecure diagnostics in production).
- **Architectural Fix:**
  - Changed `TransportConfig.isDebug: Boolean = false` constructor default in `:data`. Any unconfigured or default instantiation now fails closed.
  - In `RideHailingApp.onCreate()`, dynamically evaluated debuggability via pure Android framework flags:
    ```kotlin
    val isDebug = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    container = DefaultAppContainer(
        context = this,
        transportConfig = TransportConfig(isDebug = isDebug)
    )
    ```
  - Debug builds (packaged with `debuggable = true`) evaluate `isDebug = true`.
  - Release builds (packaged with `debuggable = false`) evaluate `isDebug = false`.
  - Requires zero buildConfig Gradle mutations, zero reflection, and zero unsafe assumptions.

---

## 3. Unchanged Accepted Baseline Items

The following accepted historical findings from previous review checkpoints are preserved strictly without modification in this hardening slice:

1. **`FIND-D04-01`**:
   - `PermissionCoordinator.hasRequestedOnce` is stored in memory and resets across process death/recreation.
   - Decision: Preserved without code modification; persistent storage of permission request counts across process death is deferred.
2. **`FIND-D04-03`**:
   - `LocationForegroundService` exposes companion-object StateFlows consumed only by the debug harness; production correctness does not depend on them.
   - Decision: Preserved without code modification.
3. **`FIND-D04-04`**:
   - Rider booking production UI contains technical copy concerning authoritative server fare calculation.
   - Decision: Preserved without code modification; user-facing copy polish belongs to future Rider feature iterations.
4. **`FIND-D04-05`**:
   - Historical Week 4 test-count reporting discrepancy; reconciled evidence, not a production code defect.
   - Decision: Preserved without code modification.
5. **`FIND-D03-02`**:
   - `X-Correlation-Id` is a replaceable local convention and not a frozen backend wire contract.
   - Decision: Preserved without code modification.

---

## 4. Platform Architectural Invariants

The following verified platform architectural invariants remain strictly enforced across modules:

1. **Backend Driver Authority Remains Fail-Closed:**
   - Evaluated from backend wire status; while backend dispatch endpoints are disconnected, production state remains `isBackendAvailable = false` and `backendStatusText = "Dispatch status unavailable"`.
   - No mock dispatch statuses (`OFFLINE` or `AVAILABLE`) are fabricated in production code.
2. **Foreground Service Notification Contract:**
   - Notification channel and foreground service notification are ongoing and non-cancellable (`setOngoing(true)`).
3. **Coarse-Location Provider Fallback:**
   - Permission-aware provider fallback in `AndroidLocationSource` respects system location permissions without leaking fine-location accuracy to coarse clients.
4. **Permission Rationale Handling:**
   - Initial state before user request does not falsely diagnose `PermanentlyDenied`.
5. **Token and Auth Retry Behavior:**
   - Token refresh retry and backoff behavior remain unchanged.

---

## 5. Platform & Security Invariants

- **Android 16 (API 36) Compliance:**
  - Target SDK: 36; Compile SDK: 37; Min SDK: 26.
  - Foreground Service: `android:foregroundServiceType="location"`.
  - Background Location Permission: **Zero** `ACCESS_BACKGROUND_LOCATION` declarations.
- **Wire Contract Security:**
  - No speculative API endpoints added.
  - HTTP logging interceptor disabled in release builds.
- **Scope Boundary:**
  - Zero W5 feature tasks (`D-W05-01` through `D-W05-11`) started.
  - All changes restricted strictly to W1–W4 hardening fixes and regression tests.
