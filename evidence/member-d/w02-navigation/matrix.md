# Member D — Week 2 Verification Matrix (D-W02-11)

## 1. Route Registry & Argument Audit

| Route Type | Canonical Name | Kotlin Type | Arguments | Argument Type | Mutable Aggregate Bypassed? |
|---|---|---|---|---|:---:|
| Graph Root | `AuthGraph` | `@Serializable data object` | None | N/A | YES |
| Graph Root | `RiderGraph` | `@Serializable data object` | None | N/A | YES |
| Graph Root | `DriverGraph` | `@Serializable data object` | None | N/A | YES |
| Screen | `Login` | `@Serializable data object` | None | N/A | YES |
| Screen | `RiderHome` | `@Serializable data object` | None | N/A | YES |
| Screen | `RiderBooking` | `@Serializable data object` | None | N/A | YES |
| Screen | `RiderTrip` | `@Serializable data class` | `tripId` | `String` (Primitive ID) | YES |
| Screen | `DriverHome` | `@Serializable data object` | None | N/A | YES |
| Screen | `DriverOffer` | `@Serializable data class` | `tripId` | `String` (Primitive ID) | YES |
| Screen | `DriverTrip` | `@Serializable data class` | `tripId` | `String` (Primitive ID) | YES |
| Screen | `TripDetail` | `@Serializable data class` | `tripId` | `String` (Primitive ID) | YES |

## 2. Screen UiState & Action Mapping

| Screen | Sealed UiState Hierarchy | UiAction Hierarchy | State-First Event Handling |
|---|---|---|---|
| `LoginScreen` | `AuthUiState.Initial`<br>`AuthUiState.Loading`<br>`AuthUiState.Content`<br>`AuthUiState.Recovering`<br>`AuthUiState.Error` | `AuthUiAction.IdentifierChanged`<br>`AuthUiAction.SubmitLogin`<br>`AuthUiAction.Retry`<br>`AuthUiAction.DismissError` | Error and loading states stored directly in immutable `StateFlow<AuthUiState>`; dismissed explicitly via action; zero loss of transient messages. |

## 3. Resilience UX Components

| Component | Target Operational State | Accessibility / Semantics Pattern | Visual Token Usage |
|---|---|---|---|
| `OfflineBanner` | Offline / disconnected network | `liveRegion = LiveRegionMode.Polite` | `MaterialTheme.colorScheme.errorContainer` |
| `CheckingStatusIndicator` | Status checking / polling | `contentDescription = statusText`, progress indicator | Primary circular progress, `Spacing.medium` |
| `ConflictStateView` | State conflict / refresh prompt | `liveRegion = LiveRegionMode.Assertive`, action button | `Spacing.large`, `PrimaryButton` |
| `LoadingState` | Async work in progress | `contentDescription = message` | Primary circular progress |
| `ErrorState` | Actionable failure | `liveRegion = LiveRegionMode.Assertive`, retry button | Error typography, `PrimaryButton` |

## 4. Test Suite Matrix

| Test Class | Layer | Scope | Result |
|---|---|---|:---:|
| `NavRoutesTest` | Unit (V2) | Route serialization / deserialization & parameter identity | **PASS** |
| `RootDestinationResolverTest` | Unit (V2) | Role-to-graph destination resolution (`Unauthenticated`, `RIDER`, `DRIVER`) | **PASS** |
| `AuthViewModelTest` | Unit (V2) | `AuthViewModel` state transitions, input validation, and fail-closed error handling | **PASS** |
| `SessionStateTest` | Unit (V2) | Domain session state invariants (`Unauthenticated`, `Authenticated`) | **PASS** |
| `DefaultSessionProviderTest` | Unit (V2) | Production fail-closed unauthenticated behavior | **PASS** |
| `NavDestinationsTest` | Unit (V2) | Legacy route constants uniqueness | **PASS** |
| `SpacingTest` | Unit (V2) | Design system spacing token scale | **PASS** |
| `FoundationTest` | Unit (V2) | Pure domain foundation module invariants | **PASS** |
| `LoginScreenTest` | Connected (V5) | Compose UI rendering, input updates, button enabling, loading/error display, action emission | **PASS** (7/7) |
| `ResilienceComponentsTest` | Connected (V5) | Compose UI rendering of `OfflineBanner`, `CheckingStatusIndicator`, and `ConflictStateView` | **PASS** |
