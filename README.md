# TỚI — Ride-Hailing and Dispatch Platform

![Android](https://img.shields.io/badge/Android-Kotlin%20%7C%20Compose-3DDC84?logo=android&logoColor=white)
![Backend](https://img.shields.io/badge/Backend-.NET%2010-512BD4?logo=dotnet&logoColor=white)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-18-4169E1?logo=postgresql&logoColor=white)
![Redis](https://img.shields.io/badge/Redis-GEO-DC382D?logo=redis&logoColor=white)
![RabbitMQ](https://img.shields.io/badge/RabbitMQ-outbox%2Finbox-FF6600?logo=rabbitmq&logoColor=white)
![Release](https://img.shields.io/badge/release-v1.0.0-blue)

**TỚI** is a two-sided ride-hailing app for the Hanoi area. A single Android APK
serves both **Riders** and **Drivers**; the server decides the role at sign-in.
Behind it is a **.NET 10** backend made of independent services (Gateway,
Identity, Driver, Trip, Matching, Payment, Notification). Every service that
stores data has its own PostgreSQL database. The services communicate over HTTP
and RabbitMQ, find candidate drivers with Redis GEO and compute routes with
self-hosted Valhalla.

The server is the only source of truth for the trip lifecycle, the locked fare,
driver assignment, payment and the pickup PIN. The app only sends commands and
shows the canonical state that the server returns.

> **Release:** [`v1.0.0`](https://github.com/minhqng/ride-hailing-dispatch-platform/releases/tag/v1.0.0)
> · [Release notes](docs/release-notes-1.0.0.md)
> · [Demo runbook](docs/demo-runbook.md)

The app interface is in Vietnamese. The documentation quotes on-screen labels as
they appear and adds an English translation.

## Contents

1. [Overview](#1-overview)
2. [Features](#2-features)
3. [Demo](#3-demo)
4. [System architecture](#4-system-architecture)
5. [Core flows](#5-core-flows)
6. [Data, consistency and reliability](#6-data-consistency-and-reliability)
7. [Security](#7-security)
8. [Tech stack](#8-tech-stack)
9. [Repository layout](#9-repository-layout)
10. [Setup and run](#10-setup-and-run)
11. [Testing and quality](#11-testing-and-quality)
12. [Deployment](#12-deployment)
13. [Scope and limitations](#13-scope-and-limitations)
14. [Documentation](#14-documentation)

## 1. Overview

| Question | Short answer |
|---|---|
| What is it? | A two-sided (rider and driver) motorbike and car ride-hailing app for Hanoi, with a dispatch backend |
| Users | Riders book trips; drivers accept and complete them; administrators approve accounts through an API |
| App | One Android APK (Kotlin, Jetpack Compose), Clean Architecture + UDF, four modules |
| Backend | 7 independently deployed .NET 10 components, 6 separate PostgreSQL databases |
| Technical focus | Driver matching over widening radii, protection against double assignment and double payment, a pickup PIN for each assignment, trip rescue when a driver cannot pick up the rider, trip recovery after the app is closed |
| Maps and routing | MapLibre + OpenFreeMap, address search with Nominatim, routing and navigation with Valhalla on OSM Vietnam data |
| Payment | Cash (the driver confirms collection) and online payment through an internal sandbox gateway; no real money |
| Testing | More than 1,600 Android unit tests, more than 2,100 backend tests, 234 UI test scenarios on real devices |

## 2. Features

### Rider

- **Account:** register and sign in with an email address or phone number,
  automatic session refresh, sign-out; personal profile and membership tiers
  Bronze → Silver → Gold → Platinum (3/5/8% discount).
- **Map and places:** OpenStreetMap with real GPS, destination search in
  Vietnamese through Nominatim, recent destinations.
- **Quotes:** three vehicle classes (motorbike, car, large car); the server
  prices the Valhalla route and locks the fare for 5 minutes; peak-hour
  surcharge, 8% VAT, promo codes `TOI20` and `XEMAY15`; line-by-line fare
  breakdown.
- **Booking:** add intermediate stops, book now or schedule 15/30/60 minutes
  ahead (a server worker dispatches the trip when it is due, even if the app is
  closed); tapping again or losing the connection never creates a second trip.
- **During the trip:** live driver position and arrival time (SSE + polling),
  driver and vehicle card, 6-digit PIN to confirm pickup, two-way chat, hotline
  call, cancellation before the trip starts.
- **After the trip:** payment in cash or through the online sandbox, itemized
  receipt, 1–5 star rating with a tip, trip history and rebooking.

### Driver

- **Account approval:** a new driver starts as pending and can use the driver
  flow only after an administrator approves the account; vehicle profile and
  license plate.
- **Availability:** go online or offline; a foreground service sends a fresh
  location every 15 seconds, and the server drops locations older than 60
  seconds from the candidate list.
- **Trip offers:** shown automatically with a 30-second countdown, plus a
  "Chuyến mới" (New trip) notification when the app is in the background; accept
  or decline; reopening the app returns to the trip in hand.
- **Running a trip:** navigation to the pickup and drop-off points with
  Vietnamese voice guidance and automatic rerouting; verify the PIN, start,
  complete, confirm that cash was collected; report that the rider cannot be
  picked up so that the system looks for a replacement driver.
- **Income:** totals per day and per trip (fare → commission → tax → net),
  rating, trip history.

### Platform

- Matches drivers in three widening radii, 3 km → 10 km → 25 km, on Redis GEO;
  the Driver service makes the binding reservation in PostgreSQL.
- **Ride Rescue:** when a driver cannot pick up the rider, the trip keeps its ID
  and locked fare, the old PIN is revoked and the system looks for a replacement
  driver once.
- The Redis projection rebuilds itself from PostgreSQL after Redis restarts or
  loses data.
- Outbox/inbox over RabbitMQ, idempotent commands, FCM push notifications, and
  observability with OpenTelemetry (Jaeger, Prometheus, Grafana).

Full list and business rules: [docs/features.md](docs/features.md).

## 3. Demo

### Download and install the APK

Download `TOI-1.0.0.apk` from the
[v1.0.0 release page](https://github.com/minhqng/ride-hailing-dispatch-platform/releases/tag/v1.0.0).
The APK reaches the backend over a USB cable (`http://127.0.0.1:8090/` through
`adb reverse`):

```powershell
adb -s <serial> reverse tcp:8090 tcp:8090
adb -s <serial> install TOI-1.0.0.apk
```

### Demo accounts

| Role | Login | Password |
|---|---|---|
| Rider | `rider-demo@toi.local` | `RiderDemo123!` |
| Driver | `driver-demo@toi.local` | `DriverDemo123!` (approved) |

These accounts exist only on a backend running locally. To create them and seed
the data, see
[docs/operations.md](docs/operations.md#35-demo-accounts-and-data).

### Demo script (6–8 minutes, two devices)

1. The **Rider** signs in, grants location access, searches for a destination
   (for example "Hồ Tây"), picks a vehicle class, adds a stop, enters the code
   `TOI20` and books.
2. The **Driver**, already online, sees the offer appear (or gets a notification
   if the app is in the background), accepts it and follows voice guidance to the
   pickup point.
3. The **Rider** follows the vehicle and its arrival time, and tries the chat and
   the hotline button.
4. The **Driver** taps "Đã đến" (Arrived), enters the PIN read out by the rider,
   starts the trip and then completes it.
5. The **Driver** confirms that cash was collected, or the **Rider** pays online
   on the internal sandbox page.
6. The **Rider** rates the trip, leaves a tip and views the receipt and
   membership tier; the **Driver** views the income.

With a single device, `scripts/demo/driver_bot.py` plays the driver. The full
script, pre-demo checklist and troubleshooting are in
[docs/demo-runbook.md](docs/demo-runbook.md).

## 4. System architecture

### Core principles

1. **The server owns the business truth:** trip state (FSM), locked fare,
   assignment, reservation, payment and PIN.
2. **Signals are not the truth:** SSE, FCM, the map and countdown timers only
   tell the app to read the canonical state from the server again.
3. **Commands have a stable identity:** idempotency key, operation id,
   `expectedVersion`; a timeout is treated as `UNKNOWN` and must be reconciled,
   not treated as a failure.
4. **Fail closed:** without the required configuration or credentials, a request
   is refused; no fake identity or token is ever created.
5. **One database and one role per service:** no cross-service joins or foreign
   keys.

### Component diagram

```mermaid
flowchart TB
  subgraph Client["Android device"]
    APP["TỚI APK<br/>Rider + Driver"]
  end

  subgraph External["External services"]
    OSM["Nominatim / OpenFreeMap"]
    FCM["Firebase Cloud Messaging"]
  end

  subgraph Edge["Edge"]
    CADDY["Caddy (production)<br/>TLS"]
    GW["Gateway<br/>authentication, REST/SSE proxy"]
  end

  subgraph Services["Business services (.NET 10)"]
    ID["Identity"]
    TRIP["Trip<br/>FSM, fares, PIN, chat"]
    DRV["Driver<br/>location, reservation"]
    MATCH["Matching<br/>staged matching"]
    PAY["Payment<br/>simulated ledger"]
    NOTI["Notification worker"]
  end

  subgraph Infra["Infrastructure"]
    PG[("PostgreSQL<br/>6 DBs / 6 roles")]
    RD[("Redis<br/>GEO projection")]
    MQ[("RabbitMQ")]
    VH["Valhalla<br/>OSM Vietnam"]
  end

  APP -->|HTTPS + JWT, SSE| CADDY --> GW
  APP -.->|maps, addresses| OSM
  GW --> ID & TRIP & DRV & MATCH & NOTI
  GW -->|/routing| VH
  TRIP -->|pricing| VH
  TRIP -->|assignment, driver session| DRV
  MATCH -->|reserve| DRV
  MATCH -->|candidate start| TRIP
  ID & TRIP & DRV & MATCH & PAY & NOTI --> PG
  DRV & MATCH --> RD
  TRIP & DRV & MATCH & PAY & NOTI <--> MQ
  NOTI --> FCM -.->|signal| APP
```

| Component | Responsibility | Data |
|---|---|---|
| **Gateway** | Thin edge: bearer authentication, path allowlist, REST/SSE proxy, cached `/routing/*` proxy to Valhalla | No database |
| **Identity** | Accounts, sign-in/refresh/sign-out, sessions, driver approval, login lockout | `identity_db` |
| **Trip** | Trip FSM, quotes and fare lock, promotions, membership tiers, scheduled trips, stops, PIN, chat, receipts, ratings, income, cash, payment sandbox, saga and outbox | `trip_db` |
| **Driver** | Availability, location, reservations, offer acceptance, driver sessions, vehicle profile, self-repair of the Redis projection | `driver_db` + Redis |
| **Matching** | Staged radius matching on Redis GEO, reservation calls to Driver, anonymous driver density | `matching_db` |
| **Payment** | Authorize/capture/void simulator with a ledger | `payment_db` |
| **Notification** | Device registration, deduplicating inbox, delivery queue, FCM HTTP v1 | `notification_db` |

### Android app

```mermaid
flowchart LR
  APPM[":app<br/>composition root, NavHost,<br/>foreground service, FCM"]
  PRES[":presentation<br/>Compose, ViewModel,<br/>UI state, design system"]
  DATA[":data<br/>Retrofit/OkHttp, DTO,<br/>repository, DataStore"]
  DOM[":domain<br/>pure Kotlin: models,<br/>use cases, ports"]
  APPM --> PRES & DATA & DOM
  PRES --> DOM
  DATA --> DOM
```

- **UDF:** each ViewModel holds an immutable `StateFlow<UiState>` and screens
  collect it with the lifecycle; stale snapshots are dropped by `statusVersion`
  when SSE and polling run in parallel.
- **Manual DI** through `AppContainer`; a single `AuthSessionManager` refreshes
  tokens, serialized by a `Mutex`, and the tokens are kept in an app-private
  DataStore.
- **Navigation:** type-safe Navigation Compose; the role from the server selects
  the Auth, Rider (5 tabs) or Driver (5 tabs) graph.
- **Location:** `LocationForegroundService` of type `location`, one collector
  only, each sample carries a session and sequence; no coordinates are invented
  when permission is missing or GPS is lost.
- **Recovery:** when reopened, the app reads the session and the open trip from
  the server and takes the user back to the right screen.

Details: [docs/architecture.md](docs/architecture.md).

## 5. Core flows

### From booking to completion

```mermaid
sequenceDiagram
  autonumber
  actor R as Rider (app)
  participant T as Trip
  participant M as Matching
  participant D as Driver
  actor X as Driver (app)
  participant P as Payment

  R->>T: POST /quotes (Valhalla route)
  T-->>R: Quote, locked for 5 minutes
  R->>T: POST /rides (quoteId, Idempotency-Key)
  T-->>R: Trip MATCHING
  T-)M: RideRequested (outbox → RabbitMQ)
  M->>M: Redis GEOSEARCH in stages 3 / 10 / 25 km
  M->>D: Reserve candidate (PostgreSQL)
  D--)T: DriverReserved → DRIVER_RESERVED
  X->>D: Accept the offer
  D--)T: DriverAccepted → DRIVER_ACCEPTED
  T-)P: Authorize command (saga)
  P--)T: Authorized → READY_TO_START
  X->>T: Arrived at pickup, verify the 6-digit PIN
  X->>T: Start → IN_PROGRESS
  X->>T: Complete → COMPLETED
  X->>T: Cash collected (or the rider pays in the online sandbox)
  T--)R: SSE snapshot / FCM → the app reads the state again
```

### Trip lifecycle (FSM owned by Trip)

```mermaid
stateDiagram-v2
  [*] --> MATCHING
  MATCHING --> DRIVER_RESERVED: driver reserved
  DRIVER_RESERVED --> MATCHING: offer declined / expired
  DRIVER_RESERVED --> DRIVER_ACCEPTED: driver accepts
  DRIVER_ACCEPTED --> DRIVER_ARRIVED: arrived
  DRIVER_ACCEPTED --> READY_TO_START: payment authorized
  DRIVER_ARRIVED --> READY_TO_START: payment authorized
  READY_TO_START --> DRIVER_ARRIVED: arrived
  DRIVER_ARRIVED --> IN_PROGRESS: PIN correct + authorized
  READY_TO_START --> IN_PROGRESS: PIN correct
  IN_PROGRESS --> COMPLETED: complete
  DRIVER_ACCEPTED --> RECOVERING: unable to pick up
  DRIVER_ARRIVED --> RECOVERING: unable to pick up
  READY_TO_START --> RECOVERING: unable to pick up
  RECOVERING --> MATCHING: old reservation released, new round
  MATCHING --> MATCH_FAILED: all stages exhausted
  MATCHING --> CANCELLED: rider cancels / no replacement driver
  DRIVER_RESERVED --> CANCELLED: rider cancels
  DRIVER_ACCEPTED --> CANCELLED: rider cancels
  DRIVER_ARRIVED --> CANCELLED: rider cancels
  READY_TO_START --> CANCELLED: rider cancels
  RECOVERING --> CANCELLED: rider cancels / payment error
  COMPLETED --> [*]
  CANCELLED --> [*]
  MATCH_FAILED --> [*]
```

`COMPLETED`, `CANCELLED` and `MATCH_FAILED` are terminal: a late message can
never bring a trip back to an active state. Chat is open from `DRIVER_RESERVED`
to `IN_PROGRESS`.

### Driver matching and Ride Rescue

| Stage | Radius | Maximum candidates |
|---|---:|---:|
| S0 | 3 km | 5 |
| S1 | 10 km | 10 |
| S2 | 25 km | 20 |

A candidate must be `AVAILABLE`, have a location from the last 60 seconds and
match the vehicle class. Matching moves to the next stage only when every attempt
in the current stage has an outcome; after S2 the trip becomes `MATCH_FAILED`.
When a driver reports that the rider cannot be picked up, the trip moves to
`RECOVERING`, the old PIN is revoked, exactly the old reservation is released and
matching starts again with the same trip ID and locked fare. A trip can be
rescued once.

## 6. Data, consistency and reliability

- **PostgreSQL per service:** six `<service>_db` / `<service>_app` pairs. Trip
  uses OCC on `version` and a unique index that allows each rider only one active
  trip.
- **Idempotency:** `ride_create_keys` prevents duplicate trips (the same key with
  different content returns `IDEMPOTENCY_CONFLICT`); cash confirmation, sandbox
  IPN and ratings are all idempotent; a trip can never be both collected in cash
  and paid online.
- **Outbox/inbox:** events are written in the same transaction as the business
  change and published to the `ride.events.v1` / `ride.commands.v1` exchanges;
  consumers write to the inbox before they ACK, with `.retry` / `.dead` queues.
  Delivery is at least once, without 2PC.
- **Redis is only a projection:** losing Redis never loses a reservation;
  `DriverProjectionRepairService` compares it with PostgreSQL every 60 seconds
  and rebuilds it.
- **Consistency model:** strong within one transaction of one service, eventual
  between services; OCC and unique indexes are the final arbiter.

## 7. Security

- JWT HS256: 15-minute access tokens; 30-day refresh tokens that rotate, work
  once and are revoked at sign-out; login locks after 5 failed attempts in 15
  minutes.
- The driver session is bound to an epoch/session issued by the server; an action
  on the wrong assignment returns `403 DRIVER_SESSION_INVALID`.
- The pickup PIN is generated with a CSPRNG, encrypted with Data Protection,
  valid for 30 minutes and locked for 15 minutes after 5 wrong attempts; it never
  appears in snapshots, SSE or logs.
- The FCM payload carries only the event type and reference ids; notifications
  show generic text and reveal no identifiers or payment results.
- The sandbox IPN is signed with HMAC-SHA256; in production only Caddy opens
  ports 80/443, and the services talk to each other over internal TLS.

## 8. Tech stack

| Layer | Technology |
|---|---|
| Android | Kotlin 2.4, Jetpack Compose (BOM 2026.09), Navigation Compose, Retrofit 3, OkHttp 4, DataStore, MapLibre Compose, Firebase Messaging, `compileSdk 37`, `targetSdk 36`, `minSdk 26` |
| Backend | .NET 10 / ASP.NET Core, EF Core 10, Npgsql, RabbitMQ.Client 7, StackExchange.Redis, OpenTelemetry |
| Data and infrastructure | PostgreSQL 18, Redis 8, RabbitMQ 4, Valhalla, Caddy 2, Docker Compose |
| Maps | OpenStreetMap, OpenFreeMap (vector tiles), Nominatim (address search), Valhalla (routing, navigation) |
| Observability | OpenTelemetry Collector, Jaeger, Prometheus, Grafana |
| Testing | JUnit, Compose UI Test, Accessibility Test Framework, xUnit, Testcontainers, Python E2E |

Exact versions: [docs/architecture.md](docs/architecture.md#tech-stack),
`android/gradle/libs.versions.toml`, `backend/Directory.Packages.props`.

## 9. Repository layout

```text
.
├── android/                 Android app
│   ├── app/                 Composition root, NavHost, foreground service, FCM
│   ├── presentation/        Compose screens, ViewModels, design system
│   ├── data/                Retrofit, repositories, DataStore, location uploader
│   └── domain/              Models, use cases, ports (pure Kotlin)
├── backend/
│   ├── src/Gateway/         Reverse proxy and authentication at the edge
│   ├── src/Services/        Identity, Driver, Trip, Matching, Payment (+ shared relay code)
│   ├── src/Workers/         Notification worker (FCM)
│   ├── src/BuildingBlocks/  Shared messaging, security and observability
│   └── tests/               Tests per service and Driver–Matching integration tests
├── deploy/prod/             Single-host production Compose bundle and Caddyfile
├── infra/                   PostgreSQL init, OTel/Prometheus/Grafana, Valhalla
├── scripts/                 Demo stack, data seeding, driver bot, API E2E, production backup/restore
├── docs/                    Architecture, features, operations, demo, project report
└── compose*.yaml            Local stacks: integration, demo, notification
```

## 10. Setup and run

**Requirements:** Docker Engine + Compose v2, Python 3.9+, PowerShell 7 for the
demo scripts, Android Studio (or JDK 17 + Android SDK `platforms;android-36` and
`platforms;android-37.0`), and the .NET 10 SDK to run the backend tests outside a
container.

**1. Backend**

```powershell
Copy-Item .env.example .env   # fill in local values; set GATEWAY_PORT=8090 for the demo APK
docker compose -p ride-hailing-mobile-integration `
  -f compose.yaml -f compose.integration.yaml up -d --build
curl.exe -fsS http://127.0.0.1:8090/health/ready
```

The integration stack needs a local signing key and service tokens (created with
`scripts/local-integration/mint-token.py`) and Valhalla tiles for Vietnam; see
[docs/operations.md](docs/operations.md#3-local-integration-stack).

**2. Android app**

Use the released APK (see [Demo](#3-demo)) or build the `qaRelease` variant:

```powershell
cd android
.\gradlew.bat :app:assembleQaRelease `
  -PqaGatewayBaseUrl=http://127.0.0.1:8090/ `
  -PqaIdentityBaseUrl=http://127.0.0.1:8090/ `
  -PqaAllowLoopbackCleartext=true
```

`qaRelease` has its own package, `dev.ridehailing.mobile.qa`, and is signed with a
test key. The `release` variant for distribution requires two real HTTPS URLs
(`-PgatewayBaseUrl`, `-PidentityBaseUrl`) and `android/keystore.properties`.

**One command for a demo on Windows** (start the stack → build → sign → install
on the device):

```powershell
pwsh -NoProfile -File scripts/demo/start-demo.ps1 -Serial <serial>
```

**One command for a demo on a Linux laptop:** it starts the backend and two
Android emulators (Rider and Driver) with the app installed, then follows the
business flow in a live log. The Android SDK comes from nixpkgs, so Android
Studio is not needed
([demo runbook, section 9](docs/demo-runbook.md#9-linux-laptop-one-command-two-emulators)):

```bash
scripts/demo/toi-demo.sh
```

## 11. Testing and quality

```powershell
cd android; .\gradlew.bat test                         # JVM unit tests
cd android; .\gradlew.bat connectedDebugAndroidTest   # UI tests on a device or emulator
cd backend; dotnet test                                # needs Docker for Testcontainers
python scripts/e2e/toi_pilot_e2e.py                    # API E2E, configured with E2E_* variables
```

Latest result of each suite:

| Group | Result |
|---|---|
| Android unit tests | 1,615 passed (domain 69, data 463, presentation 1,052, app 31) |
| Backend tests | 2,126 passed in 11 projects (Trip 733, Matching 425, Driver 403, DriverMatching.Integration 182, Payment 114, Messaging 71, Gateway 68, Notification 50, Identity 43, Security 29, Observability 8) |
| API E2E | 79/79 checks passed with `scripts/e2e/toi_pilot_e2e.py`: sign-in, driver approval, quote and promo, matching, PIN, chat, cash confirmation and replay, receipt, income, membership, cancellation |
| UI tests on devices | 234/234 scenarios passed on two Samsung SM-X110 tablets running Android 15 and Android 16; on a Pixel 7 emulator 230/234 pass, because 4 layout checks depend on the screen height |
| Payment E2E through the API | 45/45 cases passed, including repeated IPNs and refusing cash confirmation after online payment (HTTP 409) |
| Accessibility | Accessibility Test Framework on 43 UI states; layout checked at three window sizes and at font scale 2.0 |

## 12. Deployment

| Environment | Configuration files | Notes |
|---|---|---|
| Local integration | `compose.yaml` + `compose.integration.yaml` | Enables messaging, matching, Ride Rescue, scheduled trips and the payment sandbox |
| Identity demo (debug) | add `compose.demo.yaml` | Demo sessions for the debug build, Development only |
| Notification + FCM | add `compose.notification.yaml` | Mounts the Firebase service account read-only |
| Single-host production | `deploy/prod/compose.yaml` | 12 services, only Caddy opens 80/443, internal TLS; backup/restore with `scripts/deploy/` |

```mermaid
flowchart LR
  U["Phone"] -->|HTTPS 443| C["Caddy<br/>Let's Encrypt"]
  C -->|internal TLS| G["Gateway"]
  G --> S["Identity · Trip · Driver<br/>Matching · Notification"]
  S --> DB[("PostgreSQL")]
  S --> R[("Redis")]
  S --> Q[("RabbitMQ")]
  G --> V["Valhalla"]
  B["scripts/deploy<br/>backup.sh / restore.sh"] -.-> DB
```

Installation, DNS/TLS, updates and rollback:
[docs/operations.md](docs/operations.md#6-single-host-production) and
[deploy/prod/README.md](deploy/prod/README.md).

## 13. Scope and limitations

- Payment is simulated: cash is recorded when the driver confirms it, and the
  online gateway is an internal sandbox. There is no real money, settlement or
  refund.
- The released APK reaches the backend over a USB cable (HTTP loopback is allowed
  only in `qaRelease`); real distribution needs a stable HTTPS domain built into
  the APK.
- Not included: driver KYC, income payouts, masked calls (hotline only) and an
  admin interface (administrators use the API).
- FCM needs your own `google-services.json` and Firebase service account, which
  are not stored in the repository.
- Production runs on one host without HA; the product was tested in the Hanoi
  area.

## 14. Documentation

| Document | Contents |
|---|---|
| [docs/architecture.md](docs/architecture.md) | Services, Android, data, messaging, realtime, security, deployment, architecture decisions |
| [docs/features.md](docs/features.md) | Rider and Driver flows, price table, promotions, membership tiers, matching, Ride Rescue, payment |
| [docs/operations.md](docs/operations.md) | Local stack, tests, APK builds, production deployment, troubleshooting |
| [docs/demo-runbook.md](docs/demo-runbook.md) | Demo on two Android devices or on two emulators |
| [docs/release-notes-1.0.0.md](docs/release-notes-1.0.0.md) | Release notes for 1.0.0 |
| [docs/project-report.pdf](docs/project-report.pdf) | Full project report (PDF, in Vietnamese) |
| [CONTRIBUTING.md](CONTRIBUTING.md) | Toolchain and contribution workflow |

Module documentation lives next to the code: `android/*/README.md`,
`backend/src/**/README.md`, `deploy/prod/README.md`, `infra/**/README.md`,
`scripts/e2e/README.md`.
