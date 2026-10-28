# RIDE-HAILING MOBILE — ARCHITECTURE & ENGINEERING

> **Document:** `docs/02-architecture-engineering.md`  
> **Type:** System Architecture + Android Engineering + Backend/Distributed Engineering / Internal RFC  
> **Status:** **PROPOSED FREEZE v1.1 — REVIEW CANDIDATE**  
> **Baseline date:** 2026-09-26  
> **Parents:** `00-product-scope-flows.md`, `01-trip-matching-safety-contract.md`  
> **Downstream:** `03-verification-demo.md`, `04-team-execution-plan.md`  
> **Source of truth for:** Android module/dependency boundaries, UDF/state orchestration, navigation, maps/location, foreground execution, local recovery, networking, DI, security, backend service boundaries, persistence/messaging implementation strategy, Redis projection, Matching execution, Ride Rescue/Pickup PIN architecture, observability, environments and engineering governance  
> **Not source of truth for:** product scope or invariant meaning, exact endpoint/SQL/message schema, per-member weekly sequencing, exact benchmark result, exact dependency patch after implementation freeze  
> **Executable source of truth:** Gradle/version catalog, source code, migrations, OpenAPI/message contracts, RabbitMQ/Redis/PostgreSQL configuration, Docker Compose, CI workflows and executable tests  
> **Change policy:** changing module graph, authority boundary, persistence owner, Matching execution model, location/foreground-service architecture, retry owner, broker delivery semantics, process-recovery model or runtime topology requires a reviewed architecture decision before or together with code.

> **Architecture thesis.** Complexity is accepted only when it protects **mobile lifecycle correctness, Driver/Trip assignment correctness, durable Matching progress, location freshness, recoverability or a visible two-sided user journey**. The Android app must be more than a thin dashboard, but it must never become a second authority for Trip, Driver or Payment state.

> **Standalone specification rule.** This document describes the complete target implementation as an independent Mobile project. Reuse/adaptation provenance and cross-course sequencing are intentionally isolated in Doc 04 so the architecture and later report remain coherent on their own.

---

# 0. Executive architecture baseline

## 0.1 Chosen system shape

```text
┌────────────────────────────────────────────────────────────────────┐
│                     ANDROID APP — ONE APK                         │
│                                                                    │
│ Rider graph                         Driver graph                    │
│ Booking / Matching / Live Trip      Online / Offer / Trip          │
│ Pickup PIN / Activity               Location FGS / PIN entry        │
│                                                                    │
│ Compose · ViewModel · StateFlow · UDF · typed navigation           │
│ DataStore recovery IDs · Maps · FCM · platform adapters            │
└─────────────────────────────┬──────────────────────────────────────┘
                              │ HTTPS/JSON/JWT
                              │ signals only: FCM / optional realtime
                              ▼
┌────────────────────────────────────────────────────────────────────┐
│                     API GATEWAY / EDGE                            │
│ auth routing · correlation · request limits · health              │
└───────────────┬───────────────┬────────────────┬───────────────────┘
                │               │                │
                ▼               ▼                ▼
            Identity          Driver           Trip
                                │                │
                                │                ├─ Saga / Outbox
                                │                └─ PickupChallenge
                                │
                                └─ reservation authority
                                                 │
                         ┌───────────────────────┴───────────────┐
                         ▼                                       ▼
                      Matching                               Payment
                    ┌───────────┐                               │
                    │ Redis GEO │                               │
                    │ projection│                               │
                    └───────────┘                               │
                         │                                       │
                         └──────── RabbitMQ ─────────────────────┘
                                      │
                                      ▼
                              Notification Worker

Authoritative relational state: PostgreSQL, service-owned DB/role
Messaging: RabbitMQ + Outbox + dedup + confirms/ACK
Observability: OpenTelemetry → Collector → traces/metrics/logs
Local runtime: Docker Compose
```

## 0.2 Architecture priorities

In order:

1. **Preserve `RHI-*` safety properties.**
2. **Recover correctly after Android/network/service failure.**
3. **Deliver a convincing Rider↔Driver mobile experience.**
4. **Make Matching explainable and deterministic.**
5. **Keep implementation testable and fault-injectable.**
6. **Keep location/privacy/security boundaries explicit.**
7. **Keep demo/release reproducible.**
8. **Optimize course-scale performance after correctness.**
9. **Add breadth only after Core Gate.**

## 0.3 Technology baseline

The exact patch is pinned by executable files at implementation freeze. Recommended supported families/current baseline as of 2026-09-26:

### Android

- Kotlin
- Jetpack Compose
- Android target baseline: **API 36 / Android 16**
- AndroidX Lifecycle/ViewModel + `StateFlow`
- Navigation Compose with type-safe Kotlin routes
- Coroutines / Flow
- Hilt or the team's single chosen constructor-injection DI framework
- Retrofit/OkHttp or the team's one chosen HTTP stack
- Kotlin serialization or the team's one chosen JSON mapper
- DataStore for small recovery/preferences state
- Firebase Cloud Messaging
- platform/location provider adapter; map provider behind an adapter
- Macrobenchmark + Baseline Profile after Core Gate

### Backend

- **.NET 10 LTS**; current supported patch line at this baseline is 10.0.x
- ASP.NET Core services
- YARP Gateway
- PostgreSQL **18.x**
- RabbitMQ **4.3.x**
- Redis **8.10.x**
- OpenTelemetry .NET **1.17.x** family
- Docker Compose

### Why not chase preview versions?

The architecture optimizes reproducibility, supportability and evidence. Stable supported lines beat preview novelty. PostgreSQL 19 is still beta at this baseline, while PostgreSQL 18 is current stable. Exact patch upgrades remain executable dependency decisions with regression requirements.

## 0.4 Explicit non-baseline technologies

No P0 addition of:

- Kafka alongside RabbitMQ;
- Kubernetes/service mesh;
- Temporal/MassTransit migration just for orchestration novelty;
- GraphQL only to feed the mobile UI;
- separate Rider and Driver APKs;
- local Room mirror of authoritative Trip/Driver state;
- Redis distributed lock as Driver authority;
- ML/RL dispatch;
- real payment provider;
- production routing/navigation engine;
- custom consensus.

---

# 1. Architectural boundaries and invariants

## 1.1 Android owns

Android owns:

- UI composition and visual state;
- Rider/Driver input collection;
- local validation for UX;
- route/navigation state;
- permission UX;
- map camera/presentation;
- device location capture;
- foreground Driver online session lifecycle;
- notification/deeplink intake;
- local recovery identifiers;
- user-facing loading/conflict/unknown/recovering states;
- app-specific performance/accessibility behavior.

Android does **not** own:

- Driver authoritative availability;
- Driver reservation;
- Matching terminal result;
- Trip FSM;
- FareSnapshot after server freeze;
- current assignment authority;
- PickupChallenge verification truth;
- Payment result;
- Saga/compensation;
- cross-service retry/recovery state.

## 1.2 Backend authority

- **Identity:** account, role, token/session.
- **Driver:** Driver/Vehicle/availability/reservation/current-trip state.
- **Trip:** Trip FSM, Rider ownership, FareSnapshot, assignment reference, Ride Rescue workflow, PickupChallenge, Saga.
- **Matching:** MatchingRound/Stage/Attempt, candidate/ranking policy, terminal Matching result.
- **Payment:** logical authorize/capture/void effect.
- **Notification:** delivery side effect only.
- **Redis:** Matching-owned derived read model, never reservation authority.

## 1.3 Architecture invariants

`ARCH-RH-*` are implementation constraints supporting Doc 01.

| ID | Architecture invariant |
|---|---|
| **ARCH-RH-001** | `:domain` does not depend on Android SDK or concrete network/map/FCM/DI types. |
| **ARCH-RH-002** | `:presentation` depends on abstractions/domain state, not concrete `:data` implementations. |
| **ARCH-RH-003** | reducers/domain transition logic perform no I/O. |
| **ARCH-RH-004** | Android never directly writes backend persistence/Redis/broker business state. |
| **ARCH-RH-005** | map, notification, realtime and deeplink are signals/projections, not business authority. |
| **ARCH-RH-006** | mobile process recovery uses stable IDs + authoritative refetch. |
| **ARCH-RH-007** | Driver location tracking runs only under explicit online/active policy and valid platform state. |
| **ARCH-RH-008** | Matching/ranking executes server-side. |
| **ARCH-RH-009** | final reservation always crosses Driver authority even if Redis projection says AVAILABLE. |
| **ARCH-RH-010** | side-effecting retry uses stable logical identity; UNKNOWN is reconciled before alternate work. |
| **ARCH-RH-011** | cross-service workflow recovery cannot depend only on in-memory state. |
| **ARCH-RH-012** | required authoritative state + outgoing integration intent follows local atomic Outbox semantics. |
| **ARCH-RH-013** | critical consumer ACK occurs only after durable local effect/dedup commit. |
| **ARCH-RH-014** | Notification/realtime failure cannot block or roll back business state. |
| **ARCH-RH-015** | Ride Rescue is server-orchestrated; Android cannot locally rematch an accepted assignment. |
| **ARCH-RH-016** | Pickup PIN verification is server-side and current-assignment bound; clear PIN is excluded from generic telemetry/signals. |
| **ARCH-RH-017** | backend service DB ownership is enforced in code/config, not only diagrams. |
| **ARCH-RH-018** | exact retry/circuit-breaker/timeout policies are dependency-specific; no blanket side-effect retry. |
| **ARCH-RH-019** | production-style HA is not claimed from a one-node dev profile or RabbitMQ-only quorum profile. |
| **ARCH-RH-020** | new technology requires a named requirement and measurable ROI. |

---

# 2. Android module architecture

## 2.1 Four-module baseline

Use four Gradle modules:

```text
:app
:presentation
:domain
:data
```

Dependency direction:

```text
                :app
          composition root
           /      |      \
          ▼       ▼       ▼
:presentation   :data   :domain
      │            │       ▲
      └────────────┼───────┘
                   └─ implements domain ports
```

Allowed:

```text
:presentation → :domain
:data         → :domain
:app          → :presentation + :data + :domain
```

Forbidden:

```text
:presentation → concrete :data internals
:domain       → Android SDK
:domain       → Retrofit / OkHttp / Firebase / map SDK / DI framework
```

## 2.2 Why four modules is the sweet spot

The team has 4 people / 16 weeks and one product domain with strongly shared concepts.

Too few modules:

- UI/network/domain code mixes quickly;
- process-recovery and error semantics become hard to test;
- business models leak vendor/platform types.

Too many feature modules:

- duplicated DI/navigation/build configuration;
- slower cross-feature change;
- merge overhead;
- module graph becomes a project in itself.

Android's modularization guidance explicitly treats module granularity as a trade-off rather than a goal. Four coarse architectural modules plus feature packages give enough boundary without feature-module tax.

## 2.3 `:app`

Contains only composition/platform entry responsibilities:

```text
Application
MainActivity
root Compose host
root role-aware navigation
DI composition root
environment/build-flavor wiring
notification/deeplink entry
foreground-service manifest/bootstrap
app startup recovery coordinator
```

Does not contain domain rules.

## 2.4 `:presentation`

Recommended package shape:

```text
presentation/
├─ auth/
├─ rider/
│  ├─ home/
│  ├─ booking/
│  ├─ matching/
│  ├─ live/
│  └─ activity/
├─ driver/
│  ├─ home/
│  ├─ online/
│  ├─ offer/
│  └─ trip/
├─ payment/
├─ pickup/
├─ platform/
│  ├─ permission/
│  ├─ location/
│  ├─ notification/
│  ├─ deeplink/
│  └─ sharing/
└─ designsystem/
```

Typical screen package:

```text
FeatureRoute.kt
FeatureScreen.kt
FeatureViewModel.kt
FeatureUiState.kt
FeatureUiAction.kt
FeatureUiMapper.kt
components/
```

## 2.5 `:domain`

Pure Kotlin first:

```text
domain/
├─ auth/
├─ trip/
├─ driver/
├─ matching/
├─ location/
├─ fare/
├─ payment/
├─ pickup/
├─ activity/
└─ common/
```

Contains:

- typed IDs/value objects where useful;
- Trip/Driver/Matching client-side domain snapshots;
- `AppError`, `RetryDirective`;
- repository interfaces/ports;
- pure reducers for complex screen orchestration;
- reusable use cases;
- pure clocks/ID abstractions where deterministic tests need them;
- debug ranking explanation model only for rendering/evidence, never ranking execution.

Does not contain:

- Android `Context`;
- map SDK classes;
- Retrofit DTOs;
- Firebase APIs;
- service locators.

## 2.6 `:data`

```text
data/
├─ auth/
├─ remote/
│  ├─ api/
│  ├─ dto/
│  ├─ mapper/
│  └─ signal/
├─ local/
│  ├─ datastore/
│  └─ recovery/
├─ repository/
├─ location/
├─ notification/
└─ platform/
```

Responsibilities:

- repository implementations;
- HTTP clients;
- DTO↔domain mapping;
- session/token storage;
- DataStore preferences/recovery IDs;
- FCM token registration;
- location provider implementation;
- realtime signal client if P1;
- canonical HTTP/error mapper;
- connectivity/reference-refresh helpers.

---

# 3. Android UI/state architecture

## 3.1 UDF baseline

Android official guidance recommends UDF and lifecycle-aware state ownership.

Project baseline:

```text
Compose UI
   │ UiAction
   ▼
ViewModel / state holder
   │ domain command/action
   ▼
Pure reducer (only where complexity justifies it)
   │ State + Effect
   ▼
Effect handler / repository
   │
   ▼
backend/platform
   │ canonical result/snapshot/error
   ▼
ViewModel/reducer
   │ StateFlow<UiState>
   ▼
Compose
```

Rules:

- `UiState` immutable;
- composable renders state and emits actions;
- composable does not call repository directly;
- ViewModel exposes `StateFlow`;
- Flow collection uses lifecycle-aware collection;
- reducer contains no I/O;
- side effects are explicit;
- client-side serialization is UX defense, not correctness authority.

## 3.2 When to use reducer

Use a pure reducer for state-rich flows:

### Rider active ride

```text
Idle
→ EditingRoute
→ QuoteLoading
→ QuoteReady
→ CreatingRide
→ Matching(stage)
→ DriverReserved
→ DriverAccepted
→ Recovering
→ ReadyToStart
→ InTrip
→ Completed / Cancelled / MatchFailed
```

### Driver offer/trip

```text
Offline
→ GoingOnline
→ Available
→ OfferLoading
→ OfferReady
→ Accepting / Rejecting
→ Reserved
→ ReadyToStart
→ OnTrip
→ Recovering
→ Terminal/Error
```

### App startup recovery

```text
Bootstrapping
→ RestoringSession
→ ResolvingRole
→ ResolvingRecoveryMarker
→ RefetchingCanonicalState
→ Routed
→ AuthRequired / RecoverableError
```

Simple Activity list/detail can use ViewModel + repository without a reducer.

## 3.3 Action serialization

State-mutating actions should not run concurrently for the same resource from one screen:

```text
CreateRide
CancelTrip
AcceptOffer
RejectOffer
ReportUnableToPickup
VerifyPickupPin
StartTrip
CompleteTrip
```

Implementation options:

- per-resource `Mutex`;
- state-machine gate;
- actor/channel;
- explicit in-flight command state.

This only prevents accidental double taps/overlap. Server idempotency/guarding remains mandatory.

## 3.4 Latest-wins operations

Read-only UX searches may use cancellation/latest-wins:

- place autocomplete;
- reverse geocoding;
- route preview;
- map camera-driven search.

A stale response must carry/request identity so it cannot overwrite a newer user query.

## 3.5 Side-effect events

Avoid fragile “single live event” patterns for business truth.

Navigation/snackbar may use explicit UI effects, but active Trip/Driver state always comes from stable state/snapshot.

---

# 4. Navigation and role isolation

## 4.1 One APK, role-aware graphs

```text
Unauthenticated
  ↓
AuthGraph
  ↓
authoritative profile/role
  ├─ RIDER  → RiderGraph
  └─ DRIVER → DriverGraph
```

Demo uses separate accounts on separate devices/emulators.

Do not add an unrestricted local Rider/Driver toggle that bypasses server role.

## 4.2 Type-safe routes

Use type-safe route objects/data classes supported by modern Navigation Compose.

Conceptual:

```kotlin
@Serializable data object RiderHomeRoute
@Serializable data class RiderTripRoute(val tripId: String)
@Serializable data class DriverOfferRoute(val tripId: String)
@Serializable data class DriverTripRoute(val tripId: String)
@Serializable data class TripDetailRoute(val tripId: String)
```

Route arguments carry:

- IDs;
- small immutable display hints if harmless.

Do not pass:

- mutable `Trip` object;
- authoritative Driver object;
- `pickupVerified=true`;
- `paymentSuccess=true`.

## 4.3 Deep-link contract

A deeplink is a route hint:

```text
rideapp://trip/{tripId}
```

or safe share token:

```text
https://.../share/{opaqueToken}
```

On open:

```text
authenticate
→ authorize resource
→ refetch canonical snapshot
→ route to current legal screen
```

A deep link never executes a business transition directly.

## 4.4 Predictive back / API 36

For target API 36:

- predictive back system animations are enabled by default;
- screens must not rely on legacy back interception patterns that break system navigation;
- long-running command state belongs in ViewModel/domain, not BackHandler side effects;
- leaving a screen does not cancel server business state unless user explicitly sends a legal cancel command.

---

# 5. Adaptive UI and Android 16 baseline

## 5.1 Edge-to-edge

Android 16 targeting API 36 removes the practical opt-out from edge-to-edge on Android 16.

P0 requirements:

- handle system bars/insets correctly;
- map + bottom-sheet screens must avoid hidden critical controls;
- keyboard/insets must not hide PIN/booking/offer actions;
- screenshots/demo devices must use the same implementation, not a special non-edge-to-edge layout.

## 5.2 Large screens / resizability

Android 16 ignores orientation/resizability/aspect-ratio restrictions on large screens in more cases.

P0 does **not** require premium tablet design.

P0 does require:

- no state corruption on resize/configuration change;
- critical controls remain reachable;
- map/panel content does not overlap catastrophically;
- compact/expanded layout can degrade gracefully.

Optional simple adaptive pattern:

```text
compact width
  map / content + bottom sheet

expanded width
  map + side content pane
```

## 5.3 State survives configuration; identity survives process death

ViewModel is used for configuration/lifecycle continuity, but it is not a process-death database.

`SavedStateHandle`/saveable state may hold:

- route ID;
- unsent small booking form input;
- map camera state;
- UI selection.

DataStore may hold safe recovery identity.

Backend remains authority.

---

# 6. Local persistence and recovery

## 6.1 Not offline-first

Do not build a local authoritative Trip/Driver database.

Reasons:

- doubles authority;
- introduces conflict/sync semantics not required by course;
- makes failure reasoning harder;
- low ROI versus server-authoritative recovery.

## 6.2 DataStore scope

Android DataStore is appropriate for small/simple asynchronous state, not relational business datasets.

Use for:

```text
activeTripId
lastRole
safe onboarding flags
theme/preferences
installation identifier
non-sensitive map/UI preference
FCM registration metadata
```

Potentially use Proto DataStore if strong typing across multiple related fields provides clear value; Preferences DataStore is sufficient for very small key-value state.

Do not use DataStore as truth for:

```text
tripCompleted
driverAssigned
pickupVerified
paymentCaptured
driverAvailable
finalFare independent of Trip snapshot
```

## 6.3 RecoveryRepository

Conceptual interface:

```kotlin
interface RecoveryRepository {
    val activeTripId: Flow<String?>
    suspend fun markActiveTrip(id: String)
    suspend fun clearActiveTrip(id: String)
}
```

Clear marker only after:

- authoritative terminal/refetch confirms safe;
- logout/account switch invalidates its authorization scope;
- backend says no accessible active Trip exists.

## 6.4 Startup recovery

Rider:

```text
app start
→ restore auth
→ load activeTripId
→ GET Trip / GET active Trip
→ map canonical state to destination
→ active: navigate
→ terminal: detail + clear marker
→ unauthorized/not found: clear safely
```

Driver:

```text
app start
→ restore auth
→ GET Driver state
→ GET current offer/active assigned Trip when applicable
→ render canonical Driver graph state
→ evaluate whether foreground location session can/should resume
```

## 6.5 Offline UX

When offline:

- cached display may remain with stale indicator;
- no new authoritative assignment is fabricated;
- if a command definitely never left device, show retriable local failure;
- if a command may have left device, show UNKNOWN/recovering semantics;
- on reconnect, refetch active resource before enabling conflicting new action.

---

# 7. Driver location architecture

## 7.1 Product-to-platform state model

Driver location UX distinguishes:

```text
OFFLINE
PERMISSION_REQUIRED
LOCATION_SERVICE_DISABLED
STARTING_ONLINE
ONLINE_TRACKING
RESERVED_TRACKING
ON_TRIP_TRACKING
TRACKING_RECOVERY_REQUIRED
STOPPING
ERROR
```

These are mobile/platform states layered over authoritative Driver state.

## 7.2 Foreground location baseline

P0 online/active Driver tracking uses a user-visible location foreground service where platform policy requires continuous location while app is not visible.

Manifest/runtime baseline:

- foreground service declared with `location` type;
- `FOREGROUND_SERVICE_LOCATION`;
- coarse/fine location permission as needed;
- device location services enabled;
- foreground notification while service runs.

## 7.3 Start eligibility

Android background/while-in-use restrictions matter.

Preferred flow:

```text
visible Driver screen
→ user taps Go Online
→ validate/request permission
→ backend GoOnline
→ start location FGS while Activity is visible/eligible
→ begin updates
```

Do **not** design:

```text
random background receiver
→ silently start location FGS
```

unless a documented platform exemption and permission model actually applies.

A process restart/background event that discovers Driver should be online may produce:

```text
TRACKING_RECOVERY_REQUIRED
→ user-visible notification/screen
→ resume tracking legally
```

rather than falsely displaying active tracking.

## 7.4 Background location permission

Do not request `ACCESS_BACKGROUND_LOCATION` by default simply because the app has Driver location.

Only add it if a committed platform behavior truly requires starting/accessing location from background outside the chosen foreground-session model. Minimize permission surface.

## 7.5 Location source port

Domain-facing interface:

```kotlin
interface DriverLocationSource {
    fun updates(config: LocationCaptureConfig): Flow<LocationSample>
}
```

Concrete adapter may use the selected platform/provider implementation.

`LocationSample` conceptual:

```text
messageId
deviceSessionId
sequenceNo
latitude
longitude
capturedAt
accuracyMeters?
```

## 7.6 Sample identity and retry

Rules:

- `messageId` stable for one physical sample;
- `sequenceNo` monotonic within one device/session where used;
- retry of same sample uses same `messageId`;
- an old unsent sample may be dropped under explicit low-value telemetry policy;
- Android never changes Driver authoritative status based on sample send success alone.

### Persisted Driver grant versus local lifecycle generation

The leader-approved 2026-10-19 session contract is in Doc01 §1.5. Android stores
the server-issued grant/epoch as a recovery reference and keeps local callback
generation and sample sequence distinct. Recreating a process/uploader reuses a
valid persisted reference. Loss/retirement of that reference requires an explicit
authenticated recovery transition, not implicit creation through location/state
traffic. Persist a stable recovery request identity before dispatch; reconcile
its durable result after response loss, adopt only for the same authenticated
local generation, then refetch current Driver/Trip authority before resuming
reservation-sensitive operations. No token/provider fallback may fabricate an
authenticated owner. Production Identity availability is an independent gate.

Driver recovery and reservation decision records belong to driver_db. Their
transactions arbitrate epoch/operation identity alongside the owning Driver
guards. Definitive rejection evidence follows Doc01 §6.4; a missing record alone
never proves that a delayed original command cannot still commit. Tests use
real database arbitration and retain genuinely UNKNOWN results.

## 7.7 Sampling/backpressure

Course-scale policy must be configurable.

Avoid:

- emitting every sensor callback directly to network;
- unbounded buffer while offline;
- retry storm after reconnect.

Use:

- interval/min-distance policy;
- conflation/drop of superseded unsent telemetry where semantically safe;
- bounded queue;
- explicit reconnect behavior.

Exact intervals are tunable, not correctness guarantees.

## 7.8 Location privacy

- no tracking when Driver is offline;
- explain why tracking is needed;
- visible stop path: Go Offline;
- precise coordinates excluded from generic logs/analytics;
- Rider sees assigned Driver location needed for live pickup/trip only.

---

# 8. Maps and route abstraction

## 8.1 Provider boundary

Keep geocoding/route estimation behind a narrow port:

```kotlin
interface MapPlaceRepository {
    suspend fun searchPlaces(query: String): List<PlaceSuggestion>
    suspend fun reverseGeocode(point: GeoPoint): PlaceLabel?
    suspend fun estimateRoute(from: GeoPoint, to: GeoPoint): RouteEstimate
}
```

Map rendering itself may use the selected vendor Compose SDK in a platform/presentation adapter without leaking vendor model into `:domain`.

## 8.2 Domain geo types

```kotlin
data class GeoPoint(
    val latitude: Double,
    val longitude: Double
)

data class RouteEstimate(
    val distanceMeters: Long,
    val durationSeconds: Long?,
    val encodedPolyline: String?
)
```

Validate:

```text
-90 ≤ latitude ≤ 90
-180 ≤ longitude ≤ 180
finite values only
```

## 8.3 Map marker trust

```text
marker visible
≠ Driver definitely AVAILABLE
≠ Driver assigned to this Rider
```

Rider only displays current assigned Driver identity after authoritative Trip snapshot confirms it.

## 8.4 Route/ETA fallback

External route/ETA provider is not correctness-critical.

P0 can use:

- provider route estimate when available;
- deterministic distance/ETA proxy fallback.

No assignment invariant depends on vendor ETA.

---

# 9. Notification, FCM and optional realtime

## 9.1 Signal-first contract

FCM payload contains minimum routing identity:

```text
eventType
resourceType
resourceId
notificationId?
```

It should not contain authoritative mutable state.

Flow:

```text
backend commit
→ Notification worker
→ FCM signal
→ Android notification/deeplink
→ GET canonical resource
→ render current state
```

## 9.2 FCM process model

Firebase documents that:

- foreground/data handling may arrive in `FirebaseMessagingService`;
- background notification messages may be delivered to system tray;
- callbacks have a short execution window;
- deleted/missed-message scenarios can require a full server sync.

Architecture consequence:

> FCM is a wake-up/hint channel, not a durable business event log.

## 9.3 Longer background work

If a notification callback needs work longer than its execution window, use an appropriate persistent background-work mechanism (for example WorkManager) only for **client maintenance/sync**, never to own Trip/Driver business truth.

Examples appropriate for WorkManager:

- retry FCM token registration;
- deferred non-critical client sync;
- upload diagnostic artifact in test build.

Not appropriate:

- continuous Driver location;
- Saga recovery;
- authoritative Driver release;
- Matching retry.

## 9.4 Realtime P1

Optional WebSocket/SignalR may improve:

- matching stage responsiveness;
- live Driver marker refresh;
- offer/trip state update latency.

Contract remains:

```text
signal says “resource changed”
→ repository refetches/reconciles canonical snapshot
```

If realtime is unavailable:

- bounded polling/refetch;
- FCM + foreground refresh;
- correctness unchanged.

---

# 10. Networking and mobile error architecture

## 10.1 HTTP client responsibilities

One shared client stack handles:

- base URL/environment;
- auth token;
- correlation ID;
- serialization;
- bounded timeout;
- network exception classification;
- canonical error envelope;
- safe retry rules;
- optional debug tracing.

## 10.2 No blanket POST retry

Forbidden:

```text
automatic retry every POST on timeout with a new request identity
```

Allowed only when the domain operation explicitly supports same-identity retry.

Examples:

- GET/read: normal transient retry may be acceptable;
- idempotent CreateRide: same idempotency key;
- reservation: same `reservationId` and reconciliation-aware client;
- Payment: same `operationKey`.

## 10.3 Mobile error model

Conceptual domain error:

```kotlin
sealed interface AppError {
    data class Validation(...)
    data class Auth(...)
    data class Permission(...)
    data class Conflict(...)
    data class Transient(...)
    data class UnknownOutcome(...)
    data class Terminal(...)
    data class NetworkUnavailable(...)
}
```

With:

```text
RetryDirective:
DO_NOT_RETRY
RETRY_SAME_COMMAND
RECONCILE_EXISTING
REFRESH_RESOURCE
REAUTH_OR_USER_ACTION
SHOW_TERMINAL_RESULT
```

## 10.4 Snapshot-first API

Android prefers canonical resource snapshots over reconstructing truth from multiple signals.

Conceptual `TripSnapshot`:

```text
tripId
state
statusVersion
pickup/dropoff
FareSnapshot
matchingSummary
matchingRound
assignedDriverSafe?
assignmentStatus?
rescueSummary?
pickupVerificationSummary?
paymentSummary
created/accepted/started/completed timestamps
lastUpdatedAt
```

Driver snapshot must not receive clear Rider PIN before user entry.

Debug-only fields may include masked IDs/stage/version.

## 10.5 API surface — conceptual only

Rider:

```text
POST /rides
GET  /rides/{tripId}
POST /rides/{tripId}/cancel
GET  /rides/active
GET  /rides/history
GET  /fare/preview
GET  /rides/{tripId}/pickup-challenge
```

Driver:

```text
POST /drivers/me/online
POST /drivers/me/offline
POST /drivers/me/location
GET  /drivers/me/state
GET  /driver-offers/current
POST /rides/{tripId}/accept
POST /rides/{tripId}/reject
POST /rides/{tripId}/unable-to-pickup
POST /rides/{tripId}/verify-pickup-pin
POST /rides/{tripId}/start
POST /rides/{tripId}/complete
```

Exact paths belong to executable contracts.

---

# 11. Backend service architecture

## 11.1 Service boundaries

### Identity Service

Owns:

- registration/login baseline;
- account identity;
- Rider/Driver role;
- token/session issuance/validation support;
- safe profile fields.

Does not own Trip/Driver operational state.

### Driver Service

Owns:

- Driver aggregate;
- active vehicle baseline;
- OFFLINE/AVAILABLE/RESERVED/ON_TRIP;
- reservation and release;
- reservation fencing;
- latest accepted location ingress data needed by service policy;
- Driver authoritative events.

### Trip Service

Owns:

- Trip aggregate/FSM;
- Rider ownership;
- FareSnapshot;
- current assignment reference;
- acceptance/reject/cancel/start/complete legality;
- Ride Rescue orchestration;
- PickupChallenge;
- persisted Saga/workflow state;
- Trip Outbox.

### Matching Service

Owns:

- MatchingRound;
- MatchingStageSnapshot;
- MatchingAttempt;
- stage/ranking config;
- Redis candidate projection;
- candidate discovery/ranking;
- reservation attempt orchestration;
- terminal matching result/outbox.

### Payment Service

Owns:

- authorize/capture/void logical operations;
- operation idempotency;
- deterministic failure simulator;
- Payment state/result;
- Payment Outbox.

### Notification Worker

Owns:

- notification projection/delivery side effect;
- FCM send;
- notification dedup where needed.

It cannot make Trip correctness depend on notification success.

## 11.2 Gateway

YARP edge responsibilities:

- route requests;
- consistent correlation;
- auth forwarding/policy integration;
- request/body limits;
- selective rate limiting;
- edge observability;
- health/destination policy as useful.

Gateway does not:

- own business aggregate;
- orchestrate Saga;
- maintain Driver reservation;
- become a shared business DB.

---

# 12. PostgreSQL persistence strategy

## 12.1 Service-owned databases/roles

Course baseline may use one physical PostgreSQL server for operational simplicity while keeping:

- separate logical database/schema according to frozen project choice;
- separate service DB role;
- no cross-service write grants;
- migrations owned by the service.

The key property is **ownership/isolation**, not number of physical machines.

## 12.2 Why PostgreSQL is correctness authority

Use relational constraints/transactions for:

- Driver reservation uniqueness/current-state mutation;
- Trip state + Outbox;
- MatchingRound/Attempt durability;
- Payment operation idempotency;
- consumer dedup record where local atomicity requires it.

## 12.3 OCC / conditional mutation

Driver reservation should be one guarded database mutation/transaction.

Conceptual:

```sql
UPDATE drivers
SET status = 'RESERVED',
    reservation_id = :reservationId,
    reserved_trip_id = :tripId,
    version = version + 1
WHERE driver_id = :driverId
  AND status = 'AVAILABLE'
  AND version = :expectedVersion;
```

or equivalent constraint/locking design.

Success cardinality must be one.

The exact SQL is executable source, but the semantics must implement `RHI-001/RHI-002`.

## 12.4 Fencing release

Conceptual release:

```sql
UPDATE drivers
SET ...
WHERE driver_id = :driverId
  AND reservation_id = :reservationId
  AND reserved_trip_id = :tripId
  AND status = 'RESERVED';
```

A stale old release becomes no-op/conflict.

## 12.5 Idempotency/dedup storage

Use unique constraints for:

- HTTP idempotency identity where applicable;
- Payment `operationKey`;
- processed `messageId`;
- `reservationId`;
- Matching `(tripId, matchingRound)`.

Application checks alone are insufficient under concurrency.

---

# 13. Matching and Redis projection

## 13.1 Why Redis exists

Redis is used for:

- GEO candidate discovery;
- fast derived Driver availability/location projection.

It is not:

- transaction coordinator;
- Driver reservation authority;
- source of Trip state.

## 13.2 Projection shape

Conceptual:

```text
DriverProjection
├─ driverId
├─ derivedStatus
├─ driverAggregateVersion
├─ latitude
├─ longitude
├─ capturedAt
├─ deviceSessionId?
├─ sequenceNo?
└─ lastLocationMessageId
```

Eligibility:

```text
derivedStatus == AVAILABLE
AND accepted location is fresh enough
```

## 13.3 GEO query

Matching stage:

```text
GEOSEARCH / equivalent
→ radius/box
→ bounded candidates
→ load projection metadata
→ filter eligibility/freshness
→ deterministic score
```

Redis documents `GEOSEARCH` as the primitive for searching geospatial members inside a radius/box.

## 13.4 Atomic projection guard

State metadata and GEO eligibility should update atomically enough that readers do not observe a half-applied unsafe state.

Recommended design:

- short Redis Function containing version/freshness guard + metadata/GEO membership mutation.

Redis Functions execute atomically; keep them short because atomic execution blocks Redis while running.

## 13.5 Projection rebuildability

Because Redis is derived:

- authoritative event/state sources must be sufficient to rebuild required projection;
- loss of Redis can reduce Matching availability but should not create wrong Driver ownership;
- rebuild tooling may be course-scale/manual scripted, not production streaming platform.

---

# 14. Progressive Matching execution

## 14.1 Pipeline

```text
Trip requests matching
  ↓
Matching creates/loads MatchingRound
  ↓
open current stage
  ↓
Redis GEO query
  ↓
filter eligibility/freshness
  ↓
score deterministically
  ↓
persist stage snapshot + attempt identities
  ↓
attempt candidates
  ↓
ReserveDriver over synchronous authority boundary
  ↓
success / conflict / unknown
```

## 14.2 Why reservation is synchronous

Candidate iteration needs an immediate authoritative answer where possible.

Matching→Driver reserve is therefore a synchronous authority-decision call with:

- short bounded timeout;
- stable `reservationId`;
- domain conflict response;
- UNKNOWN reconciliation contract.

Asynchronous messaging would not remove the need for identity/reconciliation; it would only change orchestration latency/shape.

## 14.3 Serial/conservative attempt baseline

For P0, process candidate reservation attempts serially or with a deliberately bounded concurrency strategy that cannot create multiple active assignments.

Serial baseline has high ROI:

- simpler correctness;
- deterministic evidence;
- easier unknown-outcome reasoning;
- enough course-scale performance.

Do not parallelize just to look “distributed.”

## 14.4 Candidate snapshot persistence

Persist order/identity before crossing Driver network boundary.

This ensures:

- process restart knows which attempt was in flight;
- same stage does not silently reorder based on newer Redis state;
- UNKNOWN can reconcile same attempt;
- defense can reconstruct why a Driver was tried.

## 14.5 Matching configuration

Versioned config:

```yaml
rankingConfigVersion: v1
stages:
  - S0
  - S1
  - S2
weights:
  distance: ...
  etaProxy: ...
  freshnessPenalty: ...
  idleBoost: ...
freshnessThreshold: ...
normalization: ...
```

Exact values are tunable and measured; changing semantic meaning requires Decision Log/test update.

---

# 15. HTTP resilience and UNKNOWN outcomes

## 15.1 Selective resilience

Modern .NET HTTP resilience libraries can combine timeouts, retry, circuit breaker and concurrency/rate limiting.

Do not enable a standard pipeline blindly for every request.

Per dependency decide:

- is the method read-only?
- is same-identity retry safe?
- can timeout hide a committed side effect?
- who owns retry?
- is hedging forbidden?

## 15.2 Matching→Driver reserve

Recommended:

- connect/request attempt timeout bounded;
- circuit breaker for repeated dependency outage;
- no hedging;
- no retry that generates a new `reservationId`;
- retry only if same-identity semantics are safe;
- UNKNOWN transitions into explicit reconciliation.

## 15.3 Query/read client

For GET/read-only calls:

- small bounded transient retry can be acceptable;
- total timeout;
- circuit breaker if useful.

## 15.4 Retry multiplication

Avoid:

```text
HTTP retry × Saga retry × message retry
```

Each boundary has one retry owner.

## 15.5 Circuit breaker meaning

Circuit breaker protects resource usage and accelerates failure during dependency outage.

It does **not** prove the previous side effect did not happen.

When a side-effecting request was already sent, unknown-outcome semantics still apply.

---

# 16. RabbitMQ messaging architecture

## 16.1 Communication boundary

Baseline:

- REST/HTTP for client calls and synchronous authority decisions;
- RabbitMQ for integration commands/events, Payment workflow, notifications and recovery-friendly async steps.

## 16.2 Delivery claim

The project expects:

```text
at-least-once transport
```

and aims for:

```text
effectively-once logical business effect
```

where defined by `RHI-*`.

No global exactly-once claim.

## 16.3 Message envelope

Conceptual headers/body metadata:

```text
messageId
messageType
schemaVersion
correlationId
causationId?
aggregateId
aggregateVersion?
occurredAt
trace context in transport metadata
business payload
```

Never put secrets such as Pickup PIN into generic headers.

## 16.4 Transactional Outbox

For required integration event coupled to relational state:

```text
BEGIN
  mutate aggregate
  insert outbox row
COMMIT
```

Relay:

```text
claim pending row
→ publish persistent message
→ wait for publisher confirm
→ mark published
```

Failure windows:

| Window | Required result |
|---|---|
| crash before DB commit | neither state nor outbox exists |
| crash after commit before relay | pending outbox publishes after restart |
| broker unavailable | row remains/retries pending |
| broker accepts but confirm lost | same `messageId` may republish |
| relay crashes after confirm before mark | duplicate possible, loss avoided |

## 16.5 Publisher confirms

RabbitMQ explicitly separates publisher confirms from consumer acknowledgements.

Use confirms for critical publication acceptance/durability evidence.

Never mark Outbox published before the required confirm contract.

## 16.6 Consumer ACK

Critical consumer:

```text
receive
→ validate/dedup
→ local durable business effect
→ local outgoing Outbox if required
→ commit
→ ACK
```

Crash after commit before ACK produces redelivery; dedup makes it safe.

## 16.7 Retry and DLQ

Use bounded delayed retry / dead-lettering.

Rules:

- classify retryable versus poison/domain failure;
- finite retry count/time;
- poison does not block healthy traffic forever;
- DLQ/error store is observable;
- no “blind requeue forever.”

RabbitMQ 4.3 added broker capabilities including delayed retry support for quorum queues, but the project must still make retry ownership/business semantics explicit.

## 16.8 Quorum queue profile

Development:

```text
one RabbitMQ node
```

Final reliability profile:

```text
3 RabbitMQ nodes
critical queues configured as quorum queues
```

One-node profile proves application semantics/durability, not HA.

Three-node RabbitMQ validates broker majority behavior only; it does not make PostgreSQL/Redis/full system HA.

---

# 17. Saga orchestration

## 17.1 Why Saga

The ride workflow crosses:

- Trip;
- Driver reservation;
- Payment;
- Matching;
- notifications.

No cross-service ACID transaction.

Use persisted Saga/workflow state in Trip for operations that require coordination.

## 17.2 Conceptual ride Saga

```text
Create Trip
→ start Matching
→ reserve Driver
→ accept Driver
→ authorize Payment
→ READY_TO_START
→ verify pickup
→ StartTrip
→ CompleteTrip
→ capture Payment
→ complete Driver
```

Not every arrow must be one Saga step; implementation groups according to authority.

## 17.3 Compensation before pivot

Before `IN_PROGRESS`, legal compensation can include:

- release Driver reservation;
- void Payment authorization;
- cancel matching;
- mark Trip cancelled.

Compensation is a **new business action**, not rollback of another database.

## 17.4 Point of no return

At/after physical trip start:

- do not compensate by pretending the ride did not happen;
- forward recovery handles Driver/Payment/notification failures.

After `COMPLETED`, Payment capture may be pending/review, but Trip remains terminal.

## 17.5 Saga persistence

Persist enough to restart:

```text
workflow/saga id
tripId
current step/state
operation identities
attempt/retry metadata
last outcome/error class
timestamps
```

“In-memory orchestrator knows what to do” is not recovery design.

---

# 18. Ride Rescue implementation architecture

## 18.1 Server-owned workflow

Android command:

```text
ReportUnableToPickup
```

Server:

```text
Trip validates current accepted assignment
→ Trip RECOVERING + durable cleanup intent
→ revoke PickupChallenge
→ exact Driver Release
→ UNKNOWN? reconcile same reservation
→ conclusive cleanup
→ matchingRound++
→ Trip MATCHING
→ Matching creates replacement round
→ replacement Driver
→ new PickupChallenge
```

## 18.2 Android behavior

Android:

- shows `RECOVERING`;
- keeps same `activeTripId`;
- does not create local “replacement Trip”;
- refetches canonical Trip;
- routes to matching/assigned screen based on state;
- does not retain old PIN as valid state.

## 18.3 Stale old-driver command guard

Accept/Start/Verify commands include/currently resolve enough assignment identity for Trip to reject old contexts.

Old Driver UI after stale notification:

```text
tap action
→ server rejects/returns current-state conflict
→ app refreshes
→ old offer disappears
```

---

# 19. Pickup PIN implementation architecture

## 19.1 Challenge creation

Trip creates PickupChallenge only for current accepted assignment according to policy.

Store a protected verifier/representation appropriate to implementation; do not log clear PIN.

## 19.2 Rider delivery

Rider fetches current Trip/PickupChallenge over authenticated API.

Clear PIN appears only in Rider-facing authenticated screen.

Do not put clear PIN in:

- FCM;
- deep link;
- generic analytics;
- trace;
- normal server log.

## 19.3 Driver verification

Driver sends:

```text
tripId
pickupChallengeId
PIN
```

Server derives Driver actor and validates current assignment.

## 19.4 Attempt control

Use:

- bounded wrong-attempt policy;
- rate limiting where practical;
- safe observability counter without PIN value.

## 19.5 Rescue interaction

Before replacement assignment:

```text
old challenge → REVOKED
```

After new assignment becomes current:

```text
new challenge
```

Never share the old PIN across assignment change.

---

# 20. Payment architecture

## 20.1 Thin mobile, deep semantics

Android renders payment summary and receipt but does not integrate real card/bank network.

Trip Saga produces logical commands:

```text
AuthorizePayment(operationKey)
CapturePayment(operationKey)
VoidPayment(operationKey)
```

Payment owns result.

## 20.2 Deterministic simulator

Payment Simulator should support controlled scenarios:

- authorize success;
- authorize decline;
- response delay/timeout;
- duplicate command;
- capture success;
- capture pending/failure.

This is higher ROI than external payment SDK.

## 20.3 Operation idempotency

Database unique constraint/index on `operationKey` or equivalent.

Same logical command returns canonical previous/current result.

---

# 21. Authentication and security architecture

## 21.1 Edge/API security

Baseline:

- JWT or the project's maintained ASP.NET authentication mechanism;
- Rider/Driver policies;
- derive actor from claims/session;
- route authorization;
- server input validation;
- request/body limits;
- rate limiting on sensitive/high-abuse paths;
- TLS for externally exposed demo endpoint.

## 21.2 Token storage

No backend secret/API private credential in APK.

Session token storage uses a maintained Android/platform-backed secure approach appropriate to selected auth mechanism.

Do not invent custom cryptography.

## 21.3 PIN secret

Treat PIN as a short-lived secret:

- no logs;
- no crash breadcrumbs;
- no notification payload;
- no analytics;
- no public share.

## 21.4 Debug/fault endpoints

Fault injection/debug admin endpoints:

- only in test/demo profile;
- explicit authorization or local-network boundary;
- disabled in normal release profile.

---

# 22. Observability architecture

## 22.1 Purpose

Observability supports:

- explanation;
- failure localization;
- evidence;
- performance measurement.

It is not:

- business truth;
- recovery state;
- correctness authority.

## 22.2 OpenTelemetry path

```text
ASP.NET/HTTP + custom business spans
RabbitMQ producer/consumer context
database/Redis instrumentation where appropriate
        ↓
OpenTelemetry Collector
        ↓
traces / metrics / logs backend
```

Recommended course stack:

- OTel Collector;
- Prometheus;
- Grafana;
- Jaeger or one trace backend.

Do not add multiple overlapping telemetry stacks.

## 22.3 Messaging context propagation

OpenTelemetry messaging conventions require propagation of message creation/trace context to correlate producer and consumer work.

Store trace context in transport metadata, not business JSON identity.

Business payload keeps:

- `messageId`;
- `correlationId`;
- aggregate/business IDs.

## 22.4 Required service resource tags

```text
service.name
service.instance.id
deployment.environment
```

## 22.5 Useful metrics

### Mobile/API

- CreateRide latency/error/idempotency-hit;
- active Trip recovery success/failure;
- notification-open→canonical-state latency.

### Matching

- round/stage duration;
- candidate count;
- reserve success/conflict/unknown;
- reconciliation duration;
- stage distribution S0/S1/S2;
- no-driver rate.

### Location

- accepted/rejected/stale sample rate;
- projection lag;
- current online sessions.

### Workflow

- cancel cleanup latency;
- Ride Rescue old-cleanup latency;
- Ride Rescue replacement duration/outcome;
- Saga pending/compensation/review count.

### PIN

- verify success;
- wrong/expired/replay/superseded reject count;
- never PIN value.

### Messaging

- queue depth;
- redelivery;
- retry;
- DLQ;
- consumer latency;
- Outbox pending count/oldest age/publish latency.

### Payment

- idempotency hit;
- auth/capture state;
- pending/review count.

## 22.6 Mobile analytics separation

If added:

Allowed:

```text
screen_view
booking_started
matching_stage_shown
ride_rescue_shown
pickup_pin_screen_shown
```

Avoid:

- precise location;
- PIN;
- raw reservation/payment identity;
- sensitive PII.

---

# 23. Runtime environments

## 23.1 Profiles

### `local`

- Android emulator(s)/physical devices;
- core Docker Compose;
- one RabbitMQ node;
- PostgreSQL;
- Redis;
- core services.

### `test`

- deterministic fixtures;
- Testcontainers/integration dependencies where used;
- faultpoints;
- automated assertions.

### `obs`

- OTel Collector;
- Prometheus/Grafana;
- trace backend.

### `ha`

- three RabbitMQ nodes;
- quorum queues;
- broker-node-loss validation.

### `fault`

- testing-only fault injection;
- response suppression;
- controlled crash;
- network isolation scripts.

### `perf`

- load generator;
- controlled service replica/config;
- raw result export.

### `demo`

- deterministic seeded accounts/drivers;
- fixed scenario controls;
- no uncontrolled external dependency required for core proof.

## 23.2 No production claim

Course deployment is not production multi-region ride-hailing.

Explicit limitations:

- one physical PostgreSQL baseline;
- one Redis baseline;
- one demo region;
- course hardware;
- controlled user/load scale;
- no production incident/on-call stack.

---

# 24. Repository shape

Conceptual monorepo:

```text
ride-hailing/
├─ android/
│  ├─ app/
│  ├─ presentation/
│  ├─ domain/
│  ├─ data/
│  └─ gradle/
│
├─ backend/
│  ├─ gateway/
│  ├─ services/
│  │  ├─ identity/
│  │  ├─ driver/
│  │  ├─ trip/
│  │  ├─ matching/
│  │  └─ payment/
│  ├─ workers/
│  │  └─ notification/
│  ├─ contracts/
│  └─ shared/
│
├─ infra/
│  ├─ compose/
│  ├─ postgres/
│  ├─ rabbitmq/
│  ├─ redis/
│  └─ observability/
│
├─ tests/
│  ├─ integration/
│  ├─ fault/
│  ├─ performance/
│  └─ fixtures/
│
└─ docs/
   ├─ 00-product-scope-flows.md
   ├─ 01-trip-matching-safety-contract.md
   ├─ 02-architecture-engineering.md
   ├─ 03-verification-demo.md
   └─ 04-team-execution-plan.md
```

`shared/` may contain:

- message envelope primitives;
- observability helpers;
- common error/contract infrastructure.

It must not become:

- shared business database;
- shared aggregate repository;
- shortcut around authority ownership.

---

# 25. Demo fixtures and determinism

Seed:

```text
Rider Alice
Rider Bob

Driver D1 — near
Driver D2 — medium
Driver D3 — farther
```

Fixtures support:

- D1 reject;
- S0 exhausted;
- S1 selects D2;
- Driver accepted then unable → Rescue;
- replacement Driver;
- deterministic PickupChallenge;
- two Riders contend for one Driver;
- reserve response suppression;
- stale location injection;
- duplicate message;
- process restart.

Coordinates live in fixture/config, not scattered through UI code.

External map/geocoder outage must not make distributed correctness demo impossible; use seeded coordinates/labels as fallback.

---

# 26. Build/release quality

## 26.1 Build variants

Recommended:

```text
debug
demo
release
```

`demo` may expose:

- fault trigger UI;
- correlation ID;
- matching stage;
- masked reservation;
- seed reset.

`release` excludes unsafe fault/debug controls.

## 26.2 CI baseline

At minimum:

- formatting/lint;
- Android unit tests;
- backend unit tests;
- build all core services;
- migration validation;
- integration tests;
- selected concurrency/reliability smoke tests;
- release APK build on protected pipeline.

Full fault/perf profiles can run on scheduled/manual CI if too expensive for every PR.

## 26.3 Dependency governance

Patch update in a frozen major/minor family:

- dependency PR;
- unit/integration regression;
- critical fault regression if relevant.

Changing:

- broker;
- DB major;
- authority boundary;
- persistence model;
- Android module model

requires architecture review.

---

# 27. Performance strategy

## 27.1 Do not optimize before semantics

Order:

```text
correctness
→ deterministic tests
→ representative measurement
→ bottleneck
→ optimization
→ re-measure
```

## 27.2 Mobile performance P1

Preferred critical user journeys:

1. cold launch → authenticated role home;
2. Rider Home → Booking → Matching screen;
3. Driver notification/open → Offer.

Use Macrobenchmark and Baseline Profile after Core Gate.

Android recommends generating Baseline Profiles around critical user journeys and measuring on device.

## 27.3 Backend performance

Measure:

- CreateRide/API latency;
- contention curve;
- Matching latency;
- Redis candidate query;
- RabbitMQ consumer throughput;
- outage backlog drain;
- recovery time.

Do not claim Grab/Uber scale.

## 27.4 Matching experiment

Compare on deterministic datasets:

### Baseline A

```text
nearest-only
```

### Policy B

```text
progressive deterministic
```

Measure:

- assignment success rate;
- p50/p95 time-to-assignment;
- attempts per Trip;
- stage distribution;
- pickup distance/ETA proxy;
- stale candidate exclusion;
- idle/fairness distribution if implemented;
- contention behavior.

This is report evidence, not a reason to add ML.

---

# 28. Engineering governance

## 28.1 Architecture PR template

Critical PR states:

```text
Affected flow:
Affected RHI-*:
Affected ARCH-RH-*:
Authority owner:
Stable logical identity:
Timeout/UNKNOWN behavior:
Retry owner:
Persistence/messaging boundary:
Tests/evidence:
Second reviewer:
```

## 28.2 New dependency gate

Before adding a technology:

1. Which named requirement does it close?
2. Can the committed stack close it more simply?
3. What test/ops burden does it add?
4. Who owns it?
5. Does it change authority/invariant?
6. What feature gets cut to pay for it?

If answers are weak, reject it.

## 28.3 Architecture decision register

| ID | Decision | Status |
|---|---|---|
| **MOB-A01** | one Android APK with Rider/Driver role graphs | ACCEPTED |
| **MOB-A02** | four Android Gradle modules | ACCEPTED |
| **MOB-A03** | Compose + UDF + immutable `UiState` + ViewModel/StateFlow | ACCEPTED |
| **MOB-A04** | type-safe routes carry IDs, not mutable authoritative objects | ACCEPTED |
| **MOB-A05** | DataStore only for small recovery/preferences state | ACCEPTED |
| **MOB-A06** | no authoritative local Trip/Driver database | ACCEPTED |
| **MOB-A07** | user-visible location FGS for online/active Driver tracking | ACCEPTED |
| **MOB-A08** | API 36 / Android 16 behavior is baseline | ACCEPTED |
| **MOB-A09** | FCM/realtime are signals → canonical refetch | ACCEPTED |
| **MOB-A10** | Matching/ranking runs server-side | ACCEPTED |
| **MOB-A11** | Redis GEO is derived candidate projection | ACCEPTED |
| **MOB-A12** | Driver reservation authority is PostgreSQL-backed Driver Service | ACCEPTED |
| **MOB-A13** | Matching persists round/stage/attempt identity before remote reserve | ACCEPTED |
| **MOB-A14** | UNKNOWN reserve reconciles same `reservationId` | ACCEPTED |
| **MOB-A15** | RabbitMQ + Outbox + dedup; at-least-once expected | ACCEPTED |
| **MOB-A16** | selective HTTP resilience; no blanket side-effect retry/hedging | ACCEPTED |
| **MOB-A17** | Ride Rescue server-orchestrated | ACCEPTED |
| **MOB-A18** | PickupChallenge current-assignment bound | ACCEPTED |
| **MOB-A19** | Payment Simulator keeps distributed semantics but thin mobile UX | ACCEPTED |
| **MOB-A20** | OTel evidence stack, not business authority | ACCEPTED |
| **MOB-A21** | Docker Compose baseline; no Kubernetes P0 | ACCEPTED |
| **MOB-A22** | P1 performance work before optional feature breadth | ACCEPTED |
| **DEC-W10-G1** | staged W10 durable-core acceptance; original G1 lifecycle condition stays open (`NOT_PROVEN`) | APPROVED_BY_TECHNICAL_LEADER (2026-10-28) |
| **DEC-W10-DRIVER-RELEASE** | guarded service HTTP is the sole Driver release execution path; no RabbitMQ release consumer | APPROVED_BY_TECHNICAL_LEADER (2026-10-28) |
| **DEC-W10-PAYMENT-VOID** | RabbitMQ is the production Payment Void transport; Development HTTP is not production proof | APPROVED_BY_TECHNICAL_LEADER (2026-10-28) |
| **DEC-W11-RESCUE-PAYMENT** | Ride Rescue keeps one Trip Saga and reuses/reconciles the same Trip-scoped authorization | APPROVED_DESIGN_DIRECTION (2026-10-28) |

Detailed scope, constraints and the W11 contract appendix: `docs/DECISION-LOG.md`.

---

# 29. Rejected architecture alternatives

## 29.1 Feature-per-module explosion

Rejected because:

- higher build/DI/navigation complexity;
- little isolation value at this team size;
- package boundaries are sufficient.

## 29.2 Local Room authoritative mirror

Rejected because:

- creates split-brain/sync problem;
- weakens server authority story;
- low ROI for connected ride-hailing course prototype.

Room may be reconsidered only if a future offline/read-heavy requirement appears.

## 29.3 Client-side matching

Rejected because:

- stale/incomplete data;
- tamperable;
- inconsistent across clients;
- hard to reproduce;
- bypasses central Driver authority.

## 29.4 Redis lock for reservation

Rejected because final Driver invariant belongs in Driver persistent authority.

Redis is kept as fast projection.

## 29.5 Generic automatic retries

Rejected because timeout can hide committed side effects.

Retry is operation-specific.

## 29.6 WebSocket as truth

Rejected because connection can drop and messages can be missed.

Realtime is a signal optimization only.

## 29.7 WorkManager for continuous location

Rejected because continuous user-visible Driver tracking is a foreground location session, not deferred guaranteed background work.

## 29.8 Real payment

Rejected because regulated/external integration cost overwhelms course value.

## 29.9 ML ranking

Rejected until deterministic baseline is proven; no dataset/model evaluation scope.

## 29.10 Kubernetes

Rejected P0 because Docker Compose already proves independent services/network/broker/data ownership/fault scenarios.

---

# 30. End-to-end component flows

## 30.1 Create Ride

```text
RiderScreen
→ RiderBookingViewModel
→ CreateRideUseCase
→ TripRepository
→ Gateway
→ Trip Service
→ Trip TX + Outbox
→ TripSnapshot
→ RecoveryRepository(activeTripId)
→ RiderMatchingRoute
```

## 30.2 Matching

```text
Trip Outbox
→ RabbitMQ
→ Matching consumer
→ MatchingRound
→ Redis GEO
→ eligibility/freshness
→ deterministic ranking
→ persist stage + attempts
→ attempt IN_FLIGHT
→ Driver Reserve HTTP
→ Driver DB conditional TX + Outbox
→ reserve result
→ Matching attempt result
→ Driver event/result
→ Trip current-round guard
→ notification/realtime signal
→ Android refetch
```

## 30.3 Driver Offer

```text
Trip/Notification signal
→ FCM
→ Driver app
→ GET current offer
→ DriverOfferViewModel
→ Accept
→ Trip command
→ canonical snapshot
```

## 30.4 Cancel race

```text
Rider Cancel
→ Trip CANCELLED + durable cleanup intent

simultaneously:
Matching Reserve succeeds late
→ DriverReserved evidence
→ Trip remains CANCELLED
→ exact ReleaseDriver
→ Driver fenced release
```

## 30.5 Ride Rescue

```text
Driver A accepted
→ ReportUnableToPickup
→ Trip RECOVERING
→ old challenge revoked
→ ReleaseDriver(A, reservationA)
→ if UNKNOWN: reconcile
→ cleanup conclusive
→ round++
→ Matching
→ Driver B
→ new challenge
→ Rider/Driver refetch same tripId
```

## 30.6 Pickup verification

```text
Rider Trip snapshot
→ display clear current PIN

Driver:
enter PIN
→ VerifyPickupPin
→ Trip validates current assignment/challenge
→ VERIFIED
→ canonical snapshot
→ StartTrip enabled by server state
```

## 30.7 Process death

```text
activeTripId persisted
→ Android process killed
→ app restart
→ session restore
→ recovery marker
→ GET canonical Trip
→ route to current state
```

## 30.8 Commit-before-ACK crash

```text
consumer receives message
→ DB effect + dedup commit
→ process crashes before ACK
→ broker redelivers
→ dedup detects same messageId
→ no second effect
→ ACK
```

---

# 31. Architecture-to-report mapping

Later report chapters can derive directly:

| Report section | Source in Doc 02 |
|---|---|
| Overall system architecture | §0–1 |
| Mobile architecture | §2–6 |
| Location/maps/realtime | §7–9 |
| API/network/error handling | §10 |
| Microservices/backend | §11–12 |
| Matching/Redis | §13–15 |
| Messaging/reliability | §16 |
| Saga/recovery | §17–20 |
| Security/privacy | §21 |
| Observability | §22 |
| Deployment/repository | §23–26 |
| Performance/evaluation design | §27 |
| Design decisions/trade-offs | §28–29 |
| Sequence flows | §30 |

This keeps implementation report-ready without copying weekly execution history into architecture.

---

# 32. External validation references

These sources validate current platform/technology semantics. They do not override Docs 00/01.

## Android

1. **Android Developers — UI layer / UDF**  
   https://developer.android.com/topic/architecture/ui-layer  
   Supports immutable UI state, ViewModel/state-holder responsibility and unidirectional data flow.

2. **Android Developers — lifecycle-aware coroutines/Flow**  
   https://developer.android.com/topic/libraries/architecture/coroutines  
   Supports lifecycle-aware Flow collection including `collectAsStateWithLifecycle`.

3. **AndroidX Navigation — type-safe Kotlin routes**  
   https://developer.android.com/jetpack/androidx/releases/navigation  
   Documents type-safe Kotlin DSL routes using serializable objects/data classes.

4. **Android Developers — DataStore**  
   https://developer.android.com/jetpack/androidx/releases/datastore  
   DataStore provides asynchronous/consistent/transactional storage for small persistent state.

5. **Android Developers — Save UI states**  
   https://developer.android.com/topic/libraries/architecture/saving-states  
   Distinguishes ViewModel/configuration survival from system process death.

6. **Android Developers — Foreground service types / location**  
   https://developer.android.com/develop/background-work/services/fgs/service-types  
   Documents `location` foreground-service type, `FOREGROUND_SERVICE_LOCATION` and runtime prerequisites.

7. **Android Developers — background FGS restrictions**  
   https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start  
   Documents background-start and while-in-use permission restrictions.

8. **Android Developers — Android 16 target behavior**  
   https://developer.android.com/about/versions/16/behavior-changes-16  
   Documents API 36 edge-to-edge, predictive back and large-screen/adaptive changes.

9. **Android Developers — Baseline Profiles**  
   https://developer.android.com/topic/performance/baselineprofiles/create-baselineprofile  
   Recommends Baseline Profiles generated from critical user journeys and measured via Macrobenchmark.

10. **Firebase — Receive messages on Android**  
    https://firebase.google.com/docs/cloud-messaging/android/receive-messages  
    Documents foreground/background message delivery and the short `onMessageReceived` execution window.

## Backend / distributed systems

11. **.NET Support Policy**  
    https://dotnet.microsoft.com/en-us/platform/support/policy  
    .NET 10 is active LTS at the 2026 baseline.

12. **Microsoft .NET resilience**  
    https://learn.microsoft.com/en-us/dotnet/core/resilience/  
    Documents current .NET resilience libraries and pipeline mechanisms.

13. **YARP rate limiting**  
    https://learn.microsoft.com/en-us/aspnet/core/fundamentals/servers/yarp/rate-limiting?view=aspnetcore-10.0  
    Validates edge rate-limiter integration.

14. **RabbitMQ — Consumer Acknowledgements and Publisher Confirms**  
    https://www.rabbitmq.com/docs/confirms

15. **RabbitMQ — Quorum Queues**  
    https://www.rabbitmq.com/docs/quorum-queues

16. **RabbitMQ — Release Information**  
    https://www.rabbitmq.com/release-information  
    RabbitMQ 4.3.x is the current supported release family at this baseline.

17. **PostgreSQL 18 documentation / release policy**  
    https://www.postgresql.org/docs/18/  
    https://www.postgresql.org/support/versioning/  
    PostgreSQL 18 is current stable/supported; minor updates are recommended within the major line.

18. **Redis — GEOSEARCH**  
    https://redis.io/docs/latest/commands/geosearch/

19. **Redis — Functions**  
    https://redis.io/docs/latest/develop/programmability/functions-intro/

20. **Redis 8.10 release notes**  
    https://redis.io/docs/latest/operate/oss_and_stack/stack-with-enterprise/release-notes/redisce/redisos-8.10-release-notes/

21. **OpenTelemetry — Messaging semantic conventions**  
    https://opentelemetry.io/docs/specs/semconv/messaging/  
    Supports producer/consumer context propagation and messaging trace semantics.

22. **OpenTelemetry .NET releases**  
    https://github.com/open-telemetry/opentelemetry-dotnet/releases  
    Current stable core line at this baseline includes 1.17.0.

---

# 33. Freeze checklist for Doc 02

Before promoting to **ACCEPTED/FROZEN**:

- [ ] module graph is exactly one agreed baseline and reflected by Gradle;
- [ ] no Android package creates a competing business authority;
- [ ] UDF/reducer usage is limited to complex flows, not ceremony everywhere;
- [ ] route arguments carry IDs rather than mutable authoritative objects;
- [ ] DataStore contains only small safe recovery/preferences state;
- [ ] process-death recovery maps to `RHI-020/RHL-005`;
- [ ] API 36 edge-to-edge/predictive-back/window behavior is tested in Doc 03;
- [ ] Driver online flow starts location FGS only through legal platform path;
- [ ] location permission/background-permission strategy is explicit and minimal;
- [ ] FCM/realtime remain signal-only;
- [ ] Matching ranking executes only on backend;
- [ ] Redis remains derived/rebuildable and cannot reserve Driver;
- [ ] Matching stage/attempt persists before side-effecting reserve;
- [ ] UNKNOWN reserve uses same `reservationId`;
- [ ] retry/timeout/circuit breaker has one owner per dependency;
- [ ] no side-effecting hedging is enabled accidentally;
- [ ] Driver reservation/release uses real DB guard/constraint;
- [ ] each stateful service has owned persistence/migrations/role;
- [ ] Outbox and consumer dedup/ACK semantics match Doc 01;
- [ ] RabbitMQ profile does not overclaim system HA;
- [ ] Ride Rescue is persisted server workflow;
- [ ] Pickup PIN never leaks to generic telemetry/notification;
- [ ] Payment Simulator supports deterministic fault scenarios;
- [ ] observability propagates messaging context but keeps business identity separate;
- [ ] fault/debug endpoints are test/demo-only;
- [ ] P1 technology cannot enter before Core Gate;
- [ ] exact dependency patches are pinned in executable files and compatible with reused implementation;
- [ ] Doc 03 can test every `ARCH-RH-*` that has an observable failure mode;
- [ ] cross-course reuse details remain in Doc 04, not in architecture prose.

> **North star:** the Android client owns the experience; each backend service owns its invariant; the architecture must make failure/recovery **observable, reproducible and boringly safe** rather than merely sophisticated on a diagram.
