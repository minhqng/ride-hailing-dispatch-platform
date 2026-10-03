# Member D — Week 3 Verification Evidence

**Worktree / Branch:** `feature/D-W03-data-networking-shell`  
**Base Commit (Delivered W2):** `1b130185fac1ba484e5665342d52d4a86aff586d`  
**Verification Target:** Android 16 / API 36 (compileSdk 37, targetSdk 36, minSdk 26)  
**Execution Timestamp:** 2026-10-03  
**Status:** ALL PASS (Uncommitted for independent review)

---

## 1. Automated Test Execution Summary

### 1.1 Pure Domain Tests (`:domain:test`)
- **Command:** `./gradlew :domain:test --no-daemon`
- **Result:** BUILD SUCCESSFUL (4 actionable tasks, 0 failures)
- **Suites:**
  - `dev.ridehailing.mobile.domain.error.AppErrorTest`: 7/7 PASSED
    - Validation error default retry directive (`DO_NOT_RETRY`)
    - Auth error default retry directive (`REAUTH_OR_USER_ACTION`)
    - Conflict error default retry directive (`REFRESH_RESOURCE`)
    - Unknown outcome error retry directive (`RECONCILE_EXISTING`)
    - Transient error default retry directive (`RETRY_SAME_COMMAND`)
    - Network unavailable retry directive (`RETRY_SAME_COMMAND`)
    - Terminal error retry directive (`SHOW_TERMINAL_RESULT`)
  - `dev.ridehailing.mobile.domain.map.GeoPointTest`: 4/4 PASSED
    - Coordinate initialization & precision
    - Boundary coordinates (-90/90, -180/180)
    - Latitude out-of-bounds validation (`IllegalArgumentException`)
    - Longitude out-of-bounds validation (`IllegalArgumentException`)
  - `dev.ridehailing.mobile.domain.auth.SessionStateTest`: 3/3 PASSED
  - `dev.ridehailing.mobile.domain.foundation.FoundationTest`: 1/1 PASSED

### 1.2 Data Layer Tests (`:data:testDebugUnitTest`)
- **Command:** `./gradlew :data:testDebugUnitTest --no-daemon`
- **Result:** BUILD SUCCESSFUL (36 tests, 0 failures)
- **Suites:**
  - `dev.ridehailing.mobile.data.remote.client.HttpConfigurationTest`: 3/3 PASSED
    - Bounded timeouts (5s connect, 7s read, 9s write)
    - Functional Retrofit instance with Kotlinx.serialization JSON converter
    - Debug logging interceptor with header redaction (`Authorization`, `Cookie`, `Set-Cookie`)
  - `dev.ridehailing.mobile.data.remote.interceptor.CorrelationInterceptorTest`: 2/2 PASSED
    - Attaches `X-Correlation-ID` header from provider
    - Preserves existing request when provider returns null
  - `dev.ridehailing.mobile.data.remote.interceptor.CredentialInterceptorTest`: 2/2 PASSED
    - Attaches `Authorization` header when credential present
    - Proceeds unmodified when credential is null (fail-closed)
  - `dev.ridehailing.mobile.data.remote.mapper.ErrorEnvelopeMapperTest`: 11/11 PASSED
    - Maps `VALIDATION_FAILED` to `AppError.Validation` (`DO_NOT_RETRY`)
    - Maps `UNAUTHENTICATED` to `AppError.Auth` (`REAUTH_OR_USER_ACTION`)
    - Maps `FORBIDDEN` to `AppError.Permission` (`REAUTH_OR_USER_ACTION`)
    - Maps `ACTIVE_TRIP_CONFLICT` to `AppError.Conflict` (`REFRESH_RESOURCE`)
    - Maps safe GET timeout to `AppError.Transient` (`RETRY_SAME_COMMAND`)
    - Maps mutating POST timeout to `AppError.UnknownOutcome` (`RECONCILE_EXISTING`)
    - Maps `UnknownHostException` & `ConnectException` to `AppError.NetworkUnavailable`
    - Maps error JSON payload to domain error
    - Gracefully handles malformed JSON fallback
    - Maps 500 error on mutating operation to `UnknownOutcome`
  - `dev.ridehailing.mobile.data.local.datastore.DataStoreRecoveryPreferencesRepositoryTest`: 6/6 PASSED
    - Initial null values
    - `setActiveTripId` update and clear
    - `setLastRole` presentation hint storage without auth escalation
    - `setSafeUiPreference` display setting storage
    - `clearAll` preference clearing
    - Real file-backed DataStore initialization and single-write verification
  - `dev.ridehailing.mobile.data.auth.DefaultAuthRepositoryTest`: 3/3 PASSED
    - Fails closed to `SessionState.Unauthenticated`
    - Login returns failure with truthful service unavailable message
    - Logout clears session storage
  - `dev.ridehailing.mobile.data.auth.DefaultSessionProviderTest`: 1/1 PASSED
  - `dev.ridehailing.mobile.data.trip.CrossTeamContractSmokeTest`: 6/6 PASSED
    - Deserializes and maps `trip-snapshot-matching.json`
    - Deserializes and maps `trip-snapshot-driver-accepted.json`
    - Deserializes and maps `trip-snapshot-ready-to-start.json`
    - Deserializes and maps `trip-snapshot-recovering.json`
    - Deserializes and maps `trip-snapshot-completed.json`
    - Verifies all 5 fixtures map without domain exceptions

### 1.3 Presentation Layer Tests (`:presentation:testDebugUnitTest`)
- **Command:** `./gradlew :presentation:testDebugUnitTest --no-daemon`
- **Result:** BUILD SUCCESSFUL (16 tests, 0 failures)
- **Suites:**
  - `dev.ridehailing.mobile.presentation.rider.RiderHomeViewModelTest`: 4/4 PASSED
    - Initial load with no active trip produces empty content
    - Initial load with active trip populates trip ID and state
    - Initial load network failure retains recovery trip ID with checking flag
    - Refresh action reloads active trip
  - `dev.ridehailing.mobile.presentation.driver.DriverHomeViewModelTest`: 3/3 PASSED
    - Initial load truthfully indicates dispatch service is unavailable (never claims OFFLINE)
    - Refresh re-checks dispatch service availability
    - Dismiss error restores default content
  - `dev.ridehailing.mobile.presentation.auth.AuthViewModelTest`: 6/6 PASSED
    - Initial state content with empty identifier and disabled submit
    - Entering valid identifier enables submit
    - Entering blank identifier keeps submit disabled
    - Submit transitions to fail-closed error with truthful service unavailable message
    - Submit with authenticated provider remains in content state
    - Dismiss error restores content state
  - `dev.ridehailing.mobile.presentation.navigation.NavRoutesTest`: PASSED
  - `dev.ridehailing.mobile.presentation.navigation.NavDestinationsTest`: PASSED
  - `dev.ridehailing.mobile.presentation.navigation.RootDestinationResolverTest`: PASSED
  - `dev.ridehailing.mobile.presentation.designsystem.tokens.SpacingTest`: PASSED

### 1.4 Application Composition Root Tests (`:app:testDebugUnitTest`)
- **Command:** `./gradlew :app:testDebugUnitTest --no-daemon`
- **Result:** BUILD SUCCESSFUL (4 tests, 0 failures)
- **Suites:**
  - `dev.ridehailing.mobile.AppContainerWiringTest`: 4/4 PASSED
    - Debug build with `useFixtures=true` binds `FixtureTripRepository`
    - Debug build with `useFixtures=false` binds `RealTripRepository`
    - Release build NEVER binds `FixtureTripRepository` even if `useFixtures=true` (ARCH-RH-004 enforcement)
    - Auth repository provides fail-closed runtime session contract

### 1.5 Full Project Test Suite (`test`)
- **Command:** `./gradlew test --no-daemon`
- **Result:** BUILD SUCCESSFUL in 20s (68 actionable tasks, 0 failures)

### 1.6 Android Lint (`lint`)
- **Command:** `./gradlew lint --no-daemon`
- **Result:** BUILD SUCCESSFUL in 40s (105 actionable tasks, 0 errors, 0 fatal lints)

### 1.7 Debug APK Assembly (`:app:assembleDebug`)
- **Command:** `./gradlew :app:assembleDebug --no-daemon`
- **Result:** BUILD SUCCESSFUL in 37s (74 actionable tasks, 0 failures)
- **Output Artifact:** `android/app/build/outputs/apk/debug/app-debug.apk`

### 1.8 Full Verification Pipeline (`build`)
- **Command:** `./gradlew build --no-daemon`
- **Result:** BUILD SUCCESSFUL in 1m 18s (269 actionable tasks, 0 failures)

---

## 2. Live Hardware Virtualization Smoke Verification (API 36)

- **Device:** `Pixel_8` (AVD)
- **Android OS Version:** Android 16 (`ro.build.version.release = 16`)
- **SDK Level:** API 36 (`ro.build.version.sdk = 36`)
- **Architecture:** `x86_64` (`ro.product.model = sdk_gphone64_x86_64`)
- **APK Installation:** `adb install -r app-debug.apk` -> `Success`
- **Runtime Activity:** `dev.ridehailing.mobile/.MainActivity` -> `topResumedActivity`, resumed, fullscreen
- **Crash Logcat Scan:** `adb logcat -d -s AndroidRuntime:E FATAL:E dev.ridehailing.mobile:V` -> Zero errors/crashes
- **Interactive Verification:**
  1. App launched to `AuthGraph` (LoginScreen) with empty identifier, disabled "Sign In" button.
  2. Input `test-rider` into `Account Identifier` text field -> "Sign In" button dynamically enabled.
  3. Clicked "Sign In" -> Dispatched fail-closed login request.
  4. UI displayed `Authentication Unavailable` with sanitized notice: `"Authentication service is currently unavailable. Please try again later."`
  5. UI presented `Retry` action button.
- **Instrumented On-Device Tests (`:presentation:connectedDebugAndroidTest`):**
  - **Command:** `./gradlew :presentation:connectedDebugAndroidTest --no-daemon`
  - **Result:** BUILD SUCCESSFUL in 2m 4s (53 actionable tasks, 0 failures on Pixel_8 AVD - 16)
- **Screenshot Evidence:** Saved to `evidence/member-d/w03-networking/screenshots/api36-fail-closed-auth.png`
