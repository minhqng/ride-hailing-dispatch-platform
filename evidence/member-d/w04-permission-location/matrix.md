# Member D — Week 4 Traceability & Contract Matrix

## 1. Issue Implementation Traceability

| Issue Pack | Responsibilities & Invariants | Implementation File(s) | Test File(s) | Status |
| :--- | :--- | :--- | :--- | :--- |
| **D-W04-01** | `DriverPlatformState` 4-dimensional domain models (`PermissionState`, `LocationServiceState`, `TrackingState`, `DriverPlatformState`) | `PermissionState.kt`<br>`LocationServiceState.kt`<br>`TrackingState.kt`<br>`DriverPlatformState.kt` | `DriverPlatformStateTest.kt` | **DONE** |
| **D-W04-02** | `PermissionCoordinator` presentation coordinator; differentiates `NotDetermined` from `PermanentlyDenied` using `hasRequestedOnce`; maps coarse/fine | `PermissionCoordinator.kt` | `PermissionCoordinatorTest.kt` | **DONE** |
| **D-W04-03** | `LocationServicesChecker` domain port and `AndroidLocationServicesChecker` data adapter using `LocationManagerCompat.isLocationEnabled` | `LocationServicesChecker.kt`<br>`AndroidLocationServicesChecker.kt` | `AndroidLocationServicesCheckerTest.kt` | **DONE** |
| **D-W04-04** | `DriverLocationSource` domain port and `AndroidLocationSource` data adapter; permission-aware GPS/Network/Passive provider fallback (FIND-D04-02); domain `LocationSample` validation | `DriverLocationSource.kt`<br>`LocationCaptureConfig.kt`<br>`LocationSample.kt`<br>`AndroidLocationSource.kt` | `LocationSampleTest.kt`<br>`AndroidLocationSourceTest.kt` | **DONE** |
| **D-W04-05** | `LocationForegroundService` skeleton; `foregroundServiceType="location"`; ongoing notification; ServiceCompat start/stop; safe exception handling | `LocationForegroundService.kt`<br>`AndroidManifest.xml` | `DriverPlatformHarnessActivity.kt`<br>`AppContainerWiringTest.kt` | **DONE** |
| **D-W04-06** | `DriverTrackingCoordinator` legal visible-start coordinator; validates prerequisites; prevents premature start | `DriverTrackingCoordinator.kt` | `DriverTrackingCoordinatorTest.kt` | **DONE** |
| **D-W04-07** | Deterministic local tracking stop; cancels coroutines; cleans up notification; resets state | `DriverTrackingCoordinator.kt`<br>`LocationForegroundService.kt` | `DriverTrackingCoordinatorTest.kt` | **DONE** |
| **D-W04-08** | Driver Home 4-dimensional platform UI; displays all 4 dimensions in dedicated product-facing cards; disables start when backend is disconnected | `DriverHomeScreen.kt`<br>`DriverHomeViewModel.kt`<br>`DriverHomeUiState.kt`<br>`DriverHomeUiAction.kt` | `DriverHomeViewModelTest.kt` | **DONE** |
| **D-W04-09** | Member B GoOnline/location contract pairing; maintains seam without fabricating HTTP endpoints or wire DTOs | `DriverHomeViewModel.kt`<br>`DefaultAppContainer.kt` | `DriverHomeViewModelTest.kt` | **TEAM_DEPENDENCY** |
| **D-W04-10** | Platform/device test matrix & debug harness (`DriverPlatformHarnessActivity` in `app/src/debug`); excluded from release builds | `DriverPlatformHarnessActivity.kt`<br>`app/src/debug/AndroidManifest.xml` | `assembleRelease` manifest verification | **DONE** |
| **Doc04 Rider** | Rider coordinate pickup/dropoff booking form; `GeoPoint` validation; `FarePreviewState` contract representation; Member A CreateRide handoff seam | `RiderBookingScreen.kt`<br>`RiderBookingViewModel.kt`<br>`RiderBookingUiState.kt`<br>`RiderBookingUiAction.kt`<br>`RiderGraph.kt` | `RiderBookingViewModelTest.kt` | **DONE** |

---

## 2. Cross-Team Dependency Status Matrix

| Team Member | Domain / Surface | Remote Branch Inspected | Status | Week 4 Impact & Architecture |
| :--- | :--- | :--- | :--- | :--- |
| **Member A** | Trip Authority / Lifecycle | `origin/feature/A-W04-trip-authority` | **AVAILABLE** (Partial) | `POST /rides` (CreateRide) and `GET /rides/active` present. Rider booking form created with domain `GeoPoint` validation and handoff seam. Notice: Member A has NOT implemented a `/fare/preview` endpoint; `FarePreviewState` is preserved truthfully as an unavailable screen state without fabricating server endpoints. |
| **Member B** | Driver Dispatch / Telemetry | `origin/feature/B-W04-fsm-projection` | **MISSING** (Wire Endpoints) | Branch contains domain entity definitions (`LocationSample` fields matching: `MessageId`, `DeviceSessionId`, `SequenceNo`, `CapturedAt`, `Lat`, `Lon`), but **no HTTP endpoints or controllers mapped in `Program.cs`**. D-W04-09 preserved cleanly as `TEAM_DEPENDENCY`. |
| **Member C** | Identity / Auth / Session | `origin/feature/C-...` (none exist) | **MISSING** | Auth repository and session boundary remain fail-closed. Driver role check stays fail-closed in production; debug testing is enabled exclusively via `DriverPlatformHarnessActivity` without role bypass. |

---

## 3. Provider Selection Matrix (FIND-D04-02 Root-Cause Repair)

| Granted Permissions | Enabled Device Providers | Selected Provider | Rationale / Rule |
| :--- | :--- | :--- | :--- |
| **Fine + Coarse** | GPS, Network | `LocationManager.GPS_PROVIDER` | Fine permission held; GPS is preferred when available. |
| **Fine + Coarse** | Network only (GPS disabled) | `LocationManager.NETWORK_PROVIDER` | Fallback to Network when GPS is disabled. |
| **Coarse Only** | GPS, Network | `LocationManager.NETWORK_PROVIDER` | GPS requires fine permission; coarse-only selects compatible Network provider. |
| **Coarse Only** | GPS, Passive (Network unavailable) | `LocationManager.PASSIVE_PROVIDER` | GPS requires fine permission; coarse-only falls back to compatible Passive provider. |
| **Coarse Only** | GPS only | `null` (No compatible provider) | GPS cannot be used with coarse-only; deterministic null without attempting invalid registration. |
| **Coarse Only** | None | `null` (No compatible provider) | Empty providers yields clean null return. |
| **None** | GPS, Network, Passive | `null` (No permission) | Zero location permissions closes flow immediately before querying providers. |
