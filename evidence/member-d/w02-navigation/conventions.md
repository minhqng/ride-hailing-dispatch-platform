# Member D — Week 2 Platform Convention Freeze (D-W02-11)

This document establishes and freezes the Android mobile platform conventions for Week 2 (Navigation, UI State Architecture, and Resilience UX), aligned with canonical contracts `docs/00` through `docs/05D`.

## 1. Conventions Matrix

| Convention Area | Canonical Requirement | Member D Platform Decision | Cross-Team Alignment |
|---|---|---|---|
| **Type-Safe Routes** | `ARCH-RH-006`: Routes must pass stable primitive resource IDs only (`tripId: String`). Never pass mutable aggregate domain entities (`Trip`, `Driver`). | Modeled using Kotlin Serialization `@Serializable` data objects for argumentless destinations and data classes with primitive IDs for parameterised routes (`RiderTrip`, `DriverOffer`, `DriverTrip`, `TripDetail`). Compiles with Navigation Compose 2.10.2. | Deeplink schema syntax (`rideapp://trip/{tripId}`) and notification payloads aligned with Member C. |
| **UI State & UDF** | `docs/02 §3.1`: Unidirectional Data Flow (UDF) with immutable `StateFlow<ScreenUiState>`. | Screens define strongly-typed sealed states representing canonical lifecycle phases (`Initial`, `Loading`, `Content`, `Recovering`, `Error`). Zero `BaseViewModel` or `BaseUiState` reflection magic. State-first event modeling avoids lost one-off events. | Screen state conventions verified across all four modules. |
| **Root Role Resolution** | `docs/00 §2.2` & `RHI-019`: Android/local state cannot set authority. Single APK with role-governed graphs; zero local role toggle. | Application boots into `AuthGraph` (unauthenticated baseline). Root navigation destination is resolved strictly via pure `RootDestinationResolver` from `SessionState`. Production runtime fails closed without backend forgery. | Authentication token refresh and identity wire contract aligned with Member C in W3. |
| **Resilience UX** | `docs/00 §1.1`, `docs/01 §0.5`, `docs/02 §2.5`: UI must distinctly communicate operational states. | Standardized design system components for `failed` (`ErrorState`), `offline` (`OfflineBanner`), `checking status` (`CheckingStatusIndicator`), and `conflict / refresh` (`ConflictStateView`). | Error envelope and retry directives to be mapped from HTTP response in W3. |
| **Lifecycle Flow Collection** | `docs/02 §3.1`: Screen composables must collect flows safely. | Standardized on `collectAsStateWithLifecycle()` from `androidx.lifecycle:lifecycle-runtime-compose`. Collection belongs at the screen composable boundary. | Lifecycle collection active on all screens. |
| **Semantics & Accessibility** | `docs/02 §10`, `docs/05D §6.3`: Prioritize accessibility tree over arbitrary test tags. | Use text, content descriptions, live regions (`LiveRegionMode`), and role semantics first. Use `testTag` only where semantic identity is genuinely insufficient. | Fully verified via Compose instrumentation tests. |
| **Edge-to-Edge & Shell** | `MOB-A08`, `docs/02 §10`: Android 16 / API 36 runtime baseline. | `enableEdgeToEdge()` in `MainActivity`, safe drawing insets via `AppScaffold`, and `windowSoftInputMode="adjustResize"`. Window theme `Theme.RideHailing` explicitly disables legacy ActionBar decorator without third-party XML dependencies (REV-D-01 resolved). | Verified on API 36 AVD with keyboard display. |
| **Transport Configuration** | `docs/02 §13`: Endpoint URLs belong to transport configuration, not domain models. | `TransportConfig` defined in `:data` with default loopback `http://10.0.2.2:5000` for Android emulator. Zero networking libraries (Retrofit/Ktor/OkHttp) added in W2. | Consumed by HTTP client in W3. |

## 2. Invariant Ledger Compliance

- **`ARCH-RH-001`**: `:domain` is pure Kotlin/JVM; zero dependencies on Android SDK, Compose, or platform libraries.
- **`ARCH-RH-002`**: `:presentation` depends on `:domain`, never on `:data`.
- **`ARCH-RH-006`**: Routes carry primitive IDs only (`tripId: String`); no mutable entities or authoritative snapshots.
- **`RHI-019`**: Local UI state never substitutes for server authority; zero local production role toggles.
