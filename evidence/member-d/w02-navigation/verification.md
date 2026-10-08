# Member D — Week 2 Verification Record (D-W02-11)

## 1. Environment & Baseline

- **Base Ref:** `origin/feature/D-W01-android-foundation`
- **Base Commit SHA:** `076288d936a3bd45e3e28f1247df199c7f6f8d9f`
- **Feature Branch:** `feature/D-W02-navigation-architecture`
- **Isolated Worktree:** `D:/Projects/ride-hailing-dispatch-platform-D-W02`
- **Primary Checkout:** `D:/Projects/ride-hailing-dispatch-platform` (Untouched, on `main`)
- **Merge Base:** `076288d936a3bd45e3e28f1247df199c7f6f8d9f`
- **W1 Baseline Verification:** Executed before edits; verified 100% green across all tasks.

## 2. Toolchain Inventory

- **Gradle:** 9.6.0 (wrapper verified with sha256 checksum)
- **Android Gradle Plugin (AGP):** 9.4.1
- **Kotlin:** 2.4.20
- **Kotlin Serialization Plugin:** 2.4.20 (applied to `:presentation` only)
- **kotlinx.serialization.json:** 1.7.3
- **kotlinx.coroutines:** 1.9.0
- **Compose Compiler:** Bundled Kotlin plugin 2.4.20
- **Compose BOM:** 2026.09.00
- **Navigation Compose:** 2.10.2 (type-safe Kotlin serialization APIs)
- **Lifecycle Runtime Compose:** 2.10.0 (`collectAsStateWithLifecycle`)
- **compileSdk:** 37
- **targetSdk:** 36 (Android 16 canonical runtime target)
- **minSdk:** 26 (Android 8.0 Oreo)
- **JVM Toolchain:** Java 17 across all 4 modules

## 3. Gradle Command Execution Log

| Task / Command | Result | Actionable Tasks | Proves |
|---|---|---|---|
| `./gradlew projects --no-daemon` | **PASS** | 1 executed | All 4 modules (`:app`, `:presentation`, `:domain`, `:data`) discovered and configured cleanly. |
| `./gradlew :domain:test --no-daemon` | **PASS** | 4 executed | Pure JVM `:domain` module executes independently without Android SDK or transport dependencies (`ARCH-RH-001`). |
| `./gradlew test --no-daemon` | **PASS** | 65 actionable | All JVM unit tests pass (`NavRoutesTest`, `RootDestinationResolverTest`, `AuthViewModelTest`, `SessionStateTest`, `DefaultSessionProviderTest`, `NavDestinationsTest`, `SpacingTest`, `FoundationTest`). |
| `./gradlew lint --no-daemon` | **PASS** | 0 errors | Android Lint passes with 0 errors and 0 warnings across all 4 modules. |
| `./gradlew :app:assembleDebug --no-daemon` | **PASS** | 74 actionable | Assembles debug APK at `android/app/build/outputs/apk/debug/app-debug.apk`. |
| `./gradlew build --no-daemon` | **PASS** | 266 actionable | Full release and debug compile, lint-vital, assemble, and test suites PASS. |
| `./gradlew :presentation:connectedDebugAndroidTest --no-daemon` | **PASS** | 53 actionable | All 7 instrumented Compose UI tests PASS on physical Android 16 (API 36) emulator with 100% success rate. |

## 4. Architectural Boundary Enforcement

- **Domain Android-Free (`ARCH-RH-001`):** Verified: `0` matches for `import android` in `android/domain/src/`.
- **Domain Transport-Free:** Verified: `0` URLs or HTTP configurations in `android/domain/src/`. `TransportConfig` resides strictly in `:data`.
- **Presentation Layer Separation (`ARCH-RH-002`):** Verified: `:presentation/build.gradle.kts` does not reference `:data`.
- **Data Layer Separation:** Verified: `:data/build.gradle.kts` does not reference `:presentation`.
- **Module Graph Acyclicity:** Strict DAG: `:app -> (:presentation, :data, :domain)`; `:presentation -> :domain`; `:data -> :domain`.
- **Serialization Plugin Discipline:** Applied `org.jetbrains.kotlin.plugin.serialization` strictly to `:presentation`; `:app` does not apply the plugin.

## 5. Android 16 (API 36) Device Launch & UI Hierarchy Evidence

- **Device ID:** `emulator-5554` (AVD `Pixel_8`)
- **OS Level:** Android 16 (SDK 36, `ro.build.version.sdk=36`)
- **Installation:**
  ```text
  adb install -r android/app/build/outputs/apk/debug/app-debug.apk
  Output: Performing Streamed Install -> Success
  ```
- **Execution & Process:**
  ```text
  adb shell am start -n dev.ridehailing.mobile/.MainActivity
  Output: Starting: Intent { cmp=dev.ridehailing.mobile/.MainActivity }
  Process PID: 11178 (alive and stable)
  ```
- **UI Hierarchy Verification (`uiautomator dump`):**
  - Root view hierarchy: `ComposeView` spans full bounds `[0,0][1080,2400]`.
  - Legacy window-decorator ActionBar: **ABSENT** (`ActionBarContainer` completely removed; REV-D-01 verified resolved).
  - Header: `TextView` with text `"Ride-Hailing Mobile"` (bounds `[263,843][817,916]`).
  - Status Chip: `TextView` with text `"Auth Shell (Week 2)"` (bounds `[412,969][711,1006]`).
  - Input Field: `EditText` with label `"Account Identifier"` (bounds `[63,1165][1017,1333]`).
  - Action Button: `Button` with text `"Sign In"` (initially disabled, enabled="false").
  - Contract Notice: `TextView` with text `"Authoritative auth contract pending from Identity Service (Member C)"`.
- **IME Keyboard & Inset Interaction:**
  - Entered `"rider-test"` into Account Identifier field.
  - Software keyboard popped up; `ScrollView` dynamically adjusted (`adjustResize`) bounds from `[63,195][1017,2274]` to `[63,195][1017,1454]`.
  - `"Sign In"` button shifted into clear view above keyboard and became enabled (`clickable="true", enabled="true"`).
  - Tapping `"Sign In"` transitioned to `Loading` and then to `ErrorState`:
    - Title: `"Authentication Unavailable"`
    - Message: `"Authentication service unavailable: wire contract pending delivery from Identity Service (Member C)."`
    - Action: `"Retry"` button visible and functional.
- **Crash / Error Logcat Check:**
  `adb logcat -d -s AndroidRuntime:E FATAL:E` returned zero fatal errors.

## 6. Scope Invariants Audit

- Kotlin Serialization type-safe routes implemented? **YES** (`NavRoutes.kt`)
- All 8 destinations + 3 graph roots implemented? **YES**
- Mutable aggregate passed as route argument? **NO** (`tripId: String` only)
- Local role bypass introduced? **NO** (Strictly `RootDestinationResolver` from `SessionState`)
- Production runtime fabricates authenticated session? **NO** (Fails closed to `Unauthenticated`)
- Generic base abstractions created (`BaseViewModel`, `BaseUiState`)? **NO**
- Full W3 networking/HTTP implemented? **NO**
- Auth header handling / token persistence implemented? **NO**
- DataStore preferences implemented? **NO**
- Location permissions / GPS / FGS implemented? **NO**
