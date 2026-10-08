# Member D — Week 1 Platform Convention Freeze (D-W01-09)

This document establishes and freezes the Android mobile platform conventions for the 16-week project lifecycle, aligned with canonical contracts `docs/00` through `docs/04`.

## 1. Conventions Matrix

| Convention Area | Canonical Requirement | Member D Platform Decision | Cross-Team Alignment (Deferred) |
|---|---|---|---|
| **Route Parameters** | `ARCH-RH-006`: Routes must pass stable primitive resource IDs only (`tripId`, `driverId`). Never pass mutable aggregate domain entities (`Trip`, `Driver`). | Route arguments carry primitive string identifiers (e.g., `tripId: String`). In W2, routes will be modeled using Kotlin Serialization `@Serializable` data classes/objects. | Deeplink schema syntax (`rideapp://trip/{tripId}`) and notification payload fields aligned with Member C. |
| **UI State & UDF** | `Doc 02 §3.1`: Unidirectional Data Flow (UDF) with `StateFlow<ScreenUiState>`. Reducers are reserved for state-transition-rich flows (`Doc 02 §3.2`). | Screen-level ViewModels expose single immutable `StateFlow<ScreenUiState>` and accept actions via sealed `UiAction`. Zero global `BaseViewModel` or `BaseUiState` reflection magic. | Rider active trip screen state structures reviewed with Member A in W2/W5. |
| **Error & Retry Semantics** | `Doc 01 §0.5` & `Doc 02 §2.5`: `AppError` and `RetryDirective`. Network timeout / UNKNOWN is strictly distinguished from confirmed failure and requires reconciliation. | Domain defines sealed `AppError` hierarchy (`Network`, `Conflict`, `NotFound`, `Unauthorized`, `Unknown`) with `RetryDirective` (`CanRetry`, `MustReconcile`, `TerminalAbort`). Presentation maps these to user-facing UI messages and retry button availability. | HTTP status codes, ProblemDetails error envelopes, and error response bodies aligned with A/B/C in W2/W3. |
| **Repository Boundaries** | `ARCH-RH-002`: Repository interfaces reside in `:domain`, concrete implementations in `:data`. `:presentation` depends only on `:domain` interfaces. | Repositories return pure Kotlin domain models or `Flow<DomainModel>`, never exposing HTTP/Retrofit DTOs, response codes, or database entities to `:presentation`. | Interface contracts for `TripRepository` and `DriverRepository` aligned with A & B in W3. |
| **Fixture Strategy** | `Doc 03 §1.4` & `Doc 05D §0`: Android develops against versioned fixtures first and progressively wires real repositories; no blocking on backend services. | In-memory fake repository implementations reside in `:data` adhering to `:domain` interfaces, enabling full offline UI testing and preview without a running backend. | Shared JSON response contract vectors matching backend test vectors exchanged with A/B/C in W3. |
| **Role Authority** | `RHI-019`: Android/local state cannot set authority. One APK with role-aware graphs; no client-side role toggle bypassing server truth. | The app boots into a neutral foundation entry. Role resolution happens strictly after backend authentication and profile retrieval in W2. Zero production debug role-switching buttons. | Authentication token refresh and multi-role account policies confirmed with A/C in W2/W3. |

## 2. Invariant Ledger Compliance

- **`ARCH-RH-001`**: `:domain` is pure Kotlin/JVM; zero dependencies on Android SDK, Compose, or platform libraries.
- **`ARCH-RH-002`**: `:presentation` depends on `:domain`, never on `:data`.
- **`ARCH-RH-006`**: Routes carry primitive IDs only; no mutable entities.
- **`RHI-019`**: Local UI state never substitutes for server authority.
