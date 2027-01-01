# Architecture and technology

TỚI is a two-sided ride-hailing app for Hanoi: **one Android APK** shared by
Riders and Drivers, running on a multi-service .NET 10 backend. Fares are in VND,
based on the `p1-v1` price table for the `HANOI` region. Android sends commands
and shows state; the backend holds the whole business truth.

See also: [features and flows](features.md), [operations](operations.md),
[demo runbook](demo-runbook.md).

## 1. Core principles

1. The server owns the trip state (FSM), locked fare, assignment, reservation,
   payment and pickup PIN.
2. SSE, FCM, the map and on-device countdowns are only **signals**; the client
   always reads the canonical state from the server again.
3. Commands with side effects carry a stable logical identity (idempotency key,
   operation id, `expectedVersion`). A timeout is `UNKNOWN` and must be
   reconciled, not treated as a failure.
4. Missing configuration or credentials **fail closed**; no fake principal or
   token is created.
5. One database and one role per service; no cross-service joins or foreign keys.

### Actors

| Actor | Main permissions | Constraints |
|---|---|---|
| Rider | Register/sign in, get quotes, book trips (now or scheduled), cancel before the start, see the PIN, chat, pay, receipts/ratings, membership | Sees only their own trips; one active trip at a time |
| Driver | Go online/offline, send location, accept/decline offers, arrive at pickup, verify the PIN, start/complete, confirm cash collection, chat, income | Needs the claim `driverApproved=true` and the current Driver session; acts only on their own assignment |
| Admin | Create/approve/disable accounts | Static header `X-Identity-Admin-Key`; no admin UI |

**External services:** Nominatim (address search and reverse lookup from Android,
limited to Vietnam, 5 results, 5 s timeout); OpenFreeMap (vector tiles for
MapLibre, no API key); self-hosted Valhalla (routes, matrices and map matching
for pricing and navigation); FCM (update signals); DuckDNS, Let's Encrypt and
Cloudflare Tunnel (DNS, TLS and the public entry point of the single-host
deployment).

## 2. System components

```mermaid
flowchart TB
  A["Android APK<br/>Rider + Driver"]
  C["Caddy (production)<br/>public TLS + internal TLS"]
  G["Gateway"]
  I["Identity"]
  T["Trip"]
  D["Driver"]
  M["Matching"]
  P["Payment"]
  N["Notification worker"]
  V["Valhalla"]
  PG[("PostgreSQL<br/>6 DBs / 6 roles")]
  R[("Redis<br/>GEO projection")]
  Q[("RabbitMQ")]
  X["Nominatim / OpenFreeMap"]
  F["FCM"]

  A -->|HTTPS + JWT| C --> G
  A -.-> X
  G --> I & T & D & M & N & V
  T -->|pricing| V
  T -->|assignment, Driver session| D
  M -->|reserve| D
  M -->|candidate-start| T
  I & T & D & M & P & N --> PG
  D & M --> R
  T & D & M & P & N --> Q
  N --> F
```

| Component | Responsibility | Data |
|---|---|---|
| **Gateway** | Thin edge: bearer authentication, path allowlist, REST/SSE proxy, `/routing/*` proxy to Valhalla with a cache; keeps the original `Host` when forwarding | No database |
| **Identity** | Accounts, login/refresh/logout, sessions, Driver approval, login lockout, TOTP MFA (backend) | `identity_db` |
| **Trip** | Trip FSM, quote/price lock, pricing/promos, membership, scheduled trips, stops, PIN, chat, receipts/ratings, income, cash confirmation, online payment sandbox, saga and outbox | `trip_db` |
| **Driver** | Availability, location, reservations, offer acceptance, session recovery, start/complete on the Driver side, driver profile, self-repair of the Redis GEO projection | `driver_db` + Redis |
| **Matching** | Matching by round/stage on Redis GEO, reserve calls to Driver, `/nearby-drivers` read model | `matching_db` |
| **Payment** | Authorize/capture/void simulator with a ledger, outbox/inbox | `payment_db` |
| **Notification** | FCM device registration, deduplicating inbox, delivery jobs, FCM HTTP v1 sender | `notification_db` |

### Tech stack

| Layer | Versions |
|---|---|
| Backend | .NET 10 / ASP.NET Core, EF Core 10.0.12, Npgsql 10.0.3, RabbitMQ.Client 7.2.1, StackExchange.Redis 3.3.1, OpenTelemetry 1.17.0 |
| Infrastructure | PostgreSQL 18.6, Redis 8.10.2, RabbitMQ 4.3.6, Caddy 2.10.2, Valhalla (OSM Vietnam data) |
| Android | Kotlin 2.4.20, AGP 9.4.1, `compileSdk 37`, `targetSdk 36`, `minSdk 26`, JDK 17, Compose BOM 2026.09.00, Navigation Compose 2.10.2, Retrofit 3.0.0, OkHttp 4.12.0, MapLibre Compose 0.20.0, Firebase BOM 35.2.0 |

### Synchronous and asynchronous communication

- **Synchronous (HTTP):** Gateway → owning service (10 s deadline); Trip → Driver
  authority; Matching → Trip/Driver; Trip → Valhalla for pricing (2 s); Gateway →
  Valhalla (7 s). An unclear result returns `UNKNOWN`; there are no blind
  retries.
- **Asynchronous (RabbitMQ):** the outbox is written in the business transaction,
  and the consumer writes an inbox row/receipt before it ACKs. At-least-once, no
  2PC. The Gateway is a hand-written reverse proxy on `IHttpClientFactory` (not
  YARP).

## 3. Android

### Modules

| Module | Responsibility | Constraints |
|---|---|---|
| `:domain` | Models, use cases, ports, `AppError`/`RetryDirective` | Pure Kotlin/JVM, no Android SDK |
| `:data` | Retrofit/OkHttp, DTOs/mappers, repositories, token store, location uploader, FCM registration | Only implements `:domain` ports |
| `:presentation` | Compose screens, ViewModels, UI state, design system, map, chat | Does not depend on `:data` implementations |
| `:app` | `AppContainer`, NavHost, `MainActivity`, foreground service, FCM service | Composition root (depends on all three modules), holds no business rules |

### UDF, DI and sessions

- Each ViewModel holds a `StateFlow<UiState>` and screens collect it with the
  lifecycle; actions are sealed types and UI state is immutable. Chat is not
  optimistic: it shows only messages returned by the server.
- Fencing by generation/`statusVersion`: an old snapshot never overwrites a newer
  one while polling and SSE run in parallel.
- **Manual DI** (no Hilt/Koin): `RideHailingApp` creates the `AppContainer`;
  `DataModule` builds OkHttp/Retrofit/DataStore.
- A single `AuthSessionManager` owns the tokens: it refreshes them before they
  expire, the 401 authenticator refreshes **once** and then retries, and refreshes
  are serialized by a `Mutex`.
- Tokens are stored in an app-private DataStore (`auth_tokens`) that is excluded
  from backup; passwords are never stored and tokens are never logged.
- Logout: unregister FCM → `/auth/logout` → delete tokens → stop tracking.

### Refresh loops

| Loop | Interval |
|---|---|
| Active trip polling | 5 s; 15 s while SSE is healthy |
| SSE reconnect | backoff 1 → 15 s; 45 s read timeout (3 heartbeats) |
| Chat | 2 s while the chat screen is open; unread badge every 5 s |
| Offers while the app is in the background | 5 s when the Driver is AVAILABLE/RESERVED, 15 s when not eligible |
| Sandbox payment | 2 s while waiting for the result |

At startup, `StartupRecoveryViewModel` reads the session and the canonical
trip/Driver state once. After process death the app relies only on DataStore and a
refetch; it holds no local authority.

### Map, location and foreground service

- **Map:** MapLibre Compose, OpenFreeMap positron style, OSM attribution.
- **Route:** `POST /routing/route` through the Gateway → Valhalla; release builds
  never draw a straight line when routing fails.
- **Rider location:** the real `LocationManager`; no coordinates are invented when
  permission is denied, GPS is off or the request times out.
- **Driver location:** `AndroidLocationSource` (GPS → Network → Passive) takes a
  new fix every 15 s, even while stationary, to stay within Matching's 60 s
  freshness window; `DriverTrackingCoordinator` is the only collector; the buffer
  is bounded; every sample carries a session/sequence. When a sharing session
  starts, the app does not replay an old fix; a `STALE_FIX` response drops only
  that sample.
- **Location-sharing session:** `DriverLifecycleSessionStore` keeps the
  epoch/session in DataStore; when the server returns 409 because the session was
  lost, the app recovers once by itself.
- **Foreground service:** `LocationForegroundService` has type `location` and only
  holds the notification; going offline runs in the order backend → coordinator →
  FGS. The manifest does not request background location permission.
- **Driver navigation:** the route runs from the driver's position to the pickup
  point (before the start) or to the drop-off point (after the start) and is
  recalculated after every ~300 m of movement; Vietnamese voice guidance reads the
  turns (`TextToSpeech`, with a mute button); the ETA follows the position and the
  route duration.

### Navigation and notifications

- Type-safe Navigation Compose: `@Serializable` routes carry only IDs.
  `RootDestinationResolver` picks the Auth, Rider or Driver graph from the role
  returned by the server.
- Rider has 5 tabs: Trang chủ (Home), Chuyến đi (Trips), Đặt xe (Book), Ưu đãi
  (Promotions), Tài khoản (Account). Driver has 5 tabs: Tổng quan (Overview),
  Chuyến (Trips), Tìm khách (Find riders), Thu nhập (Income), Tài khoản (Account).
- `ToiFirebaseMessagingService` handles data messages (`TripChanged`,
  `PaymentChanged`) and shows only generic text; tapping a notification opens the
  app normally and does not navigate by payload.
- `DriverOfferBackgroundNotifier` shows a high-priority "Chuyến mới" (New trip)
  notification when the Driver is online but the app is in the background; tapping
  it opens the offer screen.
- The deep link `toi://payment/return?tripId=…` brings the user back to the app
  after the sandbox payment page.

## 4. Data and messaging

### PostgreSQL per service

Six `<service>_db` / `<service>_app` database/role pairs (identity, driver, trip,
matching, payment, notification), created by `infra/postgres/init/01-roles.sh`,
which also revokes `PUBLIC` privileges. Identity, Driver, Trip and Matching use EF
migrations; Payment and Notification use `payment-schema.sql` /
`notification-schema.sql`, which run automatically only in Development/Testing.

### Key Trip data

- `trips`: state, `version` (OCC), fare snapshot, assignment/reservation, stops,
  arrival/completion timestamps, cash-collected and paid-online timestamps; a
  unique index allows one active trip per Rider.
- `trip_quotes`: a quote is a 5-minute **price lock** that stores the breakdown,
  `route_hash`, promo and membership.
- `ride_create_keys`: idempotency for `POST /rides`; the same key with different
  content returns `IDEMPOTENCY_CONFLICT`.
- `trip_pickup_challenges`: a 6-digit PIN generated with a CSPRNG and protected
  with Data Protection; valid for 30 minutes; 5 wrong attempts within 15 minutes
  lock it for 15 minutes.
- `cash_collections`: one cash-collection confirmation per completed CASH trip.
- Scheduled trips, sandbox payment sessions, the payment saga, outbox, message
  receipts, ratings, membership, chat and read cursors.

Fares are computed entirely on the server (price table, surge, promo, membership,
VAT, commission); see [features.md](features.md), section 4.

### Redis projection

- The keys `driver:candidates` (GEO) and `driver:projection:{driverId}` (metadata)
  are written by atomic `*_v4` Redis Functions, fenced by version, session epoch
  and the freshness of the location sample.
- Matching runs `GEOSEARCH` and then filters on `AVAILABLE` and a fresh location;
  the result is only a list of candidates, and the real reservation always goes
  through Driver's PostgreSQL.
- **Self-repair:** `DriverProjectionRepairService` runs 5 s after Driver starts
  and then every 60 s. It compares PostgreSQL (status, version, epoch, location
  ≤ 5 minutes old) with the projection and rebuilds it after Redis restarts or
  loses data.

### Outbox, inbox and RabbitMQ

- `MessageEnvelopeV1` envelope (`messageId`, `messageType`, `schemaVersion`,
  `correlationId`, `causationId`, `aggregateId`, `aggregateVersion`, `payload`).
- Exchanges `ride.events.v1` and `ride.commands.v1`; every owner queue has
  `.retry/.dead`; critical queues use quorum queues.
- Publisher confirms + manual ACK after the inbox row/receipt is written. A
  duplicate with the same content is a no-op; different content is a conflict.
- Trip publishes `RideRequested`, payment commands and `NotificationRequested`; it
  consumes `Driver*`, `Matching*` and `Payment*` events.

### Consistency model

Strong within one transaction of one service; eventual between services, Redis and
FCM. OCC/version and unique indexes are the final arbiter. `COMPLETED` is
terminal: a capture failure after completion goes through Payment's forward
recovery.

## 5. Realtime and security

### SSE

- `GET /rides/{id}/events` (Rider) and `GET /driver/rides/{id}/events` (Driver);
  ownership is checked before the first byte.
- A `snapshot` frame when `statusVersion` changes and a `heartbeat` every 15 s;
  the stream closes when the trip ends or after 10 minutes. There is no replay; a
  reconnect reads a new snapshot.
- The Gateway does not buffer and has a 10-minute idle timeout; Caddy flushes SSE
  routes immediately.
- Chat is REST + polling: open from the moment a driver is reserved until the trip
  ends (then `CHAT_CLOSED`), `clientMessageId` for deduplication, read cursor.

### FCM

Registration through `PUT/DELETE /notifications/installations/{id}` (an active
token belongs to one account). Trip outbox → `notification.requested` →
deduplicating inbox → one job per device → FCM HTTP v1, with a payload of only
`eventType/resourceType/resourceId/notificationId`. FCM is a hint without a
delivery guarantee; the app always refetches.

### JWT, Driver session and PIN

- HS256 with issuer/audience/key from configuration, key ≥ 32 bytes,
  `ClockSkew=0`. Access tokens last 15 minutes; refresh tokens last 30 days,
  rotate and work once. Service tokens carry the role
  `TripService`/`DriverService`/`MatchingService` and a fixed subject.
- Driver session: the headers `X-Driver-Session-Epoch`/`X-Driver-Session-Id` come
  from the grant issued by the server; Trip compares them with the assignment held
  by the Driver authority, and a mismatch returns 403 `DRIVER_SESSION_INVALID`.
- The server decides the offer TTL (default 30 s, 1–300 s, same value in Trip and
  Driver).
- Only the Rider who owns the trip can read the PIN; it is never in a
  snapshot/SSE/log. Starting a trip needs a `VERIFIED` PIN and the right
  assignment.

### Rate limits

Login: 5 failures/15 minutes per account + IP; register: 10 requests/minute/IP;
chat: 20 messages/minute per sender and trip (these three limits live in process
memory); PIN: 5 attempts/15 minutes, then a 15-minute lock (PostgreSQL). Gateway
and Caddy have no global rate limit; Caddy limits request bodies to 2 MB.

## 6. Deployment

| Environment | File | Notes |
|---|---|---|
| Local integration | `compose.yaml` + `compose.integration.yaml` | Project `ride-hailing-mobile-integration`, loopback ports; enables messaging, matching, rescue, scheduled trips and the payment sandbox |
| Identity demo (debug) | add `compose.demo.yaml` | Demo sessions for the debug build, Development only |
| Local Notification + FCM | add `compose.notification.yaml` | Mounts the service account read-only, loopback port 8086 |
| Single-host production | `deploy/prod/compose.yaml` | 12 services, only Caddy publishes 80/443, internal TLS on 8443–8450 |

Local ports: Gateway 8080 (the demo uses 8090), Identity 8081, Driver 8082, Trip
8083, Matching 8084, Payment 8085; PostgreSQL 5432, Redis 6379, RabbitMQ
5672/15672; Valhalla 8002. Commands are in [operations.md](operations.md).

## 7. Architecture decisions and limitations

| Decision | Reason | Consequence |
|---|---|---|
| One DB/role per service, independent deployment | Enforces ownership and isolates failures | Needs outbox/projections and 6 databases to operate |
| Thin Gateway, owners check permissions | Simple edge | Policy is repeated in the Gateway and the services |
| Outbox/inbox instead of 2PC | No message loss | Late/duplicate events; needs idempotency and client refetch |
| SSE + polling instead of WebSocket | Simple through proxies | Not bidirectional; chat still polls |
| Server-side pricing + quote lock | Fair fares that the client cannot change | Depends on Valhalla |
| One APK, role from the server | One distribution | Each build contains both flows |
| Redis is only a projection | A Redis failure does not lose reservations | The projection can be stale; a repair job fixes it |
| Simulated payment, FCM only as a hint | No provider or PCI needed; correctness does not depend on push | No real money; no delivery guarantee |

Known limitations:

- One shared HS256 key, no `kid`/JWKS; service tokens are long-lived and not
  refreshed. The Admin API uses a static key, with no audit trail or UI.
- Tokens on Android are stored in an app-private DataStore and not encrypted with
  the Keystore. If the FCM token changes mid-session, it is registered again only
  on the next `register()` call.
- Redis runs without AUTH (protected only by the network); RabbitMQ is plaintext
  inside Docker; Valhalla has no auth/TLS of its own; there is no WAF/rate limit
  at the edge.
- There is no retention/PII deletion job for trips, chats and ratings.
- Production runs on one host without HA/SLA; the Payment/Notification schemas are
  applied manually.
