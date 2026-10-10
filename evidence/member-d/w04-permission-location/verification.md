# Member D — Week 4 Verification Evidence

**Worktree / Branch:** `feature/D-W04-driver-location-platform`  
**Base Commit (Delivered W3):** `dd4ae6eaf253ed4689e90e7828a54c772ba1e065`  
**Merge-Base with W3:** `dd4ae6eaf253ed4689e90e7828a54c772ba1e065` (Verified: Fast-forward ancestor)  
**Verification Target:** Android 16 / API 36 (compileSdk 37, targetSdk 36, minSdk 26)  
**Execution Timestamp:** 2026-10-03  
**Status:** ALL PASS (Uncommitted for independent review)

---

## 1. Automated Test Execution Summary

### 1.1 Pure Domain Tests (`:domain:test`)
- **Command:** `./gradlew :domain:test --no-daemon`
- **Result:** BUILD SUCCESSFUL (15/15 tests PASSED)
- **Suites:**
  - `dev.ridehailing.mobile.domain.driver.DriverPlatformStateTest`: 2/2 PASSED
    - `all 4 dimensions initialize independently`
    - `canStartTracking requires fine or coarse permission, enabled location service, and stopped tracking`
  - `dev.ridehailing.mobile.domain.location.LocationSampleTest`: 6/6 PASSED
    - `valid location sample passes validation`
    - `latitude out of bounds throws IllegalArgumentException`
    - `longitude out of bounds throws IllegalArgumentException`
    - `blank messageId or deviceSessionId throws IllegalArgumentException`
    - `negative sequence number throws IllegalArgumentException`
    - `non-positive timestamp throws IllegalArgumentException`
  - `dev.ridehailing.mobile.domain.error.AppErrorTest`: 7/7 PASSED
  - `dev.ridehailing.mobile.domain.map.GeoPointTest`: 4/4 PASSED
  - `dev.ridehailing.mobile.domain.auth.SessionStateTest`: 3/3 PASSED

### 1.2 Data Layer Tests (`:data:testDebugUnitTest`)
- **Command:** `./gradlew :data:testDebugUnitTest --no-daemon`
- **Result:** BUILD SUCCESSFUL (46/46 tests PASSED)
- **Suites:**
  - `dev.ridehailing.mobile.data.location.AndroidLocationSourceTest`: 11/11 PASSED (FIND-D04-02 permission-aware provider selection)
  - `dev.ridehailing.mobile.data.location.AndroidLocationServicesCheckerTest`: 1/1 PASSED
    - `isLocationEnabled_nullLocationManager_returnsFalse`
  - All existing W3 data layer test suites (34 tests) PASSED.

### 1.3 Presentation Layer Tests (`:presentation:testDebugUnitTest`)
- **Command:** `./gradlew :presentation:testDebugUnitTest --no-daemon`
- **Result:** BUILD SUCCESSFUL (42/42 tests PASSED)
- **Suites:**
  - `dev.ridehailing.mobile.presentation.platform.permission.PermissionCoordinatorTest`: 8/8 PASSED
    - `initial state is NotDetermined`
    - `checkPermission before first request does not assume permanently denied`
    - `onPermissionResult with fine granted resolves to PRECISE`
    - `onPermissionResult with coarse only resolves to APPROXIMATE`
    - `onPermissionResult denied with rationale resolves to Denied`
    - `onPermissionResult denied without rationale resolves to PermanentlyDenied`
    - `checkPermission after request initiated treats lack of rationale as PermanentlyDenied`
    - `reset restores state to NotDetermined and clears request history`
  - `dev.ridehailing.mobile.presentation.platform.tracking.DriverTrackingCoordinatorTest`: 5/5 PASSED
    - `initial tracking state is Stopped and lastSample is null`
    - `canStartTracking validates legal prerequisites`
    - `startTracking transitions to Running and updates lastSample`
    - `stopTracking transitions deterministically to Stopped`
    - `stream error transitions to TrackingState Error`
  - `dev.ridehailing.mobile.presentation.rider.booking.RiderBookingViewModelTest`: 7/7 PASSED
    - `default coordinates are valid and validated points populated`
    - `invalid coordinate string sets validation error and clears validated point`
    - `coordinates out of range produce geographic bounds validation error`
    - `identical pickup and dropoff points produce error`
    - `requesting fare preview transitions state truthfully without fabricating endpoint`
    - `submit booking calls onBookRide with validated coordinates when valid`
    - `submit booking does not invoke callback when coordinates are invalid`
  - `dev.ridehailing.mobile.presentation.driver.DriverHomeViewModelTest`: 4/4 PASSED
    - `initial load truthfully indicates dispatch service is unavailable across 4 dimensions`
    - `updating permission and location service states reflect in uiState`
    - `refresh re-checks dispatch service availability`
    - `dismiss error clears notice or restores default content`
  - All existing W3 presentation test suites (18 tests) PASSED.

### 1.4 Full Test Suite (`test`)
- **Command:** `./gradlew test --no-daemon`
- **Result:** BUILD SUCCESSFUL (116 unit tests total across 4 modules, 0 failures)
  - `:domain:test`: 24 tests PASSED
  - `:data:testDebugUnitTest`: 46 tests PASSED
  - `:presentation:testDebugUnitTest`: 42 tests PASSED
  - `:app:testDebugUnitTest`: 4 tests PASSED

---

## 2. Static Code Analysis (`lint`)

- **Command:** `./gradlew lint --no-daemon`
- **Result:** BUILD SUCCESSFUL (105 actionable tasks, 0 errors)
- **Reports:**
  - `android/presentation/build/reports/lint-results-debug.html`
  - `android/app/build/reports/lint-results-debug.html`
  - `android/data/build/reports/lint-results-debug.html`

---

## 3. Build & Artifact Assembly

- **Debug Assembly:** `./gradlew :app:assembleDebug --no-daemon` -> BUILD SUCCESSFUL (74 actionable tasks)
- **Release Assembly:** `./gradlew :app:assembleRelease --no-daemon` -> BUILD SUCCESSFUL
- **Full Build:** `./gradlew build --no-daemon` -> BUILD SUCCESSFUL (269 actionable tasks)

---

## 4. Release Isolation Verification

Inspected merged release manifest:
`android/app/build/intermediates/merged_manifest/release/processReleaseMainManifest/AndroidManifest.xml`
- `dev.ridehailing.mobile.MainActivity`: PRESENT
- `dev.ridehailing.mobile.service.LocationForegroundService`: PRESENT
- `dev.ridehailing.mobile.debug.DriverPlatformHarnessActivity`: **EXCLUDED** (0 occurrences in release manifest)
- `android.permission.ACCESS_BACKGROUND_LOCATION`: **EXCLUDED** (0 occurrences in any manifest)

---

## 5. Invariants Checklist

| Invariant | Status | Verification Detail |
| :--- | :--- | :--- |
| Zero commits / pushes / PRs created | **VERIFIED** | Working tree uncommitted for independent review |
| Baseline preserved without regressions | **VERIFIED** | All W3 tests and features pass without changes to semantics |
| No background location (`ACCESS_BACKGROUND_LOCATION`) | **VERIFIED** | Manifest contains only fine, coarse, foreground service location, notifications |
| Notification denial does not crash or block FGS | **VERIFIED** | `LocationForegroundService` uses `ServiceCompat.startForeground` safely inside try/catch |
| Differentiates `NotDetermined` from `PermanentlyDenied` | **VERIFIED** | `PermissionCoordinator` tracks `hasRequestedOnce`; verified by unit tests |
| 4 distinct dimensions on Driver Home | **VERIFIED** | Driver Home UI & ViewModel separate backend status, permissions, location services, and tracking |
| No fake backend Driver state or endpoints | **VERIFIED** | `isBackendAvailable` is false; fare preview marked unavailable; zero endpoints invented |
| Rider coordinate input & validation | **VERIFIED** | `RiderBookingScreen` & `RiderBookingViewModel` validate GeoPoint and coordinates |
| Debug harness without production role bypass | **VERIFIED** | `DriverPlatformHarnessActivity` placed in `app/src/debug`, excluded from release builds |

---

## 6. FIND-D04-02 Root-Cause Repair Verification

### 6.1 Original Defect
- **Symptom:** `AndroidLocationSource.selectBestProvider()` unconditionally selected `LocationManager.GPS_PROVIDER` whenever enabled on device.
- **Root Cause:** Android platform requires `ACCESS_FINE_LOCATION` to request GPS updates. When users selected "Approximate location" (`ACCESS_COARSE_LOCATION` only), invoking `requestLocationUpdates(GPS_PROVIDER, ...)` threw `SecurityException`, which was caught and terminated the callback flow immediately. Approximate-location users received zero location updates.

### 6.2 Repaired Behavior
- `selectBestProvider()` now inspects permission precision:
  - If `ACCESS_FINE_LOCATION` is granted: selects `LocationManager.GPS_PROVIDER` (if enabled), falling back to `NETWORK_PROVIDER` or `PASSIVE_PROVIDER`.
  - If `ACCESS_COARSE_LOCATION` only is granted: skips `GPS_PROVIDER` and selects `LocationManager.NETWORK_PROVIDER` (or `PASSIVE_PROVIDER`). Returns `null` if only GPS is enabled, without attempting an illegal registration.
  - If neither permission is granted: returns `null` and closes flow immediately without querying providers.

### 6.3 Live Android 16 / API 36 Emulator Results
- **Device:** `Pixel_8` AVD (`sdk_gphone64_x86_64`), Android 16 (API 36).
- **Approximate Location Execution:**
  - `ACCESS_COARSE_LOCATION`: `granted=true`.
  - `ACCESS_FINE_LOCATION`: `granted=false`.
  - Launched `DriverPlatformHarnessActivity`. Tapped "Start FGS".
  - Provider selected: `LocationManager.NETWORK_PROVIDER` (GPS was enabled on device but correctly avoided).
  - Dumpsys verification: `isForeground=true`, `foregroundTypes=0x00000008` (`FOREGROUND_SERVICE_TYPE_LOCATION`).
  - Zero `SecurityException` thrown. Zero fatal crashes or ANR traces in logcat.
  - Tapped "Stop FGS": Dumpsys confirms `User 0 active services: (nothing)` cleanly torn down.
- **Precise Location Regression Check:**
  - `ACCESS_FINE_LOCATION`: `granted=true`.
  - Tapped "Start FGS". Selected `GPS_PROVIDER`.
  - Injected 3 test mock fixes via `adb emu geo fix`:
    - Fix 1: Lat 10.764622, Lon 106.662172, Accuracy 5.0m, Session `6301267d-7fec-4715-9a8c-fdbb759200f5`
    - Fix 2: Lat 10.764722, Lon 106.662272, Accuracy 5.0m, Session `6301267d-7fec-4715-9a8c-fdbb759200f5`
    - Fix 3: Lat 10.765622, Lon 106.663172, Accuracy 5.0m, Session `6301267d-7fec-4715-9a8c-fdbb759200f5`
  - Monotonic sequence numbers and stable session ID verified. Stopped cleanly. Zero crashes.
