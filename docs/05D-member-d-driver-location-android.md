# RIDE-HAILING MOBILE — MEMBER D EXECUTION PLAYBOOK
## Android Platform · Driver Experience · Location FGS · Offer/Trip Execution · FCM/Deep Links · Process Recovery · API 36 · Accessibility · Release

> **Document:** `docs/05D-member-d-driver-location-android.md`  
> **Type:** Individual Execution Playbook / 16-week chronological Mobile delivery guide  
> **Status:** **PROPOSED FREEZE v1.0 — REVIEW CANDIDATE**  
> **Baseline date:** 2026-09-26  
> **Member:** **D**  
> **Primary Mobile role:** Android platform foundation · role-aware app shell · Driver Home · permission UX · Go Online/Offline · foreground location service · Driver Offer · Accept/Reject · Pickup PIN entry · Start/Complete · Driver process recovery · API 36/adaptive/accessibility · APK/release  
> **Secondary/cross-cutting role:** Android module conventions · type-safe navigation · DataStore recovery · map/provider adapters · FCM/deeplink intake · Android instrumentation/device setup · Mobile release automation · platform review for Rider screens  
> **Planning horizon:** 16 weeks  
> **Physical planning envelope:** **~160 focused hours**  
> **Execution mode:** overwhelmingly `MOBILE-ONLY`, consuming the canonical Shared Core produced by A/B/C  
> **Normative hierarchy:** `00 → 01 → 02 → 03 → 04 → 05D`  
> **Execution rule:** this file may refine Android implementation sequence, task granularity, platform knowledge, test/evidence and handoffs. It MUST NOT redefine backend authority, product scope, invariants or shared-core semantics owned by Docs 00–04.

> **Core principle for Member D:**  
> **The Android app owns the experience, not the ride truth. D must make the Driver side feel like a real ride-hailing app while preserving the rule that permission state, foreground service state, notification payload, map marker, local countdown, ViewModel state and DataStore state are never allowed to become substitutes for the authoritative Driver/Trip/Payment state on the server.**

---

# 0. How to use this playbook

This is the most Mobile-specific execution file in the project.

At the start of every week D should be able to answer:

1. Which backend contract is already available from A/B/C?
2. Which UI/platform behavior is D implementing now?
3. What state is local presentation state versus server authority?
4. What Android lifecycle/permission/process failure can happen here?
5. What screen/action is blocked while the outcome is unknown?
6. What test runs on JVM, what test needs Android instrumentation, and what needs a real/emulated OS behavior?
7. What exact evidence lets the leader verify the task without reading all source code?

Each week follows:

```text
objective
→ platform theory / knowledge
→ backend handoff expected
→ issue pack
→ implementation order
→ Android failure/lifecycle cases
→ tests
→ evidence
→ reviewer
→ exit criteria
```

D MUST NOT wait until the backend is “finished.” From W1 onward, Android develops against versioned contracts/fixtures and progressively replaces fixtures with real repositories.

---

# 1. Member D role contract

## 1.1 What D owns

| Area | D owns | D must not silently own |
|---|---|---|
| Android shell | Application/MainActivity, root role navigation, module wiring, theme/design primitives | backend role truth |
| Navigation | typed destinations, graph structure, deep-link routing after auth/refetch | business transition by route |
| Driver UX | Driver Home, Online/Offline, Offer, trip state, PIN entry, Start/Complete | Driver/Trip authority |
| Location platform | permission UX, device location capture, user-visible foreground location session, sample buffering policy | server location freshness/eligibility authority |
| FGS | legal start/stop path, foreground notification, process/lifecycle behavior | “FGS running == Driver AVAILABLE” |
| Local recovery | DataStore recovery IDs/preferences, SavedStateHandle/rememberSaveable for transient UI | local copy of authoritative Trip/Driver state |
| FCM/deeplink | token intake/client registration, notification routing, canonical refetch | FCM payload as truth |
| Map | rendering/provider adapter, camera, markers, polyline if available | assignment decision |
| Error UX | permission/network/conflict/UNKNOWN/recovery states | retrying a new business operation blindly |
| Android testing | ViewModel/JVM, Compose semantics, instrumentation, process-recreation flows, API 36 checks | proving server OCC with UI tests |
| Accessibility | semantics, labels, touch targets, TalkBack pass | claiming certification from one test |
| Performance | P1 Macrobenchmark/Baseline Profile for critical user journeys | optimizing before Core Gate |
| Release | build variants, demo APK, device setup, release smoke | changing backend release semantics |

## 1.2 D's critical architecture invariants

D is primary owner/reviewer for:

```text
ARCH-RH-001  domain remains Android/platform independent
ARCH-RH-002  presentation does not depend on concrete data internals
ARCH-RH-003  reducers/state transitions are pure where reducer is used
ARCH-RH-004  Android has no DB/broker/Redis authority path
ARCH-RH-005  map/FCM/deeplink/realtime are signals/projections
ARCH-RH-006  process recovery = stable IDs + authoritative refetch
ARCH-RH-007  Driver location only under explicit online/active policy + legal platform state
ARCH-RH-014  notification failure cannot roll back business state
ARCH-RH-015  Ride Rescue is server-orchestrated
ARCH-RH-016  Pickup PIN verification is server-side/current-assignment-bound
```

D must actively respect:

```text
RHI-019 Android/local/signal state cannot set authority
RHI-020 process recreation must converge to same logical Trip
RHI-021 local countdown cannot expire server offer
RHI-022 StartTrip server guards remain final
RHI-024 notification failure cannot mutate business state
RHI-028 old Driver after Rescue cannot advance Trip
RHI-030 stale/revoked challenge cannot StartTrip
```

## 1.3 D's liveness responsibility

D helps prove:

```text
RHL-005 app restart + valid auth eventually converges to current active Trip/Driver state
RHL-006 missed notification/realtime still converges through canonical refetch/poll
```

## 1.4 D's defense anchor

D should be able to state:

> “The device may lose process memory, notification delivery, network connectivity, permission access or foreground eligibility. We preserve only enough local identity/UI state to recover, then the server decides the current Driver and Trip state. Continuous Driver location uses an Android-compliant user-visible location foreground service started from a legal visible path.”

---

# 2. Android mental models D must master

## 2.1 UI state is not business state

Local:

```text
isLoading
permissionDenied
sheetExpanded
mapCamera
textFieldPin
countdownDisplay
```

may be Android-owned.

Server-owned:

```text
Driver AVAILABLE
Driver RESERVED
Trip DRIVER_ACCEPTED
PickupChallenge VERIFIED
Trip IN_PROGRESS
Trip COMPLETED
Payment CAPTURED
```

must be rendered from canonical backend state.

Bad:

```text
onAcceptClick:
    uiState = OnTrip
```

Correct:

```text
onAcceptClick
→ send command
→ receive/refetch canonical snapshot
→ map snapshot to UiState
```

## 2.2 UDF and ViewModel

Project Android pattern:

```text
User Action
   ↓
ViewModel
   ↓
UseCase/Repository
   ↓
Backend/platform
   ↓
canonical result
   ↓
UiState: StateFlow
   ↓
Compose
```

Use a reducer only where state transition complexity benefits from it.

Do not create ceremony for a simple detail screen.

## 2.3 Configuration change vs process death

These are different failures.

ViewModel:

```text
survives ordinary configuration change
```

but:

```text
does NOT survive system-initiated process death
```

Saved state can preserve small UI restoration data.

Persistent storage can survive process death/restart.

For this project:

```text
DataStore/SavedState
→ recovery identity / transient input

backend
→ business truth
```

Android guidance explicitly distinguishes ViewModel, saved state and persistent storage in this way.

## 2.4 Android 16 / API 36 baseline

Target behavior relevant to D:

- edge-to-edge cannot be relied on as opt-out when targeting/running API 36;
- predictive-back system behavior is enabled by default for API 36-targeting apps on Android 16;
- large screens (`sw600dp+`) increasingly ignore fixed orientation/resizability/aspect-ratio assumptions;
- app must tolerate window resize/configuration changes without corrupting state.

Therefore:

```text
“phone portrait only” is not a valid architecture assumption
```

even if the final demo primarily uses phones.

## 2.5 Location foreground service is a platform contract

For a location foreground service:

```text
android:foregroundServiceType="location"
FOREGROUND_SERVICE_LOCATION
location runtime permission
location services enabled
```

are relevant prerequisites.

Modern Android also restricts starting foreground services from the background. Location uses a while-in-use permission, so the safest baseline flow is:

```text
visible Driver screen
→ user taps Go Online
→ permission/prerequisite checks
→ backend GoOnline
→ start location FGS while app is legally visible
→ begin updates
```

Do not design:

```text
silent background receiver
→ start location FGS
```

as the baseline.

## 2.6 `ACCESS_BACKGROUND_LOCATION` is not “required because ride-hailing”

Do not request background location by default.

The project baseline should first use:

```text
user-visible foreground location session
```

If later the team discovers a concrete committed requirement that cannot be met without background location permission, that is a reviewed architecture/product change.

Minimize permission surface.

## 2.7 Approximate vs precise location

Android lets users grant approximate location even if the app asks for precise.

D must model this explicitly:

```text
NoPermission
ApproximateOnly
PreciseGranted
LocationServicesOff
```

Do not silently treat approximate as precise.

The product/backend contract must decide whether Driver Go Online:

```text
requires precise
or
allows degraded approximate behavior
```

Until frozen, D exposes the state and does not invent authority policy.

## 2.8 Foreground service state is not Driver state

Possible:

```text
FGS running
backend Driver RESERVED
```

Possible:

```text
backend Driver AVAILABLE
FGS failed/stopped unexpectedly
```

Therefore represent separately:

```text
AuthoritativeDriverState
PlatformTrackingState
```

Example:

```text
DriverState = AVAILABLE
TrackingState = RECOVERY_REQUIRED
```

This is more honest than one `isOnline=true`.

## 2.9 Notification is a routing hint

FCM payload:

```text
eventType
resourceType
resourceId
```

Then:

```text
open app
→ authenticate
→ authorize
→ fetch canonical resource
```

Do not navigate directly into a state-changing action from a notification.

Firebase documents different foreground/background message paths; background notification messages may be placed in the system tray rather than delivered through the same foreground callback path.

## 2.10 Type-safe navigation carries IDs, not aggregates

Use serializable route objects/classes.

Good:

```text
DriverOfferRoute(tripId)
DriverTripRoute(tripId)
```

Bad:

```text
DriverTripRoute(serialized mutable Trip object)
```

Android's Navigation Compose type-safe APIs support serializable route types and typed argument reconstruction.

## 2.11 Map marker is not Driver authority

A marker may be:

- delayed;
- interpolated;
- stale;
- derived from an old sample.

UI must communicate assignment from Trip snapshot, not from marker presence.

## 2.12 Accessibility is engineering, not final-week decoration

Compose semantics are used by both accessibility services and UI tests.

Core screen design should include from the beginning:

- readable labels;
- semantic roles;
- non-color status;
- adequate touch targets;
- logical traversal;
- map-independent status text.

Android's Compose accessibility testing can automatically flag classes of issues, but final representative flows still require manual TalkBack/assistive-technology checks.

---

# 3. D's Android implementation conventions

## 3.1 Module graph

Frozen baseline:

```text
:app
:presentation
:domain
:data
```

Allowed:

```text
:presentation → :domain
:data         → :domain
:app          → :presentation + :data + :domain
```

Forbidden:

```text
:domain → android.*
:presentation → Retrofit implementation internals
```

## 3.2 Feature package baseline

```text
presentation/
├─ auth/
├─ rider/
├─ driver/
│  ├─ home/
│  ├─ online/
│  ├─ offer/
│  └─ trip/
├─ pickup/
├─ activity/
├─ designsystem/
└─ platform/
```

## 3.3 Screen package convention

For stateful screens:

```text
FeatureRoute.kt
FeatureScreen.kt
FeatureViewModel.kt
FeatureUiState.kt
FeatureUiAction.kt
FeatureUiMapper.kt
components/
```

Not every tiny component gets a ViewModel.

## 3.4 Platform ports

Domain-facing abstractions should prevent vendor leakage.

Conceptual:

```kotlin
interface DriverLocationSource {
    fun updates(config: LocationCaptureConfig): Flow<LocationSample>
}

interface NotificationTokenRepository {
    suspend fun currentToken(): String?
}

interface RecoveryRepository {
    val activeTripId: Flow<String?>
    suspend fun markActiveTrip(id: String)
    suspend fun clearActiveTrip(id: String)
}
```

Map/geocoder provider types should not enter `:domain`.

## 3.5 Error model

UI branches on canonical application/domain error:

```text
Validation
Auth
Permission
Conflict
Transient
UnknownOutcome
NetworkUnavailable
Terminal
```

and server `RetryDirective`.

Do not parse exception strings.

## 3.6 Action serialization

For same resource:

```text
Accept
Reject
Start
Complete
VerifyPin
GoOffline
```

must not be allowed to execute concurrently because of duplicate taps.

Use:

- in-flight state;
- Mutex;
- actor/channel;
- reducer gate.

This is UX protection only. Server idempotency remains final.

## 3.7 D's evidence folders

```text
evidence/member-d/
├─ w02-app-foundation/
├─ w04-permission-location/
├─ w06-two-device/
├─ w07-offer/
├─ w08-fcm/
├─ w09-process-recovery/
├─ w11-rescue/
├─ w12-pin/
├─ w13-api36/
├─ w14-accessibility/
├─ w15-performance-release/
└─ final/
```

---

# 4. Capacity map

| Week | Planned physical hours | Main focus |
|---:|---:|---|
| W1 | 8 | Android bootstrap |
| W2 | 9 | modules/navigation/design system |
| W3 | 9 | networking/auth/repositories |
| W4 | 10 | Driver permission/location/FGS skeleton |
| W5 | 10 | Rider/Driver real integration |
| W6 | 11 | Offer/Accept + M0 |
| W7 | 10 | Offer lifecycle + map/live state |
| W8 | 10 | FCM/deeplink + Progressive UX |
| W9 | 9 | process recovery + Activity/receipt shell |
| W10 | 10 | Start/Complete + closure integration |
| W11 | 11 | Ride Rescue UX |
| W12 | 11 | Pickup PIN + security/platform tests |
| W13 | 11 | process death + API 36 platform suite |
| W14 | 10 | accessibility/adaptive/hardening |
| W15 | 10 | performance/release/report |
| W16 | 11 | APK/demo/defense |
| **Total** | **160 h** | Mobile-specific physical effort |

---

# 5. Week 1 — Bootstrap Android and freeze platform conventions
**Planned: 8 h**  
**Mode: MOBILE-ONLY**

## 5.1 Objective

Create an Android project that can grow for 16 weeks without architectural churn.

## 5.2 Required learning

Read project:

```text
00:
Rider/Driver flows
P0/P1/P2
Mobile contribution thesis

01:
mobile trust boundary
process recovery
RetryDirective
RHI-019/020/021/022/024

02:
four modules
UDF
navigation
location FGS
DataStore
FCM
API36

03:
MOB tests
accessibility
process-death evidence

04:
D role
weekly dependency
handoff model
```

Read authoritative Android sources:

- Android app architecture/UI layer;
- type-safe Navigation Compose;
- Android 16 target changes;
- FGS location type/restrictions.

## 5.3 Issue pack

### D-W01-01 Create Android project baseline · 1 h

Freeze:

```text
package/application ID convention
minSdk
targetSdk 36
compileSdk compatible current baseline
Kotlin/Compose
version catalog
```

Exact dependency patches remain executable source.

### D-W01-02 Create four Gradle modules · 1 h

```text
:app
:presentation
:domain
:data
```

Verify forbidden dependencies.

### D-W01-03 Create app composition root · 1 h

Include:

- Application;
- MainActivity;
- root theme;
- dependency wiring.

### D-W01-04 Create design-system primitives · 1 h

Minimum:

```text
AppScaffold
PrimaryButton
Loading/Empty/Error state
StatusChip/label
spacing/typography tokens
```

Do not spend week on branding.

### D-W01-05 Create root navigation skeleton · 1 h

Graphs:

```text
AuthGraph
RiderGraph
DriverGraph
```

No local role toggle that bypasses backend role.

### D-W01-06 Add CI Android build/lint/unit smoke · 0.75 h

### D-W01-07 Add emulator/device matrix note · 0.5 h

Plan:

- API 36 phone;
- one lower supported API;
- one resizable/large-screen emulator later.

### D-W01-08 Create D GitHub/evidence view · 0.5 h

### D-W01-09 Platform convention review with A/B/C · 0.75 h

Agree:

```text
route IDs only
UiState pattern
error mapping
repository boundaries
fixture strategy
```

## 5.4 Exit

GREEN:

```text
./gradlew build
Android app launches
three root graphs compile
no backend dependency required for boot
```

RED:

- domain module imports Android platform;
- navigation passes mutable Trip/Driver objects.

---

# 6. Week 2 — Type-safe navigation, state conventions and design-system shell
**Planned: 9 h**

## 6.1 Objective

Freeze how screens navigate and render state before many screens exist.

## 6.2 Theory

Type-safe Navigation Compose supports serializable route classes/objects.

Use:

```kotlin
@Serializable data object DriverHomeRoute
@Serializable data class DriverOfferRoute(val tripId: String)
```

Routes should carry stable resource IDs.

The destination then loads current data through its ViewModel/repository.

## 6.3 Issue pack

### D-W02-01 Add Kotlin serialization/type-safe routes · 1 h

Destinations:

```text
Login
RiderHome
RiderBooking
RiderTrip(tripId)
DriverHome
DriverOffer(tripId)
DriverTrip(tripId)
TripDetail(tripId)
```

### D-W02-02 Implement root role resolution · 1 h

Flow:

```text
session
→ authoritative profile/role
→ graph
```

### D-W02-03 Define `ScreenUiState` conventions · 0.75 h

Don't force one giant base class.

Agree patterns:

```text
initial/loading/content/recovering/error
```

### D-W02-04 Define `UiAction`/side-effect conventions · 0.75 h

Navigation/snackbar can be one-off effects.

Business state remains stable UiState.

### D-W02-05 Add lifecycle-aware Flow collection · 0.5 h

### D-W02-06 Build common loading/error/unknown components · 0.75 h

Distinct copy/state for:

```text
failed
offline
checking status
conflict/refresh
```

### D-W02-07 Build auth screens shell · 1 h

### D-W02-08 Add Compose semantics/test-tag policy · 0.75 h

Prefer semantic/text selectors; use testTag only where needed.

### D-W02-09 Add basic Compose UI test harness · 0.75 h

### D-W02-10 Review API 36 edge-to-edge shell · 1 h

Set up correct inset handling now.

### D-W02-11 Screenshot/evidence baseline · 0.75 h

## 6.4 Exit

No feature uses stringly-typed route with mutable serialized aggregate.

---

# 7. Week 3 — Networking, auth/session and repository boundary
**Planned: 9 h**

## 7.1 Objective

Create Android data boundary that can replace fixtures with real backend incrementally.

## 7.2 Issue pack

### D-W03-01 Configure HTTP client/environment · 1 h

Responsibilities:

```text
base URL
JSON
auth header
correlation ID
timeouts
debug logging with redaction
```

### D-W03-02 Implement canonical error-envelope mapper · 1 h

Map:

```text
code
retryDirective
resourceId
correlationId
```

to domain `AppError`.

### D-W03-03 Implement auth repository/session storage · 1 h

Use maintained secure/platform-backed approach appropriate to chosen auth.

Do not store password.

### D-W03-04 Implement profile/role fetch · 0.75 h

### D-W03-05 Implement fixture-backed repository interfaces · 1 h

Use final-shaped fixtures from A/B/C.

Avoid fixture-only methods not present in real contract.

### D-W03-06 Implement real/fixture build wiring · 0.75 h

Debug can support deterministic fixture adapter.

Release uses real repository.

### D-W03-07 Implement DataStore recovery/preferences baseline · 0.75 h

Store only:

```text
activeTripId
lastRole
safe UI preference
FCM registration metadata
```

### D-W03-08 Auth/session ViewModel tests · 0.75 h

### D-W03-09 Network error/retry directive tests · 0.75 h

### D-W03-10 Cross-team contract smoke with A/B/C · 0.75 h

### D-W03-M01 Create Rider/Driver Home real shell · 0.5 h

## 7.3 Exit

Android can authenticate and route by backend role.

---

# 8. Week 4 — Driver permission UX and foreground-location service skeleton
**Planned: 10 h**

## 8.1 Objective

Build Android-compliant Driver Online/location platform layer before full Matching integration.

## 8.2 Required platform facts

For location FGS:

```text
foregroundServiceType=location
FOREGROUND_SERVICE_LOCATION
runtime coarse/fine location permission
location services enabled
```

Modern Android restricts background FGS start, especially for while-in-use permissions such as location. Baseline starts from a visible Driver screen.

## 8.3 Issue pack

### D-W04-01 Model `DriverPlatformState` · 1 h

Separate:

```text
PermissionState
LocationServiceState
TrackingState
```

Tracking states:

```text
Stopped
Starting
Running
Stopping
RecoveryRequired
Error
```

### D-W04-02 Implement permission coordinator · 1 h

Cases:

```text
not asked
denied
denied permanently/settings
approximate only
precise
```

### D-W04-03 Implement location-services check · 0.5 h

### D-W04-04 Implement `DriverLocationSource` adapter · 1 h

Output:

```text
lat/lon
capturedAt
accuracy
session ID
sequence
```

### D-W04-05 Implement foreground service class/manifest · 1.5 h

Include:

- service type;
- required permissions;
- foreground notification;
- start/stop intent API.

### D-W04-06 Implement legal FGS start coordinator · 1 h

Start only after visible-screen user action/prerequisites in baseline.

### D-W04-07 Implement stop path · 0.5 h

Go Offline/terminal app policy.

### D-W04-08 Build Driver Home/Online UI · 1 h

Show separately:

```text
backend Driver status
tracking status
permission status
```

### D-W04-09 Pair with B on GoOnline/location contract · 0.75 h

### D-W04-10 Platform tests/manual matrix · 0.75 h

Cases:

- permission denied;
- service disabled;
- granted;
- start/stop.

## 8.4 Do not

- request background location “just in case”;
- start FGS from arbitrary background receiver;
- equate FGS with backend AVAILABLE;
- write backend Driver status locally because sample send succeeded.

## 8.5 Exit

Driver can legally start/stop a visible location session from the app shell.

---

# 9. Week 5 — Real Driver Online/location + Rider booking integration support
**Planned: 10 h**

## 9.1 Objective

Replace platform skeleton with real backend integration and contribute to the first real two-sided vertical.

## 9.2 Issue pack

### D-W05-01 Integrate `GoOnline` command · 1 h

Flow:

```text
visible screen
→ prerequisites
→ GoOnline backend
→ canonical Driver state
→ FGS start
```

If team chooses FGS-start before backend command for implementation safety, freeze exact sequencing with B and define compensation. Do not leave ambiguous.

### D-W05-02 Integrate location upload · 1.25 h

Use B's location contract.

### D-W05-03 Add bounded sample buffering/conflation · 1 h

Avoid:

- every sensor callback → HTTP;
- infinite offline queue.

### D-W05-04 Implement location send failure state · 0.75 h

Do not change authoritative Driver state locally.

### D-W05-05 Integrate GoOffline · 1 h

Backend result + stop tracking according to policy.

### D-W05-06 Driver canonical state refetch · 0.75 h

### D-W05-07 Add Driver state ViewModel tests · 1 h

### D-W05-08 Add foreground-service notification actions if minimal/needed · 0.5 h

No unsafe direct business mutation.

### D-W05-09 Pair with A Rider booking UI/platform review · 0.75 h

A owns Rider business vertical; D ensures shared Compose/navigation conventions.

### D-W05-10 Two-device connectivity smoke · 1 h

Rider emulator/device + Driver device see same backend.

### D-W05-11 Evidence · 1 h

## 9.3 Exit

Real online Driver produces location that B can discover.

---

# 10. Week 6 — Driver Offer/Accept + M0 two-device ride
**Planned: 11 h**

## 10.1 Objective

Reach the first recognizable ride-hailing journey on real devices and real backend.

## 10.2 Issue pack

### D-W06-01 Implement Driver offer repository/query · 0.75 h

Offer screen fetches canonical current offer.

### D-W06-02 Build `DriverOfferUiState` · 0.75 h

States:

```text
Loading
OfferReady
Accepting
Rejecting
Expired/Conflict
NoCurrentOffer
Refreshing
Error
```

### D-W06-03 Build Offer screen · 1.25 h

Display:

- Rider-safe pickup/dropoff;
- fare/summary allowed by contract;
- server expiry display;
- Accept/Reject.

### D-W06-04 Implement server-authoritative countdown display · 0.75 h

Local timer may show time remaining.

At zero:

```text
refetch
```

not:

```text
locally release/reject
```

### D-W06-05 Implement Accept action serialization · 0.75 h

Prevent double taps locally.

### D-W06-06 Implement Reject action · 0.5 h

### D-W06-07 Handle stale/expired offer conflict · 0.75 h

Refetch canonical state.

### D-W06-08 Build Driver assigned/trip shell · 1 h

### D-W06-09 Integrate Start/Complete UI placeholders against canonical states · 0.75 h

No final PIN bypass.

### D-W06-10 M0 two-device rehearsal with A/B/C · 2 h

Path:

```text
Rider create
→ Driver online
→ Matching/reserve
→ offer
→ accept
→ readiness
→ start
→ complete
```

### D-W06-11 Fix integration blockers/evidence · 1.5 h

## 10.3 Exit M0-base

Reviewer sees two devices interact with one real canonical backend.

---

# 11. Week 7 — Offer lifecycle, live map and stale-state UX
**Planned: 10 h**

## 11.1 Objective

Make Driver/Rider live experience robust to stale offer/map/local timing without expanding backend scope.

## 11.2 Issue pack

### D-W07-01 Integrate map provider rendering adapter · 1 h

Provider SDK stays out of domain.

### D-W07-02 Render pickup/dropoff + assigned Driver marker · 1 h

Assignment display only after canonical Trip state.

### D-W07-03 Add map camera/state preservation · 0.5 h

Use transient/saved UI state appropriately.

### D-W07-04 Implement Driver live-trip status panel · 1 h

### D-W07-05 Handle app foreground refresh · 0.75 h

On resume/important navigation:

```text
refetch Driver/Trip
```

according to bounded policy.

### D-W07-06 Implement stale offer action flow · 0.75 h

Server conflict:

```text
show brief explanation
→ refresh
→ leave obsolete screen
```

### D-W07-07 Implement network-offline presentation · 0.75 h

If a side-effect may have left device:

```text
checking status
```

not:

```text
definite failure
```

### D-W07-08 Pair with A on Rider assigned/live screen · 0.75 h

### D-W07-09 Pair with B on marker/location semantics · 0.75 h

### D-W07-10 Compose semantics tests · 1 h

Status must be understandable without map/color.

### D-W07-11 Device regression/evidence · 0.75 h

## 11.3 Exit

Stale map/offer cannot mislead the app into a business transition.

---

# 12. Week 8 — FCM/deeplink client + Progressive Matching UI integration
**Planned: 10 h**

## 12.1 Objective

Add responsive signals while preserving canonical refetch, and integrate B's S0/S1/S2 Mobile semantics.

## 12.2 FCM facts

Firebase foreground/background behavior differs.

Background notification messages may be placed in system tray.

Therefore the destination must work from:

```text
cold launch
background
foreground
stale notification
duplicate notification
```

## 12.3 Issue pack

### D-W08-01 Implement `FirebaseMessagingService` intake · 1 h

Handle:

- token refresh;
- data/signal receipt.

Do not perform long business workflow in callback.

### D-W08-02 Register token with backend · 0.75 h

C owns backend storage/send contract.

### D-W08-03 Parse minimum notification routing payload · 0.5 h

Only:

```text
eventType
resourceType
resourceId
notificationId?
```

### D-W08-04 Implement notification channel/UI · 0.5 h

### D-W08-05 Implement deep-link/router entry · 1 h

Flow:

```text
route hint
→ auth/session restore
→ authorize/fetch resource
→ map current state to destination
```

### D-W08-06 Duplicate/stale signal test · 0.75 h

Same canonical final state.

### D-W08-07 Missed notification recovery test · 0.75 h

Manual/foreground refresh converges.

### D-W08-08 Integrate Rider Progressive Matching stage UI with A/B · 1 h

D owns platform/Compose convention; A/B own product/domain mapping.

### D-W08-09 Driver offer notification→refetch · 1 h

### D-W08-10 Background/system-tray tap test · 1 h

### D-W08-11 FCM privacy payload check with C · 0.5 h

No PIN/business secret.

### D-W08-12 M1 rehearsal/evidence · 1.25 h

## 12.4 Exit

FCM improves latency only; disabling it does not break correctness.

---

# 13. Week 9 — Process recovery foundation + Activity/receipt shell
**Planned: 9 h**  
**Protected shared-backend Outbox week**

## 13.1 Objective

Use D's independent Mobile capacity to strengthen lifecycle/recovery while A/B/C focus on Outbox.

## 13.2 Theory

Android guidance:

```text
ViewModel
→ configuration continuity

saved state
→ small transient UI restoration through process recreation

persistent storage/network
→ longer-lived application data
```

For this app:

```text
DataStore activeTripId
+ backend GET
```

is the recovery model.

## 13.3 Issue pack

### D-W09-01 Implement `RecoveryRepository` · 0.75 h

DataStore:

```text
activeTripId
lastRole
```

### D-W09-02 Implement startup recovery coordinator · 1 h

```text
session
→ role
→ recovery ID
→ refetch
→ route
```

### D-W09-03 Implement Driver recovery query flow · 1 h

Fetch:

```text
Driver state
current offer/assigned Trip if applicable
```

### D-W09-04 Implement stale marker handling · 0.75 h

If no authorized active Trip:

```text
clear marker safely
```

### D-W09-05 Implement account-switch boundary · 0.5 h

Stored Trip ID is not authorization.

### D-W09-06 Build Activity/history shell · 1 h

A owns business projection fields.

### D-W09-07 Build receipt/payment display shell · 0.75 h

C/A provide contract.

### D-W09-08 Activity recreation/window-resize tests · 0.75 h

Distinct from process death.

### D-W09-09 Process-kill manual/instrumentation harness draft · 1 h

### D-W09-10 Recovery ViewModel/JVM tests · 0.75 h

### D-W09-11 Evidence · 0.75 h

## 13.4 Exit

App can restore active-resource identity instead of starting a duplicate ride.

---

# 14. Week 10 — Ready/Start/Complete and closure integration
**Planned: 10 h**

## 14.1 Objective

Complete Driver execution path against A/C's durable Saga/Payment lifecycle.

## 14.2 Issue pack

### D-W10-01 Implement canonical `READY_TO_START` Driver state · 0.75 h

### D-W10-02 Build Pickup Verification placeholder state contract · 0.5 h

UI not yet authoritative until W12 challenge integration.

### D-W10-03 Implement Start action flow · 1 h

Button state may guide UX.

Backend guard remains final.

### D-W10-04 Handle Start duplicate/conflict · 0.75 h

### D-W10-05 Implement `IN_PROGRESS` Driver UI · 1 h

### D-W10-06 Implement Complete action · 0.75 h

### D-W10-07 Handle Complete duplicate/refetch · 0.5 h

### D-W10-08 Integrate Payment/receipt state · 0.75 h

If capture pending after ride:

```text
Trip complete
Payment pending/review
```

### D-W10-09 Ensure tracking lifecycle during RESERVED/ON_TRIP · 1 h

Coordinate with B.

### D-W10-10 Ensure terminal/offline tracking policy · 0.75 h

Do not silently keep tracking forever.

### D-W10-11 Full base ride two-device regression · 1.5 h

> **Evidence note (2026-10-28, `DEC-W10-ANDROID-EVIDENCE`).**
> `TWO_DEVICE_EXECUTED: NO`. The former
> `TwoDeviceRideLifecycleRegressionTest` is a single-JVM, in-memory Rider/Driver
> ViewModel convergence test, renamed to
> `RiderDriverViewModelLifecycleConvergenceTest` without changing its
> assertions. It is not two-device evidence. This task remains `NOT_RUN` and
> requires two independent Android runtimes with real authenticated backend
> communication.

### D-W10-12 Evidence/review · 0.75 h

## 14.3 Exit G1-Mobile

Android closes the base ride lifecycle against durable shared core.

---

# 15. Week 11 — Ride Rescue Driver/Rider UX
**Planned: 11 h**

## 15.1 Objective

Expose the signature Ride Rescue workflow without implementing rematching locally.

## 15.2 Theory

D sends:

```text
ReportUnableToPickup
```

then renders backend states.

D does **not**:

```text
clear Driver
pick new Driver
increment round
create new Trip
```

locally.

## 15.3 Issue pack

### D-W11-01 Add “Unable to pick up” Driver action · 0.75 h

Only current eligible pre-start state.

### D-W11-02 Add confirmation/anti-double-tap · 0.5 h

### D-W11-03 Integrate Rescue command · 0.75 h

### D-W11-04 Build Driver superseded/recovery state · 1 h

After successful command/current snapshot:

- Driver A no longer acts as current assignment;
- screen exits/refreshes appropriately.

### D-W11-05 Build Rider `RECOVERING` presentation support with A · 1 h

Text:

```text
same ride
searching replacement
```

not a new booking.

### D-W11-06 Clear old local pickup context · 0.5 h

No cached old PIN/challenge validity.

### D-W11-07 Handle Rescue UNKNOWN/rechecking UX · 0.75 h

Do not present replacement before server does.

### D-W11-08 Handle stale old Driver notification/action · 0.75 h

Conflict→refetch→obsolete UI removed.

### D-W11-09 Process recreation during RECOVERING · 1 h

Same `tripId`.

### D-W11-10 Two-device Rescue E2E · 1.5 h

```text
Driver A accepted
→ unable
→ Rider Recovering
→ Driver B offer
→ same Trip
```

### D-W11-11 Compose tests · 0.75 h

### D-W11-12 Evidence/video/screenshots + canonical state proof · 0.75 h

## 15.4 Exit

D can show Rescue without any local assignment shortcut.

---

# 16. Week 12 — Pickup PIN entry, Start guard and trust/privacy
**Planned: 11 h**

## 16.1 Objective

Complete pickup verification on Android while preserving server-side challenge authority.

## 16.2 Issue pack

### D-W12-01 Build Rider PIN display component with A · 0.75 h

A owns Rider vertical/business state; D ensures platform/accessibility pattern.

### D-W12-02 Build Driver PIN input screen · 1.25 h

Requirements:

- numeric input policy;
- clear error;
- keyboard/inset safe;
- accessible label;
- do not log value.

### D-W12-03 Integrate `VerifyPickupPin` · 1 h

Send:

```text
tripId
pickupChallengeId
pin
```

actor derived server-side.

### D-W12-04 Model verification states · 0.75 h

```text
Editing
Submitting
Verified
Wrong
Expired
Revoked/Superseded
Refreshing
```

### D-W12-05 Handle duplicate verified response · 0.5 h

Canonical success.

### D-W12-06 Ensure Start enabled only from canonical verified snapshot · 0.75 h

UI guard is not final server guard.

### D-W12-07 Rescue old-PIN UI invalidation · 0.75 h

### D-W12-08 PIN process-recreation behavior · 0.75 h

Do not persist clear PIN.

Refetch challenge state.

### D-W12-09 Logcat/privacy test with C · 0.75 h

Search:

- clear PIN;
- token;
- unnecessary precise coordinates.

### D-W12-10 Keyboard/edge-to-edge test · 0.5 h

Verify button stays reachable.

### D-W12-11 Wrong/expired/replay E2E support · 1 h

### D-W12-12 Compose semantics/accessibility test · 0.75 h

### D-W12-13 Evidence · 0.5 h

## 16.3 Exit

`RHI-029/030` Android side behaves correctly and does not leak secret.

---

# 17. Week 13 — Process-death proof + API 36 platform suite
**Planned: 11 h**

## 17.1 Objective

Prove the app is genuinely Mobile-lifecycle robust, not merely backend-correct.

## 17.2 Process death cases

Separate:

```text
configuration recreation
```

from:

```text
actual process destruction/relaunch
```

ViewModel surviving rotation is not process-death evidence.

## 17.3 Issue pack

### D-W13-01 Finalize repeatable process-death harness/runbook · 1 h

Must record:

- backend pre-state;
- recovery marker;
- process kill method;
- relaunch;
- canonical state.

### D-W13-02 Rider MATCHING process-death test · 0.75 h

With A.

### D-W13-03 Rider RECOVERING process-death test · 0.75 h

Signature.

### D-W13-04 Driver AVAILABLE process-death test · 1 h

Key nuance:

- backend may still be AVAILABLE;
- tracking FGS/process may require legal recovery;
- UI must not falsely claim active tracking if not running.

### D-W13-05 Driver OFFER/ACCEPTED process-death test · 0.75 h

No duplicate Accept.

### D-W13-06 Driver READY_TO_START process-death test · 0.75 h

Refetch PIN verification state.

### D-W13-07 Driver IN_PROGRESS process-death test · 1 h

No duplicate Start.

### D-W13-08 API 36 predictive-back test · 0.75 h

Back navigation must not send Cancel/Reject/Complete.

### D-W13-09 API 36 edge-to-edge audit · 0.75 h

### D-W13-10 Large/resizable-window state audit · 0.75 h

No duplicate business command during resize.

### D-W13-11 FGS background-start restriction/recovery test · 0.75 h

If process restarts/background condition cannot legally start location FGS:

```text
TrackingRecoveryRequired
```

then user-visible path.

### D-W13-12 Evidence package · 1 h

## 17.4 Android 16 facts used

For target API 36:

- edge-to-edge opt-out is disabled on Android 16;
- predictive-back animations are enabled by default, and legacy back dispatch assumptions change;
- large-screen orientation/resizability restrictions are ignored in more cases.

These are release requirements, not optional polish.

## 17.5 Exit

`RHI-020/RHL-005` Driver and Rider Mobile evidence green.

---

# 18. Week 14 — Accessibility, adaptive layout and platform hardening
**Planned: 10 h**

## 18.1 Objective

Stabilize Mobile quality without adding product scope.

## 18.2 Issue pack

### D-W14-01 Add/enable automated Compose accessibility checks · 1 h

Core screens:

```text
Login
Rider Booking
Rider Matching
Driver Home
Driver Offer
PIN
Driver Trip
Trip Detail
```

Android's Compose tooling can run automated accessibility checks for issues including missing labels, small targets, contrast and traversal concerns.

### D-W14-02 Audit semantics tree · 0.75 h

Use semantic text/roles appropriately.

### D-W14-03 Manual TalkBack Rider flow · 1 h

With A.

### D-W14-04 Manual TalkBack Driver flow · 1 h

### D-W14-05 Touch-target review · 0.5 h

Interactive targets follow platform/Material accessibility baseline; Android guidance commonly uses at least 48dp minimum touch-target sizing.

### D-W14-06 Non-color status audit · 0.5 h

Never rely on green/red alone.

### D-W14-07 Compact phone layout audit · 0.75 h

### D-W14-08 ≥600dp/resizable layout audit · 1 h

At minimum critical controls remain reachable.

### D-W14-09 Window resize/rotation regression · 0.75 h

### D-W14-10 Permission matrix rerun · 0.75 h

### D-W14-11 FGS tracking lifecycle rerun · 0.75 h

### D-W14-12 Full Driver regression · 1 h

### D-W14-13 Record issues/evidence · 0.75 h

## 18.3 Adaptive scope boundary

P0 does not require a premium tablet-specific UX.

Required:

- no broken state;
- no unreachable critical action;
- understandable layout;
- state survives resizing.

## 18.4 Exit

No known S0/S1 Android defect.

---

# 19. Week 15 — Performance, release candidate and report evidence
**Planned: 10 h**

## 19.1 Objective

Only after Core Gate, measure critical Android user journeys and prepare release artifacts.

## 19.2 Performance theory

Macrobenchmark measures end-user interactions such as startup and complex UI interactions from outside the app process.

Baseline Profiles precompile code paths for critical user journeys and should be **measured**, not assumed.

Android recommends generating profiles from critical user journeys and benchmarking the result, preferably using a physical device for final evidence.

## 19.3 Issue pack

### D-W15-01 Create Macrobenchmark module · 1 h

If not already added.

### D-W15-02 Define CUJ-1: cold launch → role Home · 0.75 h

Metric:

```text
StartupTimingMetric
TTID/TTFD where applicable
```

### D-W15-03 Define CUJ-2: Rider Home → Booking → Matching · 0.75 h

### D-W15-04 Define CUJ-3: Driver notification/open → Offer · 0.75 h

### D-W15-05 Add FrameTimingMetric to one representative interaction · 0.5 h

Only if useful.

### D-W15-06 Run baseline measurements · 0.75 h

Record device/build/iterations.

### D-W15-07 Generate Baseline Profile · 1 h

Critical journeys only.

### D-W15-08 Measure profile vs no-profile · 1 h

Do not promise a percentage.

### D-W15-09 Build release/demo APK · 0.75 h

### D-W15-10 Release-profile security/debug audit · 0.5 h

No:

- fault activation;
- verbose secrets;
- fake backend;
- debug-only role bypass.

### D-W15-11 Clean install smoke on final devices · 0.75 h

### D-W15-12 Write Android architecture/platform report section · 1 h

Include:

- UDF/module boundary;
- location FGS;
- process death;
- API36;
- notification signal/refetch;
- accessibility.

### D-W15-13 Evidence manifest contribution · 0.5 h

## 19.4 If performance is cut

If schedule is red:

```text
release correctness
> process recovery
> accessibility/API36
> Macrobenchmark/Baseline Profile
```

Performance is P1 relative to P0 correctness.

---

# 20. Week 16 — Final APK, two-device demo and Mobile defense
**Planned: 11 h**

## 20.1 Objective

D owns final Mobile operability and can defend Android-specific complexity independently.

## 20.2 Issue pack

### D-W16-01 Final clean install on Rider device/emulator · 0.5 h

### D-W16-02 Final clean install on Driver device/emulator · 0.5 h

### D-W16-03 Run full two-device signature flow · 1.5 h

```text
Driver online/location
→ Rider create
→ Progressive Matching
→ Offer
→ Accept
→ Rescue
→ replacement
→ PIN
→ Start
→ Complete
→ Activity
```

### D-W16-04 Run Rider process-death proof · 0.75 h

### D-W16-05 Run Driver process-death/FGS recovery proof · 1 h

### D-W16-06 Run stale notification/deeplink proof · 0.5 h

### D-W16-07 Run permission/FGS smoke · 0.75 h

### D-W16-08 Rehearse Android architecture explanation · 1 h

### D-W16-09 Rehearse API36/platform explanation · 0.75 h

### D-W16-10 Rehearse accessibility evidence · 0.5 h

### D-W16-11 Rehearse Mobile demo 3x · 1.5 h

### D-W16-12 Prepare fallback screenshots/video/evidence · 0.75 h

### D-W16-13 Final APK checksum/tag/setup README · 0.5 h

### D-W16-14 Contribution table verification · 0.5 h

## 20.3 Questions D must answer from memory

1. Why one APK rather than two?
2. How are Rider and Driver graphs isolated?
3. Why do navigation routes carry IDs rather than Trip objects?
4. What is UDF?
5. What does ViewModel survive?
6. What does ViewModel not survive?
7. What survives process death?
8. Why does DataStore hold `activeTripId` instead of `tripCompleted=true`?
9. What is the difference between configuration change and process death?
10. Why is FCM not truth?
11. What happens if an FCM notification is stale?
12. What happens if notification is completely lost?
13. Why doesn't local offer countdown expire the server offer?
14. Why is map marker not assignment?
15. What is a location foreground service?
16. Which manifest/runtime prerequisites does it require?
17. Why start it from a visible Driver action?
18. Why don't we request background location by default?
19. What if the user grants approximate location only?
20. Why can FGS state and Driver backend state differ?
21. What happens if process restarts but Android cannot legally restart tracking immediately?
22. Why isn't WorkManager used for continuous Driver location?
23. Why doesn't Android set `Driver=RESERVED` after seeing an offer?
24. Why is Start button state not the final security guard?
25. What happens to old Driver UI after Ride Rescue?
26. Why isn't the clear PIN persisted locally?
27. Why is Pickup PIN re-fetched after recovery?
28. What Android 16 changes matter to the project?
29. What is predictive back and why can back not mean CancelTrip?
30. Why test large/resizable windows?
31. How do Compose semantics help accessibility and tests?
32. What does automated accessibility checking not prove?
33. Why use Macrobenchmark?
34. What does a Baseline Profile optimize?
35. Why are benchmark numbers from an emulator not strong final evidence?

## 20.4 Personal release condition

D is ready when D can:

```text
clean install
→ authenticate both roles
→ run Driver location legally
→ receive/refetch offer
→ complete Rescue/PIN/ride
→ kill and restore app process
→ demonstrate API36/accessibility evidence
→ produce final APK
```

without a local business-state workaround.

---

# 21. Cross-team handoff checklists

## 21.1 D ↔ A — Rider/Trip

A provides:

```text
TripSnapshot
legal Rider actions
activeTrip recovery semantics
Ride Rescue state
PickupChallenge state
Activity/receipt fields
```

D verifies:

- [ ] route contains `tripId`, not Trip object.
- [ ] terminal canonical state clears recovery marker.
- [ ] RECOVERING is separate from initial MATCHING.
- [ ] back does not send CancelTrip.
- [ ] unknown command outcome triggers reconcile/refetch.
- [ ] old PIN removed after Rescue.
- [ ] process recovery maps state→destination correctly.

## 21.2 D ↔ B — Driver/location

B provides:

```text
Driver canonical FSM
GoOnline/Offline contract
location sample fields
offer/current assignment
server expiry
```

D provides:

```text
platform permission state
location service state
FGS tracking state
device session/sequence
process lifecycle
```

Checklist:

- [ ] FGS running != Driver AVAILABLE.
- [ ] backend AVAILABLE != proof tracking is active.
- [ ] location sample retry identity stable.
- [ ] old sample does not get locally “fixed” by fabricated timestamp.
- [ ] offer expiry server-authoritative.
- [ ] stale offer → refresh.
- [ ] map marker != assignment.
- [ ] Go Offline stops tracking according to policy.

## 21.3 D ↔ C — Notification/trust

C provides:

```text
FCM token registration backend
minimum signal payload
Payment/receipt state
PIN privacy rules
```

D verifies:

- [ ] token refresh registered.
- [ ] FCM payload has resource ID only/minimum data.
- [ ] notification tap refetches.
- [ ] clear PIN absent from notification/logcat.
- [ ] Payment pending is not rendered as success/failure incorrectly.
- [ ] callback does not perform long workflow.
- [ ] lost signal still converges.

---

# 22. D's test ownership map

## Primary

```text
MOB Driver permission matrix
MOB foreground location service lifecycle
MOB role-aware navigation
MOB notification/deeplink refetch
MOB Driver Offer stale/expired state
MOB Rider/Driver process death
MOB predictive back
MOB edge-to-edge
MOB adaptive/resizable windows
MOB PIN input/keyboard/insets
ACC Compose semantics/accessibility checks
ACC TalkBack Driver path
Mobile Macrobenchmark/Baseline Profile P1
release APK smoke
```

## Shared

```text
Rider Booking/Matching with A
Driver canonical state/location with B
FCM backend/PIN privacy with C
Ride Rescue E2E with A/B
Pickup PIN E2E with A/C
M0/M1/M2/M3 demo with entire team
```

## What D must NOT claim to prove

Android tests do not prove by themselves:

```text
Driver OCC
Outbox atomicity
RabbitMQ dedup correctness
Payment uniqueness
```

Those remain A/B/C real-backend proof.

---

# 23. Android test strategy

## 23.1 JVM/unit

Use for:

- ViewModel;
- pure UiState mapper;
- reducer;
- error mapping;
- recovery route mapper;
- local timer presentation;
- permission-state logic through abstractions.

## 23.2 Compose UI test

Use semantics to assert:

- screen state;
- labels;
- button enabled/disabled presentation;
- interaction;
- important status text.

Do not use internal implementation detail as primary selector unnecessarily.

## 23.3 Instrumentation/platform

Use for:

- navigation;
- permission flow;
- FGS behavior;
- DataStore/recovery;
- notification/deeplink;
- keyboard/insets;
- API36/platform behavior.

## 23.4 Manual OS behavior

Some behaviors are most credibly shown through a controlled device run:

- TalkBack;
- system tray notification;
- location-service toggle;
- permission Settings transition;
- process kill/relaunch;
- resizable/fold/large screen.

Document exact steps and final assertions.

## 23.5 Process-death evidence rule

Evidence must contain:

```text
backend pre-state
active resource ID
kill/restart method
new process/relaunch
canonical GET
same tripId
no duplicate command
final UI
```

A screenshot after rotation is insufficient.

---

# 24. Definition of Done

## Android screen

- [ ] typed route if routable;
- [ ] immutable UiState;
- [ ] no direct repository call from composable;
- [ ] loading/error/unknown state;
- [ ] semantics labels;
- [ ] Compose/ViewModel test;
- [ ] canonical backend state mapping.

## Driver location feature

- [ ] permission states;
- [ ] location services state;
- [ ] legal foreground-service start path;
- [ ] foreground notification;
- [ ] stop path;
- [ ] bounded sampling/buffering;
- [ ] no offline silent tracking;
- [ ] no backend authority from local FGS;
- [ ] B review;
- [ ] platform evidence.

## Notification feature

- [ ] token registration;
- [ ] foreground path;
- [ ] background/system-tray path;
- [ ] cold-start routing;
- [ ] stale signal handling;
- [ ] lost-signal convergence;
- [ ] canonical refetch;
- [ ] no secret payload;
- [ ] C review.

## Process recovery

- [ ] only safe recovery identity persisted;
- [ ] auth/role restored;
- [ ] canonical resource refetched;
- [ ] stale marker handled;
- [ ] no duplicate business command;
- [ ] actual process-recreation proof.

## Ride Rescue UI

- [ ] same tripId;
- [ ] RECOVERING distinct;
- [ ] old Driver stale action refreshes/rejects;
- [ ] no client-side rematching;
- [ ] old PIN cleared;
- [ ] process recovery supported.

## Pickup PIN

- [ ] clear input not persisted/logged;
- [ ] current challenge ID;
- [ ] wrong/expired/revoked presentation;
- [ ] backend verification;
- [ ] canonical verified state;
- [ ] Start still server guarded;
- [ ] keyboard/insets accessible.

## Final Android release

- [ ] API 36 build;
- [ ] release config;
- [ ] no debug/fault role bypass;
- [ ] Rider + Driver clean install;
- [ ] permission/FGS smoke;
- [ ] process-death smoke;
- [ ] accessibility review;
- [ ] APK checksum/version;
- [ ] setup README.

---

# 25. Common mistakes D must actively prevent

## Mistake 1 — Local boolean becomes authority

Bad:

```text
pickupVerified=true in DataStore
```

Fix:

```text
persist tripId
→ refetch
```

## Mistake 2 — ViewModel treated as process persistence

Fix:

- ViewModel for active UI state;
- saved/persistent identity for recovery;
- backend for truth.

## Mistake 3 — FCM payload sets screen state directly

Fix:

- signal → GET canonical resource.

## Mistake 4 — Notification is required to progress a ride

Fix:

- app can refetch/poll/resume.

## Mistake 5 — Local timer expires offer

Fix:

- countdown presentation only;
- backend decides expiry.

## Mistake 6 — FGS start from background without legal condition

Fix:

- visible user-driven start baseline.

## Mistake 7 — Request background location automatically

Fix:

- minimize permissions; add only from explicit requirement.

## Mistake 8 — `isTracking == isAvailable`

Fix:

- separate platform tracking from authoritative Driver state.

## Mistake 9 — Continuous location via WorkManager

Fix:

- user-visible foreground location session for continuous active Driver tracking.

## Mistake 10 — pass whole Trip through nav route

Fix:

- ID only + refetch.

## Mistake 11 — map marker used to decide assignment

Fix:

- canonical Trip snapshot.

## Mistake 12 — Rescue locally clears and finds new Driver

Fix:

- send command; render server workflow.

## Mistake 13 — clear PIN logged for debugging

Fix:

- never log/store; challenge ID only.

## Mistake 14 — back gesture performs Cancel/Reject implicitly

Fix:

- explicit business action separate from navigation.

## Mistake 15 — lock portrait to avoid adaptive work

Fix:

- support API36 resizing baseline.

## Mistake 16 — accessibility postponed to W16

Fix:

- semantics from W2; audits later.

## Mistake 17 — benchmark emulator result as device truth

Fix:

- emulator useful for development; physical device preferred for final performance evidence.

---

# 26. Blocker escalation

Escalate same day if:

- backend contract forces Android to invent business state;
- Driver status and location tracking contract are ambiguous;
- GoOnline sequence cannot satisfy Android foreground-service legality;
- A/B/C require clear PIN or secret in FCM/log;
- notification is becoming a correctness dependency;
- process recovery requires storing mutable business truth locally;
- typed resource ID is insufficient to restore canonical state;
- API36 behavior breaks a critical flow.

Escalate within 2 days if:

- instrumentation test flaky without understood cause;
- emulator/device behavior differs materially;
- FGS unexpectedly stops/restarts;
- permission state cannot be reproduced;
- large-screen resize duplicates command;
- benchmark variance invalidates conclusion.

Blocker template:

```text
Observed Android behavior:
OS/API/device:
Expected project contract:
Authority:
Lifecycle/permission state:
Reproduction steps:
Backend final state:
Affected RHI/ARCH:
Gate impact:
Smallest decision needed:
Owner:
Deadline:
```

---

# 27. D's personal report/defense pack

By W16 D must have:

1. Android module graph.
2. role navigation graph.
3. UDF flow diagram.
4. type-safe route example.
5. Driver platform-state diagram.
6. permission matrix.
7. location FGS sequence.
8. foreground notification screenshot.
9. Driver online/location E2E proof.
10. Offer/Accept UI evidence.
11. stale offer/refetch proof.
12. FCM signal/refetch sequence.
13. notification-loss recovery proof.
14. process-death recovery sequence.
15. Rider process-death proof.
16. Driver process-death/FGS recovery proof.
17. Ride Rescue Android sequence.
18. PIN privacy/input proof.
19. predictive-back evidence.
20. edge-to-edge screenshot/evidence.
21. large-screen/resizable evidence.
22. automated accessibility result.
23. manual TalkBack checklist.
24. optional Macrobenchmark raw output.
25. optional Baseline Profile comparison.
26. final APK/version/checksum.
27. limitations/device matrix.

---

# 28. External authoritative learning references

These references validate Android/platform mechanics. Docs 00–04 remain authoritative for project-specific semantics.

## Android 16 / API 36

### Behavior changes for apps targeting Android 16

https://developer.android.com/about/versions/16/behavior-changes-16

Key project implications:

- edge-to-edge opt-out is disabled on Android 16 for API36-targeting apps;
- predictive-back system animations are enabled by default;
- large-screen orientation/resizability/aspect-ratio restrictions are ignored in more cases.

## Type-safe Navigation Compose

https://developer.android.com/guide/navigation/design/type-safety

Use:

- serializable route object for no-argument destination;
- serializable data class for typed route arguments;
- `toRoute<T>()` for typed recovery.

## Foreground location services

### Foreground service types

https://developer.android.com/develop/background-work/services/fgs/service-types

Location FGS requires the location service type and relevant permission/runtime prerequisites.

### Background-start restrictions

https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start

Modern Android generally restricts FGS starts from background, with additional constraints for while-in-use permissions such as location.

### Location permission model

https://developer.android.com/develop/sensors-and-location/location/permissions

Understand:

- foreground/background access;
- approximate vs precise;
- user can grant approximate even when precise is requested.

### Minimize permission requests

https://developer.android.com/privacy-and-security/minimize-permission-requests

Use least permission surface appropriate to the committed feature.

## UI state / process death

### Save UI states

https://developer.android.com/topic/libraries/architecture/saving-states

Use to distinguish:

```text
ViewModel
saved state
persistent storage
```

and their process-death behavior.

## Firebase Cloud Messaging

### Receive messages in Android apps

https://firebase.google.com/docs/cloud-messaging/android/receive-messages

Understand:

- foreground/background delivery differs;
- system tray behavior;
- `FirebaseMessagingService`;
- signal/refetch design.

## Adaptive apps

### Orientation, aspect ratio and resizability

https://developer.android.com/develop/adaptive-apps/guides/app-orientation-aspect-ratio-resizability

Use:

- state preservation during resize/configuration;
- adaptive/responsive layout baseline;
- large-screen API36 behavior.

## Compose semantics/accessibility

### Semantics

https://developer.android.com/develop/ui/compose/testing/semantics

Compose tests and accessibility services both use the semantics tree.

### Accessibility testing

https://developer.android.com/develop/ui/compose/accessibility/testing

Use:

- automated accessibility checks;
- manual TalkBack/Switch Access validation.

## Performance

### Macrobenchmark

https://developer.android.com/topic/performance/benchmarking/macrobenchmark-overview

Use for:

- startup;
- frame timing;
- larger end-user interactions.

### Create Baseline Profiles

https://developer.android.com/topic/performance/baselineprofiles/create-baselineprofile

Generate profiles from critical user journeys and measure before claiming benefit.

---

# 29. Week-start one-page checklist

Every Monday:

```text
[ ] Previous Mobile gate green?
[ ] Backend contract available or fixture final-shaped?
[ ] <=2 implementation issues active?
[ ] What state is server-owned?
[ ] What state is Android-only?
[ ] What happens if process dies?
[ ] What happens if network response is unknown?
[ ] What happens if FCM is lost/stale?
[ ] Does this action require permission/FGS legality?
[ ] What API36 behavior affects it?
[ ] What test/evidence closes it?
```

While coding:

```text
[ ] IDs in routes, not aggregates
[ ] immutable UiState
[ ] repository not called from composable
[ ] no local business authority
[ ] signal → refetch
[ ] countdown presentation only
[ ] FGS state separate from Driver state
[ ] no unnecessary background location
[ ] clear PIN never logged
[ ] action double-tap serialized
[ ] back navigation != business command
```

Before closing:

```text
[ ] happy path
[ ] permission/error path
[ ] conflict/stale path
[ ] offline/unknown path
[ ] lifecycle/recreation path
[ ] process-death path if long-lived flow
[ ] Compose/accessibility semantics
[ ] reviewer handoff
[ ] device/emulator evidence
[ ] actual hours
```

---

# 30. Member D north star

When unsure whether an Android implementation is correct, ask:

> **If Android kills the process, the user grants only partial permission, the location service stops, the app is backgrounded, FCM is delayed or duplicated, an old notification is tapped after Ride Rescue, the device clock is wrong and the screen is resized, can the app still recover the same logical ride by stable identity, refetch canonical state, obey platform rules and avoid inventing any business transition locally?**

If the answer is not demonstrably yes, D's work is not complete.
