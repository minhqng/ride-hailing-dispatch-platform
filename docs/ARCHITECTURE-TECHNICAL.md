# Kiến trúc kỹ thuật hệ thống TỚI

> **Ngày:** 2026-11-27. **Phạm vi:** worktree `leader-ui-v2-toi`, nhánh `main`.
> Tài liệu mô tả **code/cấu hình đang có**, không phải biên bản kiểm thử và không
> phải tuyên bố production-ready. “Theo code” nghĩa là đọc thấy triển khai, không
> khẳng định đã chạy E2E. Chỗ chưa có bằng chứng được ghi **chưa xác minh**.

## 1. Bối cảnh hệ thống

TỚI là pilot gọi xe hai chiều cho Hà Nội, **một APK** cho Rider và Driver. Android
chỉ gửi lệnh và hiển thị trạng thái; backend .NET giữ sự thật nghiệp vụ. Giá dùng
bảng `p1-v1`, khu vực `HANOI`, VND; UI chỉ cho tiền mặt. Payment là simulator, không
thanh toán thật. Driver phải được admin duyệt; không KYC. Hạ tầng mục tiêu là một
host zero-cost, không HA/SLA (`docs/SYSTEM-OVERVIEW.md`, `README.md`).

**Ngoài phạm vi:** thẻ/ví thật, payout, hoàn tiền, KYC, bảo hiểm, đặt xe hẹn giờ,
nhiều điểm dừng, SOS/chia sẻ, notification center đầy đủ, phát hành iOS.

### 1.1 Actor

| Actor | Quyền chính | Ràng buộc |
|---|---|---|
| **Rider** | Đăng ký/đăng nhập, quote, tạo chuyến, đọc PIN, chat, huỷ trước start, receipt/rating, membership/lịch sử | Chỉ thấy chuyến/quote của mình; không tự đặt giá/tier |
| **Driver** | Đăng nhập, go-online/offline, offer, accept/reject, arrived, verify PIN, start/complete, chat, earnings | Claim `driverApproved=true` + claim phiên Driver hiện hành; chỉ assignment hiện tại |
| **Admin/ops** | Tạo/duyệt/khoá tài khoản, duyệt Driver, backup/restore/healthcheck, rotate secret | `X-Identity-Admin-Key`; chưa có UI admin/audit; không KYC |

### 1.2 Hệ thống ngoài

| Hệ thống | Vai trò | Rủi ro / giới hạn |
|---|---|---|
| **OpenStreetMap / Nominatim** | Tìm/reverse địa chỉ; giới hạn Việt Nam, 5 kết quả, timeout 5 giây (`NominatimRiderPlaceSearch.kt`) | Công cộng, không SLA; lỗi không được thay bằng toạ độ bịa |
| **OpenFreeMap** | Vector tile MapLibre, style positron (`RideMapStyle.kt`) | Công cộng, không key; lỗi chỉ ảnh hưởng hiển thị |
| **Valhalla** | Route/matrix/trace OSM Việt Nam; Trip pricing + Gateway proxy | Self-hosted, **không auth/TLS riêng**, không public; lỗi route làm pricing fail closed ở Production |
| **FCM** | Tín hiệu cập nhật chuyến/thanh toán | Free, không bảo đảm giao; chỉ là hint, client phải refetch |
| **DuckDNS / Cloudflare Tunnel** | DNS động; tunnel cho PC/CGNAT | Phụ thuộc bên thứ ba; Quick Tunnel không hợp release |
| **Let's Encrypt** | TLS công khai do Caddy tự cấp/gia hạn | Rate limit cấp cert; hết hạn làm mất edge |

### 1.3 Ranh giới tin cậy và nguyên tắc

- **Thiết bị → edge:** HTTPS qua Caddy; bearer JWT; Caddy HSTS/security headers,
  body tối đa 2 MB (`deploy/prod/Caddyfile`). Token Android lưu DataStore thường,
  không Keystore.
- **Edge → dịch vụ:** chỉ Caddy mở 80/443; backend không publish cổng; `/auth/*` và
  `/notifications/*` đi thẳng owner, còn lại qua Gateway. Caddy **không WAF/rate-limit**.
- **Dịch vụ ↔ dịch vụ:** HS256 service token + role + subject cố định; mỗi service
  một DB/role. Dùng chung signing key; token dài hạn 90 ngày, không refresh.
- **Dữ liệu:** PostgreSQL role riêng, `REVOKE CONNECT` khỏi PUBLIC; Redis/RabbitMQ chỉ
  trong mạng `data`. Redis không auth; RabbitMQ plaintext trong Docker; backup chứa PII/secret.
- **Nguyên tắc:** server sở hữu FSM/giá/assignment/payment; client không tính giá hay
  cấp role; FCM/SSE/bản đồ/countdown chỉ là tín hiệu rồi refetch; thiếu cấu hình/credential
  thì fail closed.

## 2. Kiến trúc container/dịch vụ

```mermaid
flowchart TB
  subgraph Client["Thiết bị"]
    A["Android app<br/>Rider + Driver"]
  end
  subgraph Edge["Edge công khai"]
    C["Caddy<br/>TLS 80/443"]
  end
  subgraph App["app network (internal)"]
    G["Gateway"]
    I["Identity"]
    T["Trip"]
    D["Driver"]
    M["Matching"]
    P["Payment"]
    N["Notification"]
    V["Valhalla"]
  end
  subgraph Data["data network (internal)"]
    PG[("PostgreSQL<br/>6 DB / 6 role")]
    R[("Redis")]
    Q[("RabbitMQ")]
  end
  X1["Nominatim / OSM"]
  X2["OpenFreeMap tiles"]
  X3["FCM"]
  X4["DuckDNS / Cloudflare Tunnel"]
  A -->|HTTPS| C
  C -->|/auth| I
  C -->|/notifications| N
  C -->|API + SSE| G
  C -->|internal TLS| V
  G --> T
  G --> D
  G --> M
  G --> I
  G --> N
  G --> V
  T --> D
  T --> V
  T --> PG
  D --> PG
  M --> PG
  P --> PG
  N --> PG
  T --> Q
  D --> Q
  M --> Q
  P --> Q
  N --> Q
  D --> R
  M --> R
  A -.-> X1
  A -.-> X2
  N --> X3
  C -.-> X4
```

| Thành phần | Trách nhiệm | Dữ liệu / API / event / auth |
|---|---|---|
| **Gateway** | Edge mỏng: bearer auth, allowlist path, proxy REST/SSE, routing cache | Không DB; cache route in-memory. API: `/auth`, `/rides`, `/quotes`, `/membership/me`, `/pricing/tiers`, `/driver/**`, `/driver-offers/current`, `/nearby-drivers`, `/notifications`, `/routing/*`, `/rides/*/events`. Không phát event. Public `/auth`; Rider/Driver policy thô; Driver phải approved |
| **Identity** | Tài khoản, login/refresh/logout/session, MFA TOTP backend, duyệt Driver, lockout | `identity_db`: `identity_accounts`, `identity_refresh_tokens`. API `/auth/*`. Không event. Public login/register (rate limit); bearer session/logout; admin header |
| **Trip** | FSM, quote lock, pricing/promo, membership, chat, receipt/rating, earnings, saga/outbox | `trip_db`: trips, quote, challenge, saga, outbox, receipts, rating, membership, chat. API `/rides`, `/quotes`, `/membership/me`, `/pricing/tiers`, receipt/rating/messages/PIN/driver-rides/offers/earnings. Phát `RideRequested`, `MatchingCancellationRequested`, `Authorize/Capture/VoidPayment`, `NotificationRequested`; nhận `Driver*`, `Matching*`, `Payment*`. Rider/Driver; internal `DriverService`/`MatchingService` |
| **Driver** | Availability, vị trí, reservation, accept, session recovery, start/complete, profile | `driver_db`: drivers, reservation history, session recoveries, runtime operations, outbox. API `/driver/state|location|go-online|go-offline|session-recoveries|trips/{id}/accept`; internal assignment/location/profile/reserve/release/start/complete. Phát `Driver*`; internal `TripService`/`MatchingService` |
| **Matching** | Progressive matching, Redis GEO, reservation dispatch, nearby read-only | `matching_db`: rounds, attempts, inputs, receipts, stages, outbox, cancellations; Redis projection. API `/nearby-drivers` (Rider); internal reserve/start. Nhận `ride.requested`/`ride.matching-cancelled`; phát `Matching*` và replacement `RideRequested`. Rider hoặc service |
| **Payment** | Simulator authorize/capture/void, operation ledger, outbox/inbox | `payment_db`: operations, events, processed messages. Không API public; `/dev/payment/*` chỉ Development. Nhận `Authorize/Capture/VoidPayment`; phát `Payment*` |
| **Notification** | FCM registration, inbox dedupe, delivery jobs, FCM send | `notification_db`: registrations, inbox, jobs, deliveries. API `PUT/DELETE /notifications/installations/{id}`. Nhận `notification.requested`. Rider/Driver cho registration |
| **PostgreSQL** | Trạng thái bền vững, OCC, unique, outbox/inbox | 6 DB/role: `identity_db`, `driver_db`, `trip_db`, `matching_db`, `payment_db`, `notification_db`; role riêng, không cross-grant |
| **Redis** | Projection GEO/trạng thái Driver cho Matching | `driver:candidates`, `driver:projection:{id}`; rebuildable; **không auth**, chỉ mạng `data` |
| **RabbitMQ** | Command/event bus, retry/dead/reconcile | `ride.events.v1`, `ride.commands.v1`; queue theo owner; plaintext trong Docker |
| **Valhalla** | Route/matrix/trace | Tile OSM ngoài repo, mount read-only; HTTP nội bộ 8002; **không auth/TLS riêng** |
| **Caddy** | Public TLS/ACME, `/auth`, `/notifications`, SSE, internal TLS 8443-8450 | Cert state volume; reverse proxy; public 80/443, internal CA |

Backend target `net10.0`; phiên bản package tập trung tại `backend/Directory.Packages.props`
và từng `.csproj`. Android dùng `compileSdk 37`, `targetSdk 36`, `minSdk 26`, JVM 17
(`android/app/build.gradle.kts`).

**Route Gateway:** `/auth` public; `/quotes`, `/membership/me`, `/pricing/tiers`,
`/nearby-drivers` yêu cầu Rider; `/driver/rides*`, `/driver-offers/current`,
`/driver/earnings/*`, `/driver/**` yêu cầu Driver + approved; `/rides*` bearer
Rider/Driver (owner kiểm tra lại); `/notifications` bearer Rider/Driver;
`/routing/*` Rider/Driver + subject (`Gateway/MobileAuthorityRoutes.cs`). Lưu ý:
Trip có `GET /driver/ratings/summary` nhưng Gateway không map literal này; catch-all
`/driver/{**path}` đẩy sang Driver, nên route Trip đó không tới được qua edge. TỚI
debug demo có gọi route này trong `ToiBackendClient.kt`.

**Đồng bộ:** Gateway → owner (deadline 10 giây); Trip → Driver authority; Matching →
Trip/Driver; Trip → Valhalla (pricing 2 giây, Gateway 7 giây). **Bất đồng bộ:** outbox
giao dịch cục bộ → RabbitMQ; consumer ghi inbox/receipt trước ACK; không 2PC, không
exactly-once. Địa chỉ service lấy từ cấu hình; base `compose.yaml` không đặt
`Services__*`, overlay integration/production mới đặt.

## 3. Kiến trúc Android

| Module | Loại | Trách nhiệm |
|---|---|---|
| `:domain` | Kotlin/JVM thuần | Model, use case, port, policy; không Android/Compose/HTTP/DI |
| `:data` | Android library | Retrofit/OkHttp, DTO/mapper, repository, token store, location uploader, FCM registrar |
| `:presentation` | Android library | Compose screen, ViewModel/UI state/action, design system, map, chat |
| `:app` | Application | `AppContainer`, NavHost, MainActivity, FGS, FCM service |

`:domain` thuần được ràng buộc trong `android/domain/build.gradle.kts`; release không
bind fixture, chỉ debug mới có `useFixtures` (`DataModule.kt`).

**MVVM/UDF.** ViewModel giữ `StateFlow<UiState>`; screen collect bằng
`collectAsStateWithLifecycle`; action là sealed interface/class; side effect trong
`viewModelScope`. UI state bất biến, lỗi map thành `AppError`/`RetryDirective`.
Không có optimistic chat: chỉ render message server. Generation/statusVersion fence
chống kết quả cũ ghi đè khi polling và SSE chạy song song (`RiderActiveTripViewModel`).

**DI.** Không Hilt/Koin. `RideHailingApp` tạo `DefaultAppContainer`; `DataModule` tạo
OkHttp/Retrofit/DataStore. Một `AuthSessionManager` duy nhất làm chủ token/refresh,
dùng chung cho repository, credential provider và 401 authenticator. Debug có
`DevelopmentIdentityDemo`; release dùng Identity thật và fail closed. `AppContainer`
giữ `DriverTrackingSession` process-level để Activity recreation không tạo collector 2.

**HTTP/auth.** Retrofit + OkHttp, timeout 10 giây, `CorrelationInterceptor` +
`CredentialInterceptor`; log debug HEADERS, redact `Authorization`/`Cookie`/
`Idempotency-Key`. Access hết hạn được refresh trước request; 401 được authenticator
refresh một lần rồi retry, bỏ qua `/auth/`, không replay body one-shot. Refresh
serialize bằng `Mutex` để 401 song song không tiêu thụ cùng refresh token. Token lưu
DataStore app-private (`auth_tokens`), không password, **không Keystore**. Logout:
unregister FCM → `/auth/logout` best-effort → xoá token → invalidate lifecycle/recovery.

**Polling/SSE.** Active trip poll 3 giây khi lifecycle `STARTED`; chat poll 2 giây khi
visible; unread badge 5 giây; SSE server đẩy snapshot khi `statusVersion` đổi,
heartbeat 15 giây, tối đa 10 phút; Android reconnect backoff 1→15 giây và vẫn poll.
SSE dùng chung OkHttp read timeout 10 giây, ngắn hơn heartbeat 15 giây — stream có
thể reconnect trước heartbeat (`docs/TRIP-REALTIME.md` “P1-7”).

**Map/location.** MapLibre Compose + OpenGL runtime; style OpenFreeMap positron,
attribution OSM; marker pickup/dropoff/driver/nearby/current phân biệt bằng hình dạng
+ nhãn. Production route gọi `POST /routing/route` qua Gateway, không tự vẽ đường
thẳng khi lỗi; demo có bundled fallback. Rider dùng GPS thật, trạng thái từ chối/tắt/
timeout không bịa toạ độ. Driver dùng `AndroidLocationSource` +
`DriverTrackingSession` + `BoundedLocationBuffer` (50 mẫu) + uploader;
`LocationForegroundService` chỉ giữ notification, collector duy nhất là
`DriverTrackingCoordinator`, `START_NOT_STICKY`, go-offline backend-first.

**Navigation.** Compose Navigation type-safe; `RootDestinationResolver` map
`SessionState` → Auth/Rider/Driver graph. Rider 5 tab: Trang chủ, Chuyến đi, Đặt xe
(center), Ưu đãi, Tài khoản. Driver 5 tab: Tổng quan, Chuyến, Tìm khách (center),
Thu nhập, Tài khoản (`ProductionTabs.kt`). Driver chưa duyệt bị chặn ở UI; token vẫn
có `driverApproved=false`, Gateway/Driver/Trip trả 403 `DRIVER_NOT_APPROVED`.

**FCM.** `ToiFirebaseMessagingService` tạo channel, nhận token/message; debug subscribe
topic. `FirebasePushTokenSource` + `PushTokenRegistrationCoordinator` PUT/DELETE
installation; registrar retry 2 lần cho lỗi mạng/5xx/408/429, không retry 400/401/403/409.
Installation id lưu SharedPreferences; token FCM chỉ in-memory, không log.

## 4. Luồng end-to-end

### 4.1 Auth → refresh → logout

```mermaid
sequenceDiagram
  autonumber
  participant A as Android
  participant C as Caddy
  participant I as Identity
  participant DB as identity_db
  A->>C: POST /auth/login
  C->>I: forward
  I->>DB: account + hash + lockout/disabled
  alt MFA bật
    I-->>A: 200 mfaRequired + challenge
  else
    I->>DB: ghi refresh hash (single-use)
    I-->>A: access 15m + refresh 30d
  end
  A->>A: lưu DataStore app-private
  A->>C: API bearer
  C-->>A: 401 access hết hạn
  A->>I: POST /auth/refresh
  I->>DB: conditional revoke cũ + cấp mới
  A->>C: retry đúng một lần
  A->>I: POST /auth/logout (bearer)
  I->>DB: revoke refresh theo sid
  A->>A: xoá token + invalidate lifecycle/recovery
```

- Refresh rotation single-use: update `RevokedAt IS NULL`; hai request đồng thời chỉ
  một thắng. Logout chỉ revoke refresh của `sid`, không revoke mọi session; access đã
  phát vẫn dùng được tới 15 phút ở service chỉ kiểm tra chữ ký.
- `/auth/session` kiểm tra refresh còn sống + account không disabled; 401/disabled
  fail closed; lỗi mạng được dung sai bằng token đã ký, nhưng Driver chưa duyệt vẫn
  fail closed. Không cấu hình Identity → không principal, fail closed.

### 4.2 Quote → create → matching → accept

```mermaid
sequenceDiagram
  autonumber
  participant A as Android Rider
  participant G as Gateway
  participant T as Trip
  participant V as Valhalla
  participant DB as trip_db
  participant Q as RabbitMQ
  participant M as Matching
  participant D as Driver
  A->>G: POST /quotes
  G->>T: forward + Rider
  T->>V: route
  V-->>T: distance/duration
  T->>DB: trip_quotes + routeHash, TTL 5 phút
  T-->>A: quoteId + breakdown
  A->>G: POST /rides + Idempotency-Key + quoteId
  G->>T: forward + Rider
  T->>V: recompute route hash
  T->>DB: validate quote + claim + trip + RideRequested outbox
  T-->>A: 201 snapshot MATCHING
  T->>Q: RideRequested
  Q->>M: matching.intake.v1
  M->>M: S0 → S1 → S2 (1/3/6 km; 5/10/20)
  M->>D: reserve (MatchingService)
  D->>Q: DriverReserved
  Q->>T: consume
  T->>DB: DRIVER_RESERVED + PIN 6 số
  D->>G: GET /driver-offers/current
  D->>G: POST /driver/trips/{id}/accept
  G->>D: accept + session fence + TTL
  D->>Q: DriverAccepted
  Q->>T: consume
  T->>DB: DRIVER_ACCEPTED + AuthorizePayment
```

- Quote là price lock, không reservation. `quoteId` optional; nếu có, CreateRide
  kiểm tra owner, hạn 5 phút, toạ độ, tier/payment/promo, `routeHash`,
  `distanceSource`, `priceVersion`, tính cộng breakdown rồi đóng băng snapshot; nếu
  không có, server pricing lại (`QuoteLockPolicy`, `CreateRideHandler`).
- Idempotency key gắn `(riderId, key)`; fingerprint gồm toạ độ/tier/payment/quoteId/
  promo. Trùng key khác fingerprint → `IDEMPOTENCY_CONFLICT`; replay trả Trip đã commit.
  Partial unique `ux_trips_rider_one_active` là trọng tài cuối.
- Matching chỉ chạy khi `MatchingAdmission:Enabled` ở Trip và Matching; offer TTL
  server-owned (mặc định 30 giây, 1..300), Accept kiểm tra `reservedAt + TTL`.
  PIN tạo ngay khi reservation, không đợi accept.

### 4.3 Arrive → PIN → start → chat → complete → receipt/rating → membership/earnings

```mermaid
sequenceDiagram
  autonumber
  participant D as Android Driver
  participant A as Android Rider
  participant G as Gateway
  participant T as Trip
  participant DB as trip_db
  D->>G: POST /driver/rides/{id}/arrived
  G->>T: forward + Driver approved
  T->>DB: DRIVER_ARRIVED + ArrivedAt
  A->>G: GET /rides/{id}/pickup-challenge
  T-->>A: PIN 6 số (owner-scoped)
  A-->>D: Rider đọc PIN (ngoài API)
  D->>G: POST /driver/rides/{id}/pickup/verify
  T->>DB: assignment/session + fixed-time + lockout
  T->>DB: challenge VERIFIED
  D->>G: POST /driver/rides/{id}/start
  T->>DB: check PIN verified + payment + assignment
  T->>DB: IN_PROGRESS + DriverOperation
  D->>G: POST /rides/{id}/messages
  A->>G: POST /rides/{id}/messages
  D->>G: POST /driver/rides/{id}/complete
  T->>DB: COMPLETED + CapturePayment outbox
  T->>DB: recompute membership cùng transaction
  A->>G: GET /rides/{id}/receipt
  A->>G: POST /rides/{id}/rating
  D->>G: GET /driver/earnings/summary|daily
```

- Arrived là fact Trip-owned; Driver status vẫn `RESERVED`. Verify PIN khoá Trip +
  challenge, fixed-time compare, tối đa 5 lần/15 phút, khoá 15 phút, PIN hạn 30 phút.
- Start yêu cầu `READY_TO_START`, payment authorized, assignment `RESERVED`, PIN
  `VERIFIED` + chưa hết hạn; thiếu PIN trả `412 PICKUP_VERIFICATION_REQUIRED`.
- Complete chỉ từ `IN_PROGRESS`, assignment `ON_TRIP`; ghi terminal, thu hồi PIN,
  stage capture và recompute membership trong cùng giao dịch. Capture fail sau
  completion không rollback chuyến; forward recovery/review.
- Receipt chỉ terminal, trả fare/tip/discount/total/charged/tax/commission/driver net/
  payment status/rating. `chargedMinor` = total khi completed kể cả capture chưa xong.
  Rating một lần/chuyến, 1–5 sao, tip tối đa 10.000.000 minor. Earnings là projection
  gross/tip/tax/commission/net từ Trip, không phải payout.

### 4.4 Chat

```mermaid
sequenceDiagram
  autonumber
  participant A as Android
  participant G as Gateway
  participant T as Trip
  participant DB as trip_db
  A->>G: POST /rides/{id}/messages {body, clientMessageId}
  G->>T: forward bearer
  T->>DB: đọc Trip, role từ rider_id/assigned_driver_id
  alt key đã tồn tại
    T-->>A: 200 replay nếu body giống; 409 nếu khác
  else
    T->>T: rate limit 20/phút/(trip,sender)
    T->>DB: insert message + unique key
    T-->>A: 201 message server
  end
  A->>G: GET /rides/{id}/messages?afterId=
  T->>DB: keyset (created_at,id) + otherRead + unread
  T-->>A: page + nextAfterId
  A->>G: POST /rides/{id}/messages/read
  T->>DB: monotonic upsert read cursor
  T-->>A: receipt + unread
  A->>G: GET /rides/{id}/messages/unread
  T-->>A: unread + lastMessageId
```

Chat mở cho `DRIVER_RESERVED`…`IN_PROGRESS`; terminal trả `CHAT_CLOSED`. Role suy từ
row; người ngoài 404. `clientMessageId` trim, tối đa 64 ký tự; unique partial
`(trip_id, sender_id, client_message_id)`; replay không tiêu thụ rate limit. Read
cursor đơn điệu; unread chỉ đếm message của người kia sau cursor. Rate limit in-process.

## 5. Kiến trúc dữ liệu

| Service | DB / role | Bảng chính | Migration/khởi tạo |
|---|---|---|---|
| Identity | `identity_db` / `identity_app` | `identity_accounts`, `identity_refresh_tokens` | EF `20261126090000_InitialIdentity`, `20261127120000_AccountApprovalAndProfile` |
| Driver | `driver_db` / `driver_app` | `drivers`, `driver_reservation_history`, `driver_session_recoveries`, `driver_runtime_operations`, `driver_outbox` | EF reservation guard/history/outbox/lifecycle/profile |
| Trip | `trip_db` / `trip_app` | `trips`, `ride_create_keys`, `trip_quotes`, `trip_pickup_challenges`, `trip_sagas`, `trip_driver_operations`, `trip_outbox`, `trip_message_receipts`, `trip_ratings`, `rider_memberships`, `trip_chat_messages`, `trip_chat_reads` | EF initial + commercial/arrival/rating/pricing/membership/chat/receipts |
| Matching | `matching_db` / `matching_app` | `matching_rounds`, `matching_attempts`, `matching_inputs`, `matching_receipts`, `matching_stages`, `matching_outbox`, `matching_cancellations` | EF rounds/progressive/outbox/progress-cancel |
| Payment | `payment_db` / `payment_app` | `payment_operations`, `payment_events`, `processed_messages` | SQL `payment-schema.sql`; initializer chỉ Development/Testing |
| Notification | `notification_db` / `notification_app` | `device_registrations`, `notification_inbox`, `notification_jobs`, `notification_deliveries` | SQL `notification-schema.sql`; initializer chỉ Development/Testing |

`infra/postgres/init/01-roles.sh` tạo 6 role/6 DB, `REVOKE CONNECT` khỏi PUBLIC,
`REVOKE CREATE ON SCHEMA public`. Không FK/join xuyên service.

**Điểm dữ liệu then chốt.** `trips` lưu state text canonical, `version` OCC, fare
snapshot đầy đủ, assignment/reservation pair, payment flag, `arrived_at`,
`completed_at`; partial unique `ux_trips_rider_one_active`. `trip_quotes` giữ owner,
toạ độ, tier/payment/promo, breakdown, `route_hash`, `distance_source`, `expires_at`
(TTL 5 phút). `ride_create_keys` PK `(rider_id, key)` + fingerprint; `trip_message_receipts`
PK `message_id` + fingerprint/outcome. `trip_sagas` per `(trip_id, round)` với
`step_version` OCC và key authorize/capture/void; `trip_outbox` có status/retry/payload
jsonb. `trip_pickup_challenges` giữ PIN đã bảo vệ, attempts/lock/expiry, partial unique
một challenge current/Trip. Chat có unique client key + index `(trip_id, created_at, id)`
và read cursor PK `(trip_id, participant_role, participant_id)`. Identity lưu refresh
hash SHA-256, không raw token. Driver có unique reservation, partial unique active trip,
session/lifecycle fence, history immutable, outbox unique theo aggregate version.
Matching có snapshot jsonb, attempt unique reservation + partial unique một unresolved/
winner mỗi round. Payment `operation_key` unique, fingerprint, state; `processed_messages`
PK `(consumer, message_id)`; `payment_events` outbox. Notification inbox dedupe +
jobs per installation + unique active token.

**Redis.** Matching `GEOSEARCH driver:candidates` + metadata `driver:projection:{id}`
để lọc status/freshness/capability; chỉ discovery, không reservation authority. Driver
cập nhật projection sau commit; Redis lỗi thì Matching degraded/503, reservation vẫn
bền PostgreSQL. Redis **không auth**, chỉ mạng `data`; nearby trả projection đã lược
identity/plate/toạ độ thô, chỉ Rider.

**RabbitMQ/outbox/inbox.** Topology `ride.events.v1`/`ride.commands.v1`; queue
`payment.commands.v1`, `notification.events.v1`, `trip.driver.events.v1`,
`trip.matching.events.v1`, `matching.commands.v1`, `matching.intake.v1`,
`matching.cancellation.v1`, `trip.payment.events.v1`, `notification.commands.v1`. Mỗi
queue có `.retry/.dead/.reconcile/.rejected`; critical dùng quorum, non-critical
classic; ACK sau giao dịch inbox. Outbox ghi cùng transaction nghiệp vụ; publisher
confirm; lỗi sau confirm trước mark-sent có thể republish cùng `messageId`
(at-least-once). Inbox Trip/Payment/Notification claim message id + fingerprint trước
xử lý; fingerprint khác là conflict. Không bảo đảm global order; Trip dùng reservation/
round/version fence, release trước reserve được ghi nhận rồi release ngay.

**Nhất quán/retention.** Local transaction + outbox; không 2PC; OCC/version + unique
index là trọng tài cuối; at-least-once, effectively-once nhờ idempotency/inbox;
projection có thể trễ, client refetch canonical. Không thấy job xoá/TTL nghiệp vụ cho
Trip/chat/rating/outbox; PII tăng theo thời gian. Backup 14 daily + 8 weekly; log
Docker 10 MB × 5, log host 14 ngày; backup chứa PII/secret, phải mã hoá offsite.

## 6. Quy tắc miền

### 6.1 Pricing `p1-v1`

| Tier | Base | Km bao gồm | Mỗi km | Mỗi phút | Booking | Minimum |
|---|---:|---:|---:|---:|---:|---:|
| `MOTORBIKE` | 12.000 | 1 | 10.000 | 300 | 2.000 | 20.000 |
| `CAR` | 25.000 | 1 | 15.000 | 500 | 5.000 | 55.000 |
| `LARGE_CAR` | 35.000 | 1 | 20.000 | 700 | 5.000 | 85.000 |

```text
distance = round(max(0, km - includedKm) * perKm)
time     = round(minutes * perMinute)
subtotal = base + distance + time + booking
surge    = round(subtotal * min(surgeBps, maxSurgeBps) / 10000)
rideGross = subtotal + surge
promo    = nếu active và subtotal >= minSubtotal: min(cap, percent/fixed) trên rideGross
afterPromo = max(0, rideGross - promo)
membership = round(afterPromo * membershipBps / 10000), cap, không vượt afterPromo
afterMembership = max(0, afterPromo - membership)
minAdjustment = max(0, minimumFare - afterMembership)
preTax = afterMembership + minAdjustment + toll + parking + waiting
tax = INCLUDED ? round(preTax * VAT / (1 + VAT)) : round(preTax * VAT)
total = INCLUDED ? preTax : preTax + tax
commission = round((total - tax) * commissionRate)
driverNet = max(0, (total - tax) - commission)
```

- Làm tròn một lần từng thành phần, half away from zero; breakdown cộng khớp total.
- Surge mặc định 17:00–19:59 Hà Nội (UTC+7, không DST), +20%, cap +50%; không demand
  signal/client multiplier. Promo `TOI20`/`XEMAY15` là config deployment, một code/chuyến,
  không budget toàn cầu. VAT 8% included; commission 20%; min fare clamp sau promo/
  membership (`PricingEngine.cs`, `PricingOptions.cs`).
- `docs/PRICING-ENGINE.md` §2 vẽ thêm `minAdjustment` trước surge; code không làm vậy.

### 6.2 Quote lock

Quote hợp lệ phải: tồn tại + đúng Rider; `now < expiresAt` (hết hạn `QUOTE_EXPIRED`);
khớp pickup/dropoff (tolerance `1e-9`), tier, payment, promo chuẩn hoá; khớp
`route_hash`/`distance_source` với route tính lại; khớp `price_version` `p1-v1`, có
breakdown khoá và tổng cộng đúng; route lỗi ở Production → `503 ROUTE_UNAVAILABLE`
trước khi ghi. Quote không phải reservation; CreateRide có quote thì đóng băng snapshot,
không re-price; không quote thì pricing lại. Replay idempotency trả Trip đã lưu, không
đọc lại quote (`QuoteLockPolicy`, `CreateRideHandler`).

### 6.3 Membership

- Cửa sổ 30 ngày trượt; chỉ Trip `COMPLETED` và “đã trả” (Payment authorized hoặc
  CASH); loại CANCELLED/MATCH_FAILED; spend là `fare_amount_minor`, không tip.
- Mặc định OR một trong hai ngưỡng; `RequireBothThresholds=true` đòi cả hai.
  SILVER 5 chuyến hoặc 1.000.000đ; GOLD 20 hoặc 5.000.000đ; PLATINUM 50 hoặc
  15.000.000đ. Giảm 3/5/8%, cap 50.000đ/chuyến.
- Thứ tự: subtotal → surge → promo → membership → minimum clamp → toll/parking/waiting
  → VAT; membership không đẩy dưới minimum. Tier do server tính/override config; không
  field tier từ HTTP; `rider_memberships` lưu tier, stats recompute từ Trip.

### 6.4 Driver approval, offer, state machine

- Public Driver register → `approved=false`; Rider → true. Admin tạo/approve bằng
  `X-Identity-Admin-Key`; không audit actor/time. Token mang `driverApproved`; Gateway/
  Driver/Trip từ chối Driver chưa duyệt bằng 403 `DRIVER_NOT_APPROVED`.
- Offer TTL server-owned (mặc định 30 giây, 1..300); Accept kiểm tra `reservedAt + TTL`,
  không tin countdown client; reject/expiry đi cùng con đường release + Trip outcome;
  sweeper xử lý offer bị bỏ quên.
- Driver status: `OFFLINE→AVAILABLE` (go-online cần location hợp lệ), `AVAILABLE→
  RESERVED` (reserve), `RESERVED→AVAILABLE` (release), `RESERVED→ON_TRIP` (start),
  `ON_TRIP→AVAILABLE` (complete). Redis chỉ projection sau commit.

| Từ | Đến | Điều kiện chính |
|---|---|---|
| — | `MATCHING` | CreateRide thành công, Version 1 |
| `MATCHING` | `DRIVER_RESERVED` | Reservation hiện tại, đúng round, chưa assignment |
| `DRIVER_RESERVED` | `DRIVER_ACCEPTED` | Accept đúng `(trip, round, driver, reservation)` |
| `DRIVER_RESERVED` | `MATCHING` | Release exact + round+1 (pre-accept), hoặc guarded release cùng round |
| `DRIVER_ACCEPTED`/`READY_TO_START` | `DRIVER_ARRIVED` | Current assignment; ghi `ArrivedAt` |
| `DRIVER_ACCEPTED`/`DRIVER_ARRIVED` | `READY_TO_START` | Payment authorized đúng assignment/operation key |
| `READY_TO_START`/`DRIVER_ARRIVED` đã authorize | `IN_PROGRESS` | Current assignment + payment; endpoint bổ sung PIN verified |
| `IN_PROGRESS` | `COMPLETED` | Current assignment; terminal vật lý |
| `MATCHING` không assignment | `MATCH_FAILED` | Matching exhausted/no driver |
| Pre-start | `CANCELLED` | Rider cancel; giữ assignment cleanup |
| `DRIVER_ACCEPTED`/`DRIVER_ARRIVED`/`READY_TO_START` | `RECOVERING` | Rescue, tối đa 1 lần/Trip |
| `RECOVERING` | `MATCHING` | Rescue release/void kết luận, round+1 |
| Rescue `DRIVER_RESERVED` | `CANCELLED` | Replacement release, `RESCUE_NO_DRIVER` |

Terminal không quay lại active; same-state là no-op idempotent; `Version` tăng đúng
một lần/mutation thành công, không tăng cho replay/read/reject (`Trip.cs`).

**Race đã thấy:** endpoint Start chỉ nhận `READY_TO_START`, trong khi domain cho phép
start từ `DRIVER_ARRIVED` nếu đã authorize. Nếu payment authorize về trước arrival,
arrival chuyển `READY_TO_START→DRIVER_ARRIVED`; Start sau đó trả `409 START_CONFLICT`.
Cần sửa guard endpoint hoặc cấm arrival sau `READY_TO_START` (`DriverTripEndpoints.cs`).

### 6.5 PIN/challenge

PIN 6 số, CSPRNG, bảo vệ bằng Data Protection; chỉ Rider owner đọc; không có trong
snapshot/SSE/log. Challenge gắn `(trip, round, reservation, driver)`, một current/Trip,
revoke khi assignment đổi/rescue/terminal. Hạn 30 phút; sai 5 lần/15 phút → khoá 15
phút; Start cần `VERIFIED`, chưa hết hạn, đúng assignment. Data Protection key ring
phải persist (volume `tripprotection`); mất key ring thì challenge không giải mã được.

### 6.6 Payment status

| State nội bộ | Wire | Ý nghĩa |
|---|---|---|
| `NotStarted` | `NOT_STARTED` | Chưa gửi provider |
| `Authorizing` | `PENDING` | Đang authorize |
| `Authorized` | `AUTHORIZED` | Giữ tiền thành công (simulator) |
| `AuthFailed` | `AUTH_FAILED` | Từ chối |
| `Voided` | `VOIDED` | Đã void authorization |
| `Capturing`/`CapturePending` | `CAPTURE_PENDING` | Capture chưa kết luận |
| `Captured` | `CAPTURED` | Capture thành công (simulator) |
| `RequiresReview` | `REQUIRES_REVIEW` | UNKNOWN/retry hết bound, cần người xử lý |

Simulator hỗ trợ Success/Decline/Transient503/TimeoutBeforeEffect/TimeoutAfterEffect/
SlowSuccess; effect id deterministic theo operation key. Không provider thật, không
refund/chargeback/payout. Receipt là projection Trip/Payment quan sát được, không sao kê.

### 6.7 Huỷ, rescue, failure

Huỷ trước start giữ assignment để cleanup; Trip trả compensation intent
`DriverReleaseNeeded`/`PaymentVoidNeeded`; cleanup executor retry theo intent bền.
Rescue tối đa 1/Trip; authorization Trip được giữ qua replacement nhưng assignment cũ
phải release/void kết luận trước round mới. Completion terminal vật lý: capture fail
sau completion không rollback; Payment forward recovery/`REQUIRES_REVIEW`.
Notification/SSE fail không đổi Trip/Driver/Payment. “UNKNOWN” là trạng thái thật:
không suy ra failure, không replay mù, phải reconcile canonical.

## 7. Bảo mật

- **JWT:** HS256, issuer/audience/key từ config, key ≥32 byte, `ClockSkew=0`, chỉ
  HS256. Access claim `sub`, `role`, `driverApproved`, `jti`, `sid`; service token
  `sub` + role TripService/DriverService/MatchingService, không `sid`. Access 15 phút,
  refresh 30 ngày (cấu hình 1..60 phút/1..90 ngày). `subject` phải đúng một, ≤128 ký tự;
  service policy yêu cầu đúng role + đúng subject cấu hình (`BearerBaseline`,
  `RuntimeAuthentication`).
- **Refresh/logout:** raw refresh chỉ trả một lần; server lưu hash SHA-256; rotation
  transaction + update điều kiện `RevokedAt IS NULL`; token cũ revoke trước cấp mới.
  Logout revoke refresh theo `sid`, idempotent 204. Access đã phát không bị revoke ngay;
  service khác không gọi Identity mỗi request, nên access sống tới 15 phút sau logout.
- **Admin/duyệt Driver:** `/auth/accounts*` bảo vệ bằng header tĩnh
  `X-Identity-Admin-Key` (≥16 ký tự); không admin role/JWT riêng, không audit, không
  UI. Gateway forward header cho `/auth` public; Caddy expose `/auth/*`. Ai có key tạo/
  duyệt/khoá tài khoản được; chưa có WAF/rate limit edge.
- **Rate limit/lockout:** login 5 lần sai/15 phút theo account+IP (in-process); register
  10 request/phút/IP; PIN 5 lần/15 phút, khoá 15 phút (DB); chat 20 tin/phút/(trip,sender)
  (in-process). Gateway **không** rate limit toàn cục; routing không quota. Multi-replica
  sẽ có budget riêng nếu không chuyển store chung (`LoginAttemptLimiter`,
  `TripChatRateLimiter`, `PickupPinAttemptPolicy`).
- **Ownership:** Trip/Rider đọc foreign → 404; Driver command sai assignment/session →
  403/409/404; chat ngoài participant → 404; SSE kiểm tra owner trước byte đầu; quote
  owner + expiry + route hash; Driver location/profile chỉ qua internal token.
- **Secret/internal token:** secret trong `.env`/`.env.prod` 0600, keystore ngoài repo,
  FCM service account mount read-only, TLS ngoài repo; không commit. Service token HS256
  90 ngày, không refresh; rotate script + recreate Trip/Driver/Matching. Identity signing
  key rotate làm mất hiệu lực mọi access/refresh/service token. `.gitignore` chưa phủ
  `service-account*.json`, `access-token*`, `*.pem`, `*.key`.
- **Giới hạn:** shared HS256 không kid/JWKS/auto-rotation; lộ key = mint token; service
  token dài hạn; access sống sau logout; token Android không Keystore; Redis không auth;
  RabbitMQ plaintext; Valhalla không auth; Docker socket = root; admin static key/không
  audit; payment simulator; chưa retention/PII purge.

## 8. Realtime và thông báo

**SSE.** `GET /rides/{tripId}/events` (Rider) và `GET /driver/rides/{tripId}/events`
(Driver); bearer + owner/assignment, 401/403/404 trước stream. Payload `snapshot`
(`TripSnapshotDto`) và `heartbeat` `{}`. Server đọc row mỗi 1 giây, chỉ phát khi
`statusVersion` đổi; heartbeat 15 giây; đóng sau 10 phút/terminal/row không visible.
Không `Last-Event-ID`/buffer; reconnect đọc snapshot mới. Gateway không buffer, flush
từng chunk, idle timeout 10 phút; Caddy `flush_interval -1`, read/write timeout 0 cho
SSE. SSE là hint, không event log; mỗi connection 1 DB read/giây, không connection cap.

**Polling fallback.** Active trip 3 giây khi `STARTED`; chat 2 giây khi visible; unread
badge 5 giây; Driver home refetch khi RESUME/manual; offer countdown chỉ hiển thị,
server quyết expiry. Android SSE reconnect 1→15 giây, polling vẫn chạy song song.

**Chat read receipt.** Chỉ mark-read khi screen visible và newest id đổi; cursor đơn
điệu, `lastReadAt` không bị id cũ ghi đè; unread chỉ message người kia sau cursor.
Không push khi đối phương đọc; thấy ở poll/read kế tiếp.

**FCM.** Registration `PUT/DELETE /notifications/installations/{installation}`; token
tối đa 4096 ký tự; active token unique; PUT chỉ update cùng account hoặc installation
inactive, khác account → 409 `REGISTRATION_CONFLICT`. Intake `notification.requested`
→ `notification_inbox` dedupe `(notificationId, fingerprint)` → job cho mọi
registration active; không device thì không job. Delivery `FOR UPDATE SKIP LOCKED`,
FCM HTTP v1 data-only; `Delivered` hoặc retry tối đa 3 lần (30 giây/lần); `UNREGISTERED`
→ deactivate token; lỗi cấu hình/5xx/429 retry; hết bound `PermanentFailure`. Credential
service account mint/cache OAuth hoặc file access token; timeout 10 giây; không log token.

**Giới hạn giao nhận.** FCM không bảo đảm giao/thời điểm; app kill/Doze có thể không
nhận. Backend-origin **chưa chứng minh** (mới có topic/client rendering). `FcmSender`
gửi data-only; `ToiFirebaseMessagingService.onMessageReceived` bỏ qua nếu
`message.notification == null`, nên payload backend-origin không tự hiện notification.
`onNewToken` chỉ cập nhật store; chưa thấy caller `onTokenRefresh` khi token đổi giữa
phiên; token mới chỉ được gửi ở lần `register()` kế tiếp. Không deep link; chat không
push/WebSocket.

## 9. Triển khai và vận hành

- **Topology:** Oracle Always Free Ampere A1 2 OCPU/12 GB hoặc PC; Ubuntu 24.04;
  Docker + Compose; systemd `toi-prod`. Caddy 2.10.2 public 80/443, Let's Encrypt,
  DuckDNS; Cloudflare Tunnel thay thế khi không mở cổng (outbound-only, named tunnel
  cần domain). Production 12 service: PostgreSQL 18.6, Redis 8.10.2, RabbitMQ 4.3.6,
  Gateway, Trip, Driver, Matching, Payment, Identity, Notification, Valhalla, Caddy
  (`deploy/prod/compose.yaml`).
- Chỉ Caddy publish host port. `app`/`data` network `internal: true`; `edge` chỉ Caddy
  ACME + Notification FCM egress. Internal TLS Caddy 8443-8450, cert SAN `tls`, service
  trust CA qua `SSL_CERT_FILE`; production code từ chối URL HTTP thường.
- Port: 80/443 Caddy public; 5432/6379/5672/15672 data-only; 8002 Valhalla app-only;
  8080 backend container app-only; 8443-8450 Caddy internal app-only. Local compose
  publish loopback: Postgres 5432, Redis 6379, Rabbit 5672/15672, Gateway 8080, Identity
  8081, Driver 8082, Trip 8083, Matching 8084, Payment 8085; Notification không port.
- **Compose:** `compose.yaml` base local; `compose.integration.yaml` bật messaging/
  matching intake/service token/Gateway Services; `compose.demo.yaml` demo UI;
  `compose.notification.yaml` registration/messaging; `deploy/prod/compose.yaml`
  production. Base Gateway thiếu `Services__*` → route mobile 503; phải dùng overlay.
- **Migration:** Identity/Trip/Driver/Matching dùng EF; `DatabaseMigrate:OnStartup`
  bật trong production. Trip message worker gọi `MigrateAsync` khi kết nối broker, nên
  Trip có thể migrate dù flag tắt nếu Messaging bật. Payment/Notification dùng SQL
  initializer nhưng **bỏ qua ngoài Development/Testing**; production compose không có
  bước `psql` tạo schema — first boot cần chuẩn bị thủ công hoặc bổ sung job migrate.
- **Backup/restore/healthcheck:** backup 6 DB + globals + Caddy state + Rabbit
  definitions + compose/Caddyfile/.env.prod + SHA256; 14 daily/8 weekly, cron 03:15;
  archive 0600. Restore mặc định drill disposable; in-place cần `--in-place
  --confirm-production`, dừng app, drop/recreate 6 DB, restore, start; Caddy chỉ với
  `--with-caddy`. Healthcheck container/internal/public HTTPS/cert/disk/backup age.
  Health không sâu: Identity/Gateway ready luôn 200; Driver/Matching ready chủ yếu
  config; Trip kiểm tra consumer; Payment query DB; Notification heartbeat file.
- **Token rotation:** service token 90 ngày, mint lại + recreate Trip/Driver/Matching;
  không refresh. Identity signing key rotate maintenance window, mọi token cũ mất hiệu
  lực, recreate tất cả. Caddyfile reload không downtime; secret paths 0600, FCM/TLS/
  keystore ngoài repo.
- **Observability:** OTel trace/metrics qua `OTEL_EXPORTER_OTLP_ENDPOINT`; profile
  `obs` có Collector/Jaeger/Prometheus/Grafana loopback, Collector OTLP 4317/4318 →
  Jaeger + Prometheus. Trace có `traceparent`/`X-Correlation-Id`; outbox giữ trace.
  Log Docker json-file 10 MB × 5; host rotate 14 ngày. Production compose đặt endpoint
  rỗng; không alerting/SLO tự động.
- **Failure:** PostgreSQL down → endpoint 5xx/503, SSE abort, Payment ready 503. Redis
  down → Matching degraded/503, reservation vẫn DB. Rabbit down → Trip/Matching/Payment
  ready 503, outbox pending, Notification fault. Valhalla down → pricing
  `ROUTE_UNAVAILABLE`, routing 503/504. Identity down → login/refresh fail, access cũ
  còn hạn. FCM down → retry rồi permanent failure, refetch vẫn fallback. Caddy down →
  mất public edge. Host loss → mất toàn bộ, phải restore; không HA. Android process
  death → DataStore/recovery/startup reconcile, chưa có device E2E.

## 10. Chiến lược kiểm thử

| Lớp | Phạm vi | Công cụ | Không chứng minh |
|---|---|---|---|
| Unit domain/JVM | Pricing, quote lock, membership, FSM, policy, mapper, ViewModel | xUnit/JUnit, coroutine test, fake | DB/OCC/broker/OS |
| Integration service | DB constraint/OCC, migration, outbox/inbox, auth, idempotency | WebApplicationFactory + PostgreSQL/Testcontainers; Rabbit/Redis Testcontainers | Thiết bị thật |
| API E2E | Login/refresh/logout, admin approve, quote/promo, create/offer/accept/arrive/PIN/start/chat/complete/receipt/earnings/membership | `scripts/e2e/toi_pilot_e2e.py` qua Gateway | Device E2E |
| Android connected | Compose semantics, navigation, permission, FGS, recreation, accessibility | `:presentation:connectedDebugAndroidTest`, `:app:connectedDebugAndroidTest` | Distributed contention |
| Two-device E2E | Rider + Driver + backend thật, no adb/USB | `docs/E2E-PILOT-CHECKLIST.md` | Chưa có biên bản |
| Static/config | Compose config, Caddy validate, migration model, boundary | `docker compose config`, `caddy validate`, test | Runtime |

**Số liệu đã ghi nhận (baseline v1.1.0, không phải rerun cây merge hiện tại):**
Android JVM **802/802** (app 28, data 246, domain 62, presentation 466); presentation
connected **197/197** head `e9a0d7a`; app connected **6/6**; backend Release build 0
lỗi/17 warning; backend Testcontainers **1168/1177** với 9 lỗi `/bin/sh` trên Windows;
Identity demo 10/10, offer 10/10, FCM 13/13; API-level lifecycle create→reserve→accept→
PIN→start→complete. Nguồn: `README.md`, `docs/INTEGRATION-2026-11-26-V1.1.0.md`,
`docs/DEMO-PRESENTATION.md`, `docs/DEMO-READINESS-2026-11-26.md`. Device/two-device E2E,
Production Identity, FCM backend-origin và deploy stack **chưa có biên bản**.

**Fail/blocked đã biết:** 9 backend Testcontainers fail thuộc `/bin/sh` trên Windows
(không phải logic nghiệp vụ); GitHub Actions billing-blocked, không CI xanh; Android
chưa rerun post-merge; device E2E chưa có; iOS chưa build/sign; R8 đang tắt, full runtime
acceptance chưa có; Payment/Notification production schema chưa có migration. Lưu ý
`docs/DEMO-READINESS` ghi JVM **763/763** (baseline cũ), khác 802/802 trong README;
không dùng số nào làm “current pass” nếu không có receipt mới.

## 11. Tradeoff kiến trúc / ADR

| Quyết định | Lý do | Hệ quả |
|---|---|---|
| **Monorepo, nhiều microservice deploy độc lập** | Chia ownership theo năng lực; chung contract/test; một repo Android + backend | Build/test lớn; boundary dễ bị xâm phạm; pilot chấp nhận |
| **Mỗi service một PostgreSQL DB/role** | Cưỡng chế ownership, không join xuyên service, cô lập lỗi | Không transaction xuyên service; phải outbox/projection; vận hành 6 DB |
| **Gateway mỏng + owner kiểm tra quyền** | Edge đơn giản, owner giữ policy nghiệp vụ | Gateway/service phải cùng cập nhật policy; lặp code; không BFF |
| **Đồng bộ cho lệnh, async cho trạng thái** | Trả kết quả rõ; giảm coupling; saga bền | Event trễ/duplicate; client refetch; at-least-once |
| **Outbox/inbox thay 2PC** | Không 2PC; bảo đảm không mất thay vì đúng ngay | Cần idempotency/fingerprint; dead/review khi hết retry |
| **SSE + polling thay WebSocket** | HTTP/proxy đơn giản; một chiều đủ snapshot; Caddy/OkHttp dễ | Không bidirectional/replay; 1 DB read/giây/connection; chat vẫn poll |
| **Server pricing + quote lock** | Giá công bằng/audit; client không sửa | Phụ thuộc Valhalla; TTL/route hash làm flow phức tạp |
| **Một APK, role từ server** | Giảm phân phối; UI/role gate theo token | Token Driver cần claim phiên; release chứa cả hai luồng |
| **Manual DI** | Minh bạch, không codegen, kiểm soát release/debug | Wiring dài; dễ quên repository (đã có case route) |
| **Redis chỉ projection** | Matching nhanh; Redis lỗi không mất reservation | Redis không auth; projection cũ; phải rebuild |
| **Zero-cost một host** | Không phí cố định; đủ pilot | Không HA/SLA; Oracle idle reclaim; backup/restore là đường sống |
| **Payment simulator** | Tránh provider/PCI trong pilot | Không tiền thật; receipt/earnings chỉ projection |
| **FCM là hint** | Tách notification khỏi correctness | Không bảo đảm giao; backend-origin/deep link chưa xong |

## 12. Khoảng trống và rủi ro

### 12.1 Gap kỹ thuật ưu tiên

| # | Gap | Bằng chứng / tác động |
|---|---|---|
| 1 | **Chưa có E2E hai thiết bị/no-adb** | README/checklist nói rõ; API-level không thay device E2E; không được coi production-ready |
| 2 | **Identity token thiếu claim phiên Driver** | `IdentityTokenService` chỉ phát sub/role/driverApproved/jti/sid; Driver accept/start và Trip PIN verify cần `driver_session_epoch`/`driver_session_id`; token login thường không qua được lệnh Driver (`scripts/e2e/README.md`) |
| 3 | **Start guard vs arrival race** | Endpoint Start chỉ nhận `READY_TO_START`; arrival từ `READY_TO_START` tạo `DRIVER_ARRIVED`; payment authorize trước arrival làm Start 409. Domain cho phép `DRIVER_ARRIVED` đã authorize nên guard lệch |
| 4 | **Payment/Notification schema Production** | SQL initializer bỏ qua ngoài Development/Testing; production compose không chạy `psql` schema; first boot có thể thiếu bảng: Payment health 503, Notification `/health/live` vẫn xanh nhưng worker/job lỗi |
| 5 | **FCM backend-origin data-only** | `FcmSender` gửi data; Android bỏ qua message không có `notification`; chưa có biên bản giao từ worker |
| 6 | **SSE 10 giây < heartbeat 15 giây** | Client dùng chung read timeout 10 giây; stream có thể reconnect trước heartbeat |
| 7 | **SSE không replay/không push khi version không đổi** | Không `Last-Event-ID`; verify PIN không bump Trip version; phải poll/refetch |
| 8 | **Rate limit/lockout in-process** | Login/chat mỗi replica một budget; Gateway không rate limit; Caddy không WAF |
| 9 | **Shared HS256, không rotation/kid/JWKS** | Lộ key = mint token; access sống 15 phút sau logout; service token 90 ngày |
| 10 | **Admin API public edge, static key, không audit** | Caddy `/auth/*` + Gateway forward header; không UI/audit; key lộ = account takeover |
| 11 | **Token Android không mã hoá** | DataStore app-private, không Keystore; root/backup có thể đọc |
| 12 | **FCM token refresh chưa nối coordinator** | `onNewToken` chỉ update store; chưa caller `onTokenRefresh`; token đổi giữa phiên chưa PUT |
| 13 | **Payment simulator/receipt “charged”** | Không tiền thật; `chargedMinor` = total khi completed dù capture chưa xong; không refund/payout |
| 14 | **Không retention/PII purge** | Không job xoá Trip/chat/rating/outbox; backup chứa PII/secret; `.gitignore` thiếu mẫu service-account/access-token/pem/key |
| 15 | **Single host, chưa chạy stack/restore drill** | Không HA; Oracle idle reclaim; deploy docs chỉ validate config |
| 16 | **Health/observability chưa sâu** | Identity/Gateway ready luôn 200; Driver/Matching ready chủ yếu config; production không collector/alerting |
| 17 | **Release R8 tắt, URL/APK chưa xác nhận** | `isMinifyEnabled=false`; audit trước ghi Quick Tunnel/demo constants; README vẫn mở gate release |
| 18 | **Gateway thiếu route Trip `/driver/ratings/summary`** | Catch-all `/driver/{**path}` đẩy sang Driver; endpoint Trip không tới được qua edge. TỚI debug demo gọi route này trong `ToiBackendClient.kt` |
| 19 | **Tài liệu lệch code** | Xem 12.2; dễ claim sai nếu đọc docs cũ |

### 12.2 Lệch tài liệu đã phát hiện

| Tài liệu | Nội dung lệch | Code hiện tại |
|---|---|---|
| `README.md` | “`quoteId` không được CreateRide chấp nhận; quote không phải price lock” | `CreateRideBody.QuoteId` được nhận; `QuoteLockPolicy` khoá/đóng băng quote; chỉ `Guid.Empty` bị từ chối |
| `TripDbContext.cs` comment | “Quote chỉ advisory, không bao giờ là price lock” | `quote-v2` + `QuoteLockPolicy` là price lock thực |
| `docs/PRICING-ENGINE.md` §2 | Có `minAdjustment` trước surge | `PricingEngine` chỉ clamp min sau promo/membership |
| `docs/MEMBERSHIP.md` | “Android/UI chưa nối” | Có `MembershipRepository`, `RiderAccountMembershipCard`, `RiderMembershipViewModel` |
| `docs/TRIP-CHAT.md` | “Backend only; không thay đổi Gateway/Android” | Có Gateway `/rides` route, Android chat repository/screen/VM |
| `docs/fcm-client-plan.md` (phần dưới) | “Chưa có Firebase client/dependency” | Có `ToiFirebaseMessagingService`, Firebase BOM/messaging, token coordinator |
| `deploy/prod/README.md` | Gateway “owns rate limiting”; “Database migrations run on startup” | Gateway không rate limit; Payment/Notification SQL initializer bỏ qua Production |
| `docs/DEMO-READINESS` | Chưa có quote/receipt/rating/earnings/SSE | Code đã có; tài liệu là snapshot cũ |
| Baseline test | `763/763` (DEMO-READINESS) vs `802/802` (README) | Hai baseline khác nhau; không có rerun post-merge |

### 12.3 Rủi ro chấp nhận cho pilot

Không HA/SLA; mất host phải restore. Không thanh toán thật/KYC/payout; cash thu ngoài
app. Không admin console/audit; duyệt Driver bằng HTTP/DB. Không rate limit/WAF toàn
edge; admin key là tuyến phòng thủ chính. Redis/Rabbit/Valhalla tin cậy trong mạng nội
bộ. Chat/notification/realtime chỉ đủ demo: chat polling, FCM hint, SSE không replay.
Các tuyên bố “production-ready”, “E2E pass”, “FCM backend-origin pass” chỉ nên đưa ra
sau khi có biên bản mới tương ứng.
