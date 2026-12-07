# 06 — Kiến trúc và công nghệ hệ thống TỚI

> **Ngày:** 2026-11-27. **Phạm vi:** worktree `leader-ui-v2-toi`, nhánh `main`.
> **Loại tài liệu:** tổng hợp kiến trúc/công nghệ sau loạt 05A–05D; không phải biên bản kiểm thử.
> **Cách đọc:** mọi phát biểu “theo code” là đọc thấy trong mã/cấu hình, **không** khẳng định đã chạy E2E.
> Tài liệu này không chạy Docker, adb, build hay test; không sửa mã nguồn và không sửa tài liệu cũ.
> Khi `docs/00` hoặc `docs/02` (target/contract) khác code hiện tại, tài liệu ghi **code** và nêu lệch ở §7.2.

TỚI là pilot gọi xe hai chiều cho Hà Nội: **một APK Android** cho Rider và Driver, backend .NET nhiều service, giá VND theo bảng `p1-v1`, khu vực `HANOI`, UI chỉ dùng tiền mặt. Android gửi lệnh và hiển thị trạng thái; backend giữ sự thật nghiệp vụ. Payment là simulator, Driver phải được duyệt, hạ tầng mục tiêu là một host zero-cost không HA/SLA (`docs/SYSTEM-OVERVIEW.md` §2, §6; `docs/ARCHITECTURE-TECHNICAL.md` §1).

---

## 1. Bối cảnh hệ thống, actor, dịch vụ ngoài và ranh giới tin cậy

### 1.1 Phạm vi và nguyên tắc nền

- **Trong phạm vi:** đăng ký/đăng nhập, quote/price lock, tạo chuyến, matching tăng dần, offer/accept, arrival, PIN, start/complete, chat, receipt/rating, membership, earnings; Driver go-online/offline, vị trí, session recovery; deploy zero-cost.
- **Ngoài phạm vi:** thanh toán thật, refund/chargeback, payout, KYC/OCR, bảo hiểm, đặt xe hẹn giờ, nhiều điểm dừng, SOS/chia sẻ, notification center đầy đủ, phát hành iOS (`docs/00-product-scope-flows.md` §1, §3.6; `docs/SYSTEM-OVERVIEW.md` §1).
- **Nguyên tắc bất biến:**
  1. Server sở hữu FSM chuyến, giá đã chốt, assignment, reservation, Payment và PIN.
  2. Android/FCM/SSE/bản đồ/countdown chỉ là **tín hiệu**, không phải authority; client phải đọc lại trạng thái chuẩn.
  3. Mọi lệnh có tác dụng phụ dùng danh tính logic ổn định; timeout là `UNKNOWN`, không phải `FAILED`.
  4. Thiếu cấu hình/credential thì **fail closed**, không tạo principal/token giả.
  5. Không join/không FK xuyên service; mỗi service một DB/role.

### 1.2 Actor

| Actor | Quyền chính | Ràng buộc/điểm chặn |
|---|---|---|
| **Rider** | Đăng ký/đăng nhập, quote, tạo/huỷ chuyến trước start, xem PIN, chat, receipt/rating, membership/lịch sử | Chỉ thấy chuyến/quote của mình; không tự đặt giá/tier; một chuyến active tại một thời điểm |
| **Driver** | Đăng nhập, go-online/offline, gửi vị trí, offer, accept/reject, arrived, verify PIN, start/complete, chat, earnings | Phải có claim `driverApproved=true` và phiên Driver hiện hành; chỉ thao tác trên assignment hiện tại |
| **Admin/ops** | Tạo/duyệt/khoá tài khoản, duyệt Driver, backup/restore/healthcheck, rotate secret | Header tĩnh `X-Identity-Admin-Key`; **chưa có UI admin, audit actor/time, KYC**; key lộ = chiếm tài khoản |

Nguồn: `backend/src/Services/Identity/IdentityEndpoints.cs`, `backend/src/BuildingBlocks/Security/DriverApproval.cs`, `docs/ARCHITECTURE-TECHNICAL.md` §1.1.

### 1.3 Dịch vụ ngoài

| Hệ thống | Vai trò | Rủi ro/giới hạn theo code |
|---|---|---|
| **OpenStreetMap / Nominatim** | Tìm/reverse địa chỉ từ Android | Dịch vụ công cộng, không SLA; giới hạn Việt Nam, 5 kết quả, timeout 5 giây; lỗi không được thay bằng toạ độ bịa (`PlaceGeocoder.kt`) |
| **OpenFreeMap** | Vector tile cho MapLibre, style positron | Công cộng, không API key; lỗi chỉ ảnh hưởng hiển thị, không đổi assignment (`RideMapStyle.kt`) |
| **Valhalla** | Route/matrix/trace OSM Việt Nam; Trip pricing và Gateway `/routing/*` | Self-hosted, **không auth/TLS riêng**, không public; pricing Production fail closed nếu route lỗi (`ValhallaRouteClient`, `RoutingRoutes.cs`) |
| **FCM** | Tín hiệu cập nhật chuyến/thanh toán | Free, không bảo đảm giao/thời điểm; chỉ là hint, client phải refetch (`FcmSender.cs`, `docs/fcm-client-plan.md`) |
| **DuckDNS** | DNS động cho IP công cộng | Phụ thuộc bên thứ ba; mất DNS làm mất edge |
| **Cloudflare Tunnel** | Đường ra cho PC/CGNAT, không mở 80/443 | Named tunnel cần domain; Quick Tunnel ephemeral, không hợp release (`deploy/prod/Caddyfile`) |
| **Let's Encrypt** | TLS công khai do Caddy tự cấp/gia hạn | Rate limit cấp cert; cert hết hạn làm mất edge |

### 1.4 Ranh giới tin cậy

| Ranh giới | Kiểm soát hiện có | Giới hạn cần nhớ |
|---|---|---|
| **Thiết bị → edge** | HTTPS qua Caddy; bearer JWT; HSTS, CSP deny-by-default, `X-Frame-Options: DENY`, body tối đa 2 MB (`deploy/prod/Caddyfile`) | Token Android lưu DataStore thường, **không Keystore/EncryptedSharedPreferences**; root/backup thiết bị có thể đọc |
| **Edge → dịch vụ** | Chỉ Caddy mở 80/443; backend không publish cổng; Caddy đưa `/auth/*` thẳng Identity, `/notifications/*` thẳng Notification, còn lại qua Gateway | Caddy **không WAF/rate-limit toàn cục**; Gateway cũng không rate limit |
| **Dịch vụ ↔ dịch vụ** | HS256 service token + role + subject cố định; Caddy TLS nội bộ 8443–8450; Production từ chối URL HTTP thường | Dùng chung signing key; service token dài hạn 90 ngày, không refresh; Valhalla nội bộ là HTTP không auth |
| **Dữ liệu** | 6 DB/6 role, `REVOKE CONNECT` khỏi PUBLIC; Redis/RabbitMQ chỉ mạng `data` | Redis **không auth**; RabbitMQ plaintext trong Docker; backup chứa PII/secret |
| **Vận hành** | Admin key tĩnh; secret trong `.env`/`.env.prod` mode 0600; FCM service account mount read-only; TLS ngoài repo | Không audit admin; `.gitignore` chưa phủ hết mẫu `service-account*.json`, `access-token*`, `*.pem`, `*.key` |

Nguồn: `deploy/prod/Caddyfile`, `deploy/prod/compose.yaml`, `infra/postgres/init/01-roles.sh`, `backend/src/BuildingBlocks/Security/RuntimeAuthentication.cs`, `docs/ARCHITECTURE-TECHNICAL.md` §1.3, §7.

---

## 2. Kiến trúc container/dịch vụ

### 2.1 Sơ đồ container

```mermaid
flowchart TB
  subgraph Client["Thiết bị Android"]
    A["Một APK<br/>Rider + Driver"]
  end

  subgraph Edge["Edge công khai"]
    C["Caddy public<br/>80/443 · TLS · HSTS"]
    CT["Caddy internal TLS<br/>8443–8450 · SAN tls"]
  end

  subgraph App["app network — internal"]
    G["Gateway<br/>reverse proxy mỏng"]
    I["Identity"]
    T["Trip"]
    D["Driver"]
    M["Matching"]
    P["Payment"]
    N["Notification"]
    V["Valhalla"]
  end

  subgraph Data["data network — internal"]
    PG[("PostgreSQL<br/>6 DB / 6 role")]
    R[("Redis<br/>GEO projection")]
    Q[("RabbitMQ<br/>ride.*.v1")]
  end

  X1["Nominatim / OSM"]
  X2["OpenFreeMap tiles"]
  X3["FCM"]
  X4["DuckDNS / Cloudflare Tunnel"]

  A -->|HTTPS + JWT| C
  A -.->|tìm/reverse địa chỉ| X1
  A -.->|vector tile| X2
  C -->|/auth/*| I
  C -->|/notifications/*| N
  C -->|REST + SSE| G
  G -->|TLS nội bộ 844x| CT
  CT --> T
  CT --> D
  CT --> M
  CT --> I
  CT --> P
  CT --> V
  T -->|pricing HTTP nội bộ| V
  T -->|assignment/session| D
  M -->|reserve/start| D
  M -->|candidate/start gate| T
  T --> PG
  I --> PG
  D --> PG
  M --> PG
  P --> PG
  N --> PG
  D --> R
  M --> R
  T --> Q
  D --> Q
  M --> Q
  P --> Q
  N --> Q
  N -->|FCM HTTP v1| X3
  C -.->|ACME/DNS| X4
```

Sơ đồ phản ánh `deploy/prod/compose.yaml`: Caddy là service duy nhất publish host port; `app`/`data` là network `internal: true`; Notification join thêm `edge` để có egress FCM. Local compose dùng HTTP loopback và không có Caddy/Valhalla trong stack cơ bản.

### 2.2 Trách nhiệm, dữ liệu, API/event

| Thành phần | Trách nhiệm chính | Dữ liệu sở hữu | API/event/auth |
|---|---|---|---|
| **Gateway** | Edge mỏng: bearer auth, allowlist path, proxy REST/SSE, routing cache; **không DB** | Không sở hữu dữ liệu; cache routing in-memory | `/auth`, `/rides*`, `/quotes`, `/membership/me`, `/pricing/tiers`, `/driver/**`, `/driver-offers/current`, `/nearby-drivers`, `/notifications`, `/routing/*`, `/rides/*/events`; **không phát event**. Public `/auth`; Rider/Driver policy thô; Driver phải approved (`MobileAuthorityRoutes.cs`) |
| **Identity** | Tài khoản, login/refresh/logout/session, MFA TOTP backend, duyệt/khoá tài khoản, lockout | `identity_db`: `identity_accounts`, `identity_refresh_tokens` | `/auth/*`; không event. Public login/register (register rate limit); bearer session/logout; admin header |
| **Trip** | FSM chuyến, quote lock, pricing/promo, membership, chat, receipt/rating, earnings, saga/outbox, PIN | `trip_db`: trips, quote, create key, challenge, saga, driver ops, outbox, receipt, rating, membership, chat | `/rides`, `/quotes`, `/membership/me`, `/pricing/tiers`, receipt/rating/messages/PIN/driver-rides/offers/earnings. Phát `RideRequested`, `MatchingCancellationRequested`, `Authorize/Capture/VoidPayment`, `NotificationRequested`; nhận `Driver*`, `Matching*`, `Payment*`. Rider/Driver + internal service |
| **Driver** | Availability, vị trí, reservation, accept, session recovery, start/complete, profile | `driver_db`: drivers, reservation history, session recoveries, runtime operations, outbox | `/driver/state`, `/driver/location`, `/driver/go-online`, `/driver/go-offline`, `/driver/session-recoveries`, `/driver/trips/{id}/accept`; internal assignment/location/profile/reserve/release/start/complete. Phát `Driver*`; internal Trip/Matching |
| **Matching** | Progressive matching, Redis GEO, reservation dispatch, nearby read-only | `matching_db`: rounds, attempts, inputs, receipts, stages, outbox, cancellations; Redis projection | `/nearby-drivers` (Rider); internal reserve/start. Nhận `ride.requested`/`ride.matching-cancelled`; phát `Matching*` và replacement `RideRequested`. Rider hoặc service |
| **Payment** | Simulator authorize/capture/void, operation ledger, outbox/inbox | `payment_db`: operations, events, processed messages | Không API public; `/dev/payment/*` chỉ Development. Nhận `Authorize/Capture/VoidPayment`; phát `Payment*` |
| **Notification** | FCM registration, inbox dedupe, delivery jobs, FCM send | `notification_db`: registrations, inbox, jobs, deliveries | `PUT/DELETE /notifications/installations/{id}`. Nhận `notification.requested`; Rider/Driver cho registration |
| **PostgreSQL** | Trạng thái bền vững, OCC, unique, outbox/inbox | 6 DB/role: `identity_db`, `driver_db`, `trip_db`, `matching_db`, `payment_db`, `notification_db` | Role riêng, không cross-grant; không FK xuyên service (`01-roles.sh`) |
| **Redis** | Projection GEO/trạng thái Driver cho Matching | `driver:candidates`, `driver:projection:{id}`; rebuildable | **Không auth**, chỉ mạng `data`; không phải reservation authority (`RedisProjectionFunction.cs`) |
| **RabbitMQ** | Command/event bus, retry/dead/reconcile | `ride.events.v1`, `ride.commands.v1`; queue theo owner | Plaintext trong Docker; publisher confirm + manual ACK (`RabbitTopologyV1.cs`) |
| **Valhalla** | Route/matrix/trace | Tile OSM ngoài repo, mount read-only | HTTP nội bộ 8002; **không auth/TLS riêng**; Gateway qua Caddy 8450, Trip pricing gọi trực tiếp |
| **Caddy** | Public TLS/ACME, `/auth`, `/notifications`, SSE, internal TLS | Cert state volume `caddydata` | Public 80/443; internal 8443–8450; security headers; body 2 MB; không WAF |

### 2.3 Công nghệ nền

| Lớp | Phiên bản/cấu hình đang có |
|---|---|
| Backend | `net10.0`; ASP.NET Core; EF Core 10.0.12; Npgsql 10.0.3; RabbitMQ.Client 7.2.1; OTel 1.17.0 (`backend/Directory.Packages.props`) |
| Stateful | PostgreSQL **18.6**, Redis **8.10.2**, RabbitMQ **4.3.6-management** (`compose.yaml`, `deploy/prod/compose.yaml`) |
| Edge | Caddy **2.10.2-alpine**, Let's Encrypt, internal CA cho 8443–8450 |
| Android | `compileSdk 37`, `targetSdk 36`, `minSdk 26`, JVM 17; Compose BOM 2026.09.00; Navigation Compose; Retrofit 3.0.0; OkHttp 4.12.0; MapLibre Compose 0.20.0; Firebase BOM 35.2.0 (`android/app/build.gradle.kts`, `android/gradle/libs.versions.toml`) |

### 2.4 Ranh giới đồng bộ/bất đồng bộ

- **Đồng bộ:** Gateway → owner (deadline 10 giây); Trip → Driver authority; Matching → Trip/Driver; Trip → Valhalla pricing (2 giây mặc định, production 3 giây); Gateway → Valhalla routing (7 giây). Các call này có kết quả rõ/`UNKNOWN` và không tự retry mù (`MobileAuthorityRoutes.cs`, `RoutingRoutes.cs`, `PricingOptions.cs`).
- **Bất đồng bộ:** outbox giao dịch cục bộ → RabbitMQ; consumer ghi inbox/receipt trước ACK. Không 2PC, không exactly-once. Địa chỉ service lấy từ cấu hình; base compose **không** đặt `Services__*`, nên mobile route trả 503 cho tới khi dùng overlay integration (`compose.integration.yaml`).
- **Gateway là reverse proxy tự viết trên `HttpClient`/`IHttpClientFactory`**, không dùng YARP; `Gateway.csproj` không tham chiếu YARP. Đây là khác biệt so với technology baseline của `docs/02` §0.3.

---

## 3. Kiến trúc Android

### 3.1 Module và phụ thuộc

| Module | Loại | Trách nhiệm | Ràng buộc |
|---|---|---|---|
| `:domain` | Kotlin/JVM thuần | Model, use case, port, policy, `AppError`/`RetryDirective` | Không Android SDK/Compose/Retrofit/Firebase/DI |
| `:data` | Android library | Retrofit/OkHttp, DTO/mapper, repository, token store, location uploader, FCM registrar | Chỉ implement port của `:domain` |
| `:presentation` | Android library | Compose screen, ViewModel/UI state/action, design system, map, chat | Không import implementation cụ thể của `:data` |
| `:app` | Application | `AppContainer`, NavHost, MainActivity, FGS, FCM service | Composition root; không chứa domain rule |

```text
:app ──────────────► :presentation ──► :domain
  │                      │
  ├──────────────────────┴──────────► :domain
  └─────────────────────────────────► :data ──► :domain
```

Ràng buộc được khai báo trong `android/domain/build.gradle.kts`; release không bind fixture, chỉ debug mới có `useFixtures` (`DataModule.kt`).

### 3.2 MVVM/UDF và state

- ViewModel giữ `StateFlow<UiState>`; screen collect bằng `collectAsStateWithLifecycle`; action là sealed interface/class; side effect chạy trong `viewModelScope`.
- UI state bất biến; lỗi map thành `AppError`/`RetryDirective`, không parse chuỗi exception.
- **Không optimistic chat**: chỉ render message server trả về.
- **Generation/statusVersion fence** chống kết quả cũ ghi đè khi polling và SSE chạy song song: mỗi load/stream captures generation; snapshot cùng Trip có `statusVersion` thấp hơn bị bỏ; response của Trip khác không thay state (`RiderActiveTripViewModel.kt`).
- **Process retention:** `AppContainer` giữ `DriverTrackingSession` process-level để Activity recreation không tạo collector thứ hai (`AppContainer.kt`).

### 3.3 DI và session

- **Không Hilt/Koin.** `RideHailingApp` tạo `DefaultAppContainer`; `DataModule` tạo OkHttp/Retrofit/DataStore; `AppContainer` là composition root tường minh (`AppContainer.kt`, `DataModule.kt`).
- Một `AuthSessionManager` duy nhất sở hữu token/refresh, dùng chung cho repository, credential provider và 401 authenticator.
- Debug có `DevelopmentIdentityDemo`; release dùng Identity thật và fail closed. Không có password lưu local.
- **Token store:** DataStore app-private tên `auth_tokens`, lưu access/refresh/expiry/account/role/`driverApproved`/`displayName`; **không Keystore**, không log token (`AuthTokenStore.kt`).
- **Refresh:** access hết hạn được refresh trước request (`credentialAccessToken`); 401 được authenticator refresh **một lần** rồi retry; bỏ qua `/auth/`, không replay body one-shot; refresh serialize bằng `Mutex` để 401 song song không tiêu thụ cùng refresh token (`AuthSessionManager.kt`, `ProductionRequestCredentialProvider.kt`).
- **Session validation:** `getSessionState()` gọi `/auth/session`; 401 hoặc account disabled → clear + `Unauthenticated`; lỗi mạng dùng token đã ký, nhưng Driver chưa duyệt vẫn fail closed (`ProductionAuthRepository.kt`).
- **Logout:** unregister FCM → `/auth/logout` best-effort → xoá token → invalidate lifecycle/recovery. Access đã phát vẫn sống tới 15 phút ở service chỉ kiểm tra chữ ký (`ProductionAuthRepository.kt`).

### 3.4 Vòng cập nhật/lifecycle

| Vòng | Chu kỳ | Điều kiện | Nguồn |
|---|---|---|---|
| Active trip canonical poll | **5 giây** khi không có SSE; **15 giây** khi SSE khỏe | Lifecycle `STARTED`, chưa terminal | `RiderActiveTripScreen.kt` |
| SSE reconnect | Backoff 1 → 15 giây | Stream lỗi/đóng; polling vẫn chạy | `RiderActiveTripViewModel.kt` |
| Chat | 2 giây | Chat screen visible | `TripChatScreen.kt` |
| Unread badge | 5 giây | Active trip screen `STARTED` | `RiderActiveTripScreen.kt` |
| Offer countdown | Chỉ hiển thị | Server quyết expiry; accept/reject là command | `DriverOfferViewModel.kt` |

Startup có `StartupRecoveryViewModel` đọc session + recovery IDs + canonical Trip/Driver một lần; Activity recreation giữ ViewModel, process death dùng DataStore + refetch (`StartupRecoveryViewModel.kt`, `StartupRecoveryCoordinator`). Không có local authority cho Trip/Driver/Payment.

### 3.5 Map, vị trí và foreground service

- **Map:** MapLibre Compose + OpenGL runtime; style OpenFreeMap positron (public, không key); marker pickup/dropoff/driver/nearby/current phân biệt bằng hình dạng + nhãn; attribution OSM (`RideMap.kt`, `RideMapStyle.kt`).
- **Route:** Production gọi `POST /routing/route` qua Gateway → Valhalla; lỗi route không tự vẽ đường thẳng trong production. Demo có bundled fallback (`RealRouteRepository.kt`, `docs/TOI-BACKEND-MODE.md`).
- **Rider location:** `LocationManager` thật; ưu tiên fix mới, fallback last-known gần nhất; trạng thái từ chối/tắt/timeout được mô hình hóa và không bịa toạ độ. Nominatim reverse có timeout 5 giây (`RiderDeviceLocationProvider.kt`, `PlaceGeocoder.kt`).
- **Driver location:** `AndroidLocationSource` chọn GPS → Network → Passive khi fine; coarse chỉ Network/Passive; `DriverTrackingCoordinator` là collector duy nhất; `BoundedLocationBuffer` 50 mẫu; uploader gửi backend; sample có session/sequence/message id (`AndroidLocationSource.kt`, `DriverTrackingCoordinator.kt`, `BoundedLocationBuffer.kt`).
- **FGS:** `LocationForegroundService` chỉ giữ notification, `foregroundServiceType="location"`, `START_NOT_STICKY`, không có Stop action trong notification; go-offline là backend-first rồi coordinator stop rồi FGS stop (`LocationForegroundService.kt`, `RideHailingNavHost.kt`). Manifest chỉ xin fine/coarse + `FOREGROUND_SERVICE_LOCATION`, **không** xin background location (`AndroidManifest.xml`).
- **Session grant:** tracking chỉ chạy khi có grant hợp lệ; `DriverLifecycleSessionStore` giữ epoch/session/sequence qua DataStore; sample stale/retired bị chặn.

### 3.6 Navigation và FCM

- Compose Navigation type-safe: route là `@Serializable` data object/class, chỉ mang ID (ví dụ `DriverOffer(tripId)`), không mang aggregate (`NavRoutes.kt`).
- `RootDestinationResolver` map `SessionState` → `AuthGraph`/`RiderGraph`/`DriverGraph`; role do server quyết (`RootDestinationResolver.kt`).
- Rider 5 tab: Trang chủ, Chuyến đi, Đặt xe (center), Ưu đãi, Tài khoản. Driver 5 tab: Tổng quan, Chuyến, Tìm khách (center), Thu nhập, Tài khoản (`ProductionTabs.kt`).
- Driver chưa duyệt bị chặn ở UI; API vẫn trả 403 `DRIVER_NOT_APPROVED` nếu bỏ qua app.
- FCM: `ToiFirebaseMessagingService` tạo channel, nhận token/message; debug subscribe topic. `PushTokenRegistrationCoordinator` PUT/DELETE installation; registrar retry **2 lần tổng cộng** cho lỗi mạng/5xx/408/429, không retry 400/401/403/409 (`ToiFirebaseMessagingService.kt`, `HttpDeviceTokenRegistrar.kt`).
- **Giới hạn FCM:** token FCM chỉ in-memory; `onNewToken` chỉ cập nhật store, chưa nối `onTokenRefresh` của coordinator; token đổi giữa phiên chỉ được gửi ở lần `register()` kế tiếp. Backend gửi data-only; Android bỏ qua message không có `notification`, nên push backend-origin chưa hiển thị (`FcmSender.cs`, `ToiFirebaseMessagingService.kt`).

---

## 4. Dữ liệu và messaging

### 4.1 PostgreSQL theo service

| Service | DB/role | Bảng chính | Migration/khởi tạo |
|---|---|---|---|
| Identity | `identity_db` / `identity_app` | `identity_accounts`, `identity_refresh_tokens` | EF `20261126090000_InitialIdentity`, `20261127120000_AccountApprovalAndProfile` |
| Driver | `driver_db` / `driver_app` | `drivers`, `driver_reservation_history`, `driver_session_recoveries`, `driver_runtime_operations`, `driver_outbox` | EF reservation guard/history/session/runtime/outbox/profile |
| Trip | `trip_db` / `trip_app` | `trips`, `ride_create_keys`, `trip_quotes`, `trip_pickup_challenges`, `trip_sagas`, `trip_driver_operations`, `trip_outbox`, `trip_message_receipts`, `trip_ratings`, `rider_memberships`, `trip_chat_messages`, `trip_chat_reads` | EF initial + create safety/lifecycle/cleanup/outbox/saga/rescue/PIN/commercial/arrival/rating/pricing/membership/chat |
| Matching | `matching_db` / `matching_app` | `matching_rounds`, `matching_attempts`, `matching_inputs`, `matching_receipts`, `matching_stages`, `matching_outbox`, `matching_cancellations` | EF rounds/progressive/outbox/progress-cancel |
| Payment | `payment_db` / `payment_app` | `payment_operations`, `payment_events`, `processed_messages` | SQL `payment-schema.sql`; initializer chỉ Development/Testing |
| Notification | `notification_db` / `notification_app` | `device_registrations`, `notification_inbox`, `notification_jobs`, `notification_deliveries` | SQL `notification-schema.sql`; initializer chỉ Development/Testing |

`infra/postgres/init/01-roles.sh` tạo 6 role/6 DB, `REVOKE CONNECT` khỏi PUBLIC và `REVOKE CREATE ON SCHEMA public`. Không có FK/join xuyên service. Migration đáng chú ý: `AddPricingEngine`, `AddMembership`, `AddTripChat`, `AddTripChatReceipts`, `AddDriverProfile`, `AddPersistedTripSaga`, `AddTripOutbox`, `AddPickupChallenge`.

### 4.2 Dữ liệu then chốt của Trip

- `trips`: state text canonical, `version` OCC, fare snapshot đầy đủ, assignment/reservation pair, payment flag, `arrived_at`, `completed_at`; partial unique `ux_trips_rider_one_active` bảo đảm một chuyến active/Rider (`TripDbContext.cs`).
- `trip_quotes`: owner, toạ độ, tier/payment/promo, breakdown, `route_hash`, `distance_source`, `expires_at` (TTL 5 phút), `quote-v2`; quote là **price lock**, không phải reservation (`RideQuotePolicy.cs`, `QuoteLockPolicy.cs`).
- `ride_create_keys`: PK `(rider_id, key)` + fingerprint; replay cùng key/fingerprint trả Trip đã commit, khác fingerprint là `IDEMPOTENCY_CONFLICT`.
- `trip_pickup_challenges`: PIN đã bảo vệ, attempts/lock/expiry, partial unique một challenge current/Trip; PIN 6 số, CSPRNG, Data Protection; một current/Trip; hạn 30 phút; sai 5 lần/15 phút khoá 15 phút.
- `trip_sagas` per `(trip_id, round)` với `step_version` OCC và key authorize/capture/void; `trip_driver_operations` unique theo `(trip, kind, reservation)`; `trip_outbox` status/retry/payload jsonb.
- Chat: unique partial `(trip_id, sender_id, client_message_id)`, index `(trip_id, created_at, id)`, read cursor PK `(trip_id, participant_role, participant_id)`; terminal đóng chat.
- `cash_collections`: một xác nhận của tài xế cho mỗi chuyến CASH đã hoàn tất, lưu mã thao tác duy nhất, assignment, số tiền, đơn vị tiền và thời điểm xác nhận.
- `rider_memberships`: tier do server tính/override config; stats recompute từ Trip, không nhận tier từ HTTP.
- `trip_ratings`: một rating/chuyến, 1–5 sao, tip tối đa 10.000.000 minor; earnings là projection từ Trip, không phải payout.

### 4.3 Pricing, quote và membership

Bảng `p1-v1`, VND, `HANOI`:

| Tier | Base | Km bao gồm | Mỗi km | Mỗi phút | Booking | Minimum |
|---|---:|---:|---:|---:|---:|---:|
| `MOTORBIKE` | 12.000 | 1 | 10.000 | 300 | 2.000 | 20.000 |
| `CAR` | 25.000 | 1 | 15.000 | 500 | 5.000 | 55.000 |
| `LARGE_CAR` | 35.000 | 1 | 20.000 | 700 | 5.000 | 85.000 |

Công thức trong `PricingEngine.cs`: distance/time/booking → subtotal → surge (17:00–19:59 Hà Nội, +20%, cap +50%) → promo → membership → minimum clamp → toll/parking/waiting → VAT 8% included → commission 20% → driver net. Làm tròn từng thành phần, breakdown cộng khớp total. Promo `TOI20`/`XEMAY15` là config deployment, một code/chuyến, không budget toàn cầu.

- Quote hợp lệ: đúng Rider, chưa hết hạn, khớp toạ độ/tier/payment/promo, khớp `route_hash`/`distance_source` với route tính lại, đúng `price_version`; route lỗi ở Production → `503 ROUTE_UNAVAILABLE` trước khi ghi. CreateRide có quote thì đóng băng snapshot; không quote thì server pricing lại.
- Membership cửa sổ 30 ngày trượt; chỉ Trip `COMPLETED` và “đã trả” (CASH có xác nhận thu tiền cho assignment hiện tại, phương thức khác đã được Payment authorize); mặc định OR hai ngưỡng. SILVER 5 chuyến **hoặc** 1.000.000đ; GOLD 20 hoặc 5.000.000đ; PLATINUM 50 hoặc 15.000.000đ. Giảm 3/5/8%, cap 50.000đ/chuyến; discount áp sau promo, trước thuế và trước minimum clamp.

### 4.4 Driver profile/approval và reservation

- **Approval thuộc Identity:** `identity_accounts.approved`; public Driver register tạo `approved=false`, Rider `true`; admin tạo/approve/khoá bằng `X-Identity-Admin-Key`. Token mang `driverApproved`; Gateway/Driver/Trip từ chối 403 `DRIVER_NOT_APPROVED` nếu chưa duyệt.
- **Profile thuộc Driver:** `drivers.display_name`, `vehicle_color`, `vehicle_model`, `vehicle_plate` (migration `AddDriverProfile`). Trip đọc qua internal `/internal/driver/{id}/profile` và trả `GET /rides/{id}/driver-profile` cho Rider, kèm rating aggregate; profile thiếu → 404, không bịa (`DriverProfileEndpoints.cs`, `DriverEndpoints.cs`).
- **Reservation:** `drivers` unique `reservation_id`, partial unique active `reserved_trip_id` cho `RESERVED`/`ON_TRIP`; version OCC; history immutable; session recoveries unique `(driver, epoch)`; runtime operations unique theo `reservation`/`Accept`.
- **Driver state:** `OFFLINE → AVAILABLE` (go-online cần location hợp lệ), `AVAILABLE → RESERVED`, `RESERVED → AVAILABLE`, `RESERVED → ON_TRIP`, `ON_TRIP → AVAILABLE`. Redis chỉ projection sau commit.

### 4.5 Redis projection

- Hai key: `driver:candidates` (GEO zset) và `driver:projection:{driverId}` (hash metadata).
- Driver ghi projection bằng Redis Function `update_driver_projection_v4`/`update_driver_status_v4`/`fence_driver_session_v4`, chạy atomic; kiểm tra type/shape trước khi ghi; hai ordering độc lập: `aggregateVersion` và freshness `(deviceSessionId, sequenceNo, capturedAt)` (`RedisProjectionFunction.cs`).
- Matching đọc `GEOSEARCH`, lọc `derivedStatus=AVAILABLE` + freshness + capability; kết quả chỉ là discovery, reservation vẫn qua Driver PostgreSQL. Redis lỗi → Matching degraded/503; reservation bền DB. Projection có thể xoá/rebuild, không phải authority.
- Nearby trả projection đã lược identity/plate/toạ độ thô, chỉ Rider; không dùng marker để quyết assignment.

### 4.6 Outbox, inbox và RabbitMQ

- Message envelope `MessageEnvelopeV1`: `messageId`, `messageType`, `schemaVersion`, `occurredAt`, `correlationId`, `causationId`, `aggregateId`, `aggregateVersion`, `payload`; trace context ở transport header (`MessageEnvelopeV1.cs`).
- Topology `ride.events.v1`/`ride.commands.v1`; queue chính: `payment.commands.v1`, `notification.events.v1`, `trip.driver.events.v1`, `trip.matching.events.v1`, `matching.commands.v1`, `matching.intake.v1`, `matching.cancellation.v1`, `trip.payment.events.v1`, `notification.commands.v1`. Mỗi queue có `.retry/.dead/.reconcile/.rejected`; critical dùng quorum, non-critical classic (`RabbitTopologyV1.cs`).
- Outbox ghi cùng transaction nghiệp vụ; publisher confirm; lỗi sau confirm trước mark-sent có thể republish cùng `messageId` (at-least-once). Consumer manual ACK sau khi ghi inbox/receipt + business effect; Payment dùng `processed_messages` PK `(consumer, message_id)` + fingerprint, Trip dùng `trip_message_receipts`, Notification dùng `notification_inbox`; fingerprint khác là conflict (`TripMessageHandler`, `PaymentRepository`).
- Notification intake dedupe `(notificationId, fingerprint)` trong `notification_inbox`, fan-out job theo registration active; delivery `FOR UPDATE SKIP LOCKED`, retry tối đa 3 lần, 30 giây/lần; `UNREGISTERED` deactivate token. FCM không nằm trên đường correctness.
- **Không bảo đảm global order.** Trip dùng reservation/round/version fence; stale release trước reserve được ghi nhận rồi release ngay; client refetch canonical khi projection trễ.

### 4.7 Mô hình nhất quán

- **Strong/local:** trong một transaction service (Trip + outbox, Driver reservation, Payment operation, Matching round/attempt, Notification inbox/job).
- **Eventual:** giữa service, projection Redis, notification/FCM.
- **Stale-tolerant:** discovery/Redis/map marker; **strong safety** cho reservation/assignment cuối.
- **At-least-once**, effectively-once nhờ idempotency key + inbox/fingerprint; không 2PC; OCC/version + unique index là trọng tài cuối.
- **Authoritative refetch** mọi khi tín hiệu mobile có thể trễ/thiếu. Không có job retention/TTL nghiệp vụ cho Trip/chat/rating/outbox; PII tăng theo thời gian.
- **COMPLETED là terminal vật lý:** capture fail sau completion không rollback chuyến; Payment đi forward recovery/`REQUIRES_REVIEW`; receipt là projection Trip/Payment, `chargedMinor` = total khi completed kể cả capture chưa xong.

---

## 5. Realtime và bảo mật

### 5.1 SSE và polling

- Endpoint: `GET /rides/{tripId}/events` (Rider), `GET /driver/rides/{tripId}/events` (Driver). Bearer + owner/assignment được kiểm **trước byte đầu**; sai → 401/403/404, không stream.
- Payload: `event: snapshot` với `TripSnapshotDto`; `event: heartbeat` với `{}`. Server đọc row mỗi 1 giây, chỉ phát khi `statusVersion` đổi; heartbeat 15 giây; đóng sau 10 phút/terminal/row không visible (`TripSnapshotStream.cs`, `TripRealtimeEndpoints.cs`).
- Gateway stream từng chunk, không buffer, idle timeout 600 giây; Caddy `flush_interval -1`, read/write timeout 0 cho hai route SSE (`MobileAuthorityRoutes.cs`, `deploy/prod/Caddyfile`).
- **Không replay/Last-Event-ID:** không buffer sự kiện; reconnect đọc snapshot mới. Android reconnect backoff 1→15 giây và vẫn poll.
- **Polling fallback:** active trip 5 giây (15 giây khi SSE khỏe); chat 2 giây; unread badge 5 giây; Driver home refetch khi RESUME/manual. Countdown offer chỉ hiển thị; server quyết expiry.
- **Giới hạn:** OkHttp dùng chung read timeout 10 giây, ngắn hơn heartbeat 15 giây → stream có thể timeout/reconnect trước heartbeat (`HttpClientFactory.kt`, `TripEventClient.kt`). SSE không phải event log; mỗi connection 1 DB read/giây, không connection cap.

### 5.2 Chat

- Mở cho `DRIVER_RESERVED`…`IN_PROGRESS`; terminal trả `CHAT_CLOSED`; role suy từ row, người ngoài 404.
- `POST /rides/{id}/messages` với `clientMessageId` trim tối đa 64 ký tự; unique partial `(trip_id, sender_id, client_message_id)`; replay cùng body trả 200, khác body 409; replay không tiêu thụ rate limit.
- Rate limit 20 tin/phút/(trip, sender), in-process (`TripChatRateLimiter.cs`). Không media/typing/edit; không optimistic; không push khi đối phương đọc — thấy ở poll/read kế tiếp.
- `GET /messages?afterId=` dùng keyset `(created_at,id)` + `nextAfterId`; `POST /messages/read` upsert cursor đơn điệu; `GET /messages/unread` đếm message của người kia sau cursor.

### 5.3 FCM

- Registration `PUT/DELETE /notifications/installations/{installation}`; bearer Rider/Driver; token tối đa 4096 ký tự; active token unique; PUT cùng account hoặc installation inactive, khác account → 409 `REGISTRATION_CONFLICT`.
- Intake `notification.requested` → inbox dedupe `(notificationId, fingerprint)` → job cho mọi registration active; không device thì không job.
- Delivery `FOR UPDATE SKIP LOCKED`; FCM HTTP v1 **data-only**; `Delivered` hoặc retry tối đa 3 lần (30 giây/lần); `UNREGISTERED` deactivate; lỗi cấu hình/5xx/429 retry; hết bound `PermanentFailure`; credential mint/cache OAuth, timeout 10 giây, không log token (`FcmSender.cs`, `NotificationPipeline.cs`).
- **Không bảo đảm giao/thời điểm:** app kill/Doze có thể không nhận; backend-origin chưa chứng minh; Android bỏ qua message không có `notification`; không deep link; chat không push/WebSocket. FCM chỉ là hint.

### 5.4 JWT, role và claim

- HS256, issuer/audience/key từ config, key ≥32 byte, `ClockSkew=0`, chỉ HS256; không `kid`/JWKS/auto-rotation (`BearerBaseline.cs`, `IdentityProductionOptions.cs`).
- Access 15 phút, refresh 30 ngày (cấu hình 1–60 phút/1–90 ngày). Access claim `sub`, `role`, `driverApproved`, `jti`, `sid`; service token `sub` + role `TripService`/`DriverService`/`MatchingService`, không `sid`.
- Refresh rotation single-use: update điều kiện `RevokedAt IS NULL`; hai request đồng thời chỉ một thắng. Logout chỉ revoke refresh theo `sid`, idempotent 204; access đã phát sống tới 15 phút ở service chỉ kiểm tra chữ ký.
- Service policy yêu cầu đúng role + đúng subject cấu hình (`RuntimeAuthentication.ServicePolicy`). `subject` phải đúng một, ≤128 ký tự.
- **Admin:** `/auth/accounts*` bảo vệ bằng header tĩnh `X-Identity-Admin-Key` (≥16 ký tự); không admin role/JWT riêng, không audit, không UI; Gateway forward header cho `/auth` public, Caddy expose `/auth/*`.

### 5.5 Duyệt Driver, session header và PIN

- `driverApproved` là claim boolean trên access token. Pending Driver vẫn đăng nhập được để thấy màn hình chờ, nhưng `ProductionAuthRepository` trả `Unauthenticated` cho graph chính; API Driver/Trip trả 403 `DRIVER_NOT_APPROVED` nếu bỏ qua app.
- **Session hiện hành:** Identity token chưa phát `driver_session_epoch`/`driver_session_id`. `RuntimeAuthentication.SessionMatches(HttpContext)` kiểm claim trước, sau đó chấp nhận header `X-Driver-Session-Epoch`/`X-Driver-Session-Id`. Android lấy grant từ `DriverLifecycleSessionStore` và gắn header qua `ProductionRequestCredentialProvider`. Trip so với assignment lấy từ Driver authority; thiếu/stale → 403 `DRIVER_SESSION_INVALID`. Đây là **fence bảo mật thực tế**, không tin body/query.
- **Offer:** TTL server-owned (mặc định 30 giây, 1–300); Accept kiểm tra `reservedAt + TTL`, không tin countdown client; reject/expiry đi cùng release + Trip outcome; sweeper xử lý offer bỏ quên.
- **PIN:** 6 số, CSPRNG, bảo vệ Data Protection; chỉ Rider owner đọc; không có trong snapshot/SSE/log; challenge gắn `(trip, round, reservation, driver)`, một current/Trip; hạn 30 phút; sai 5 lần/15 phút khoá 15 phút; Start cần `VERIFIED`, chưa hết hạn, đúng assignment. Key ring phải persist (`tripprotection`), mất key ring thì challenge không giải mã.

### 5.6 Rate limit/lockout

| Bề mặt | Giới hạn | Store | Hệ quả multi-replica |
|---|---|---|---|
| Login | 5 lần sai/15 phút theo account+IP | In-process `LoginAttemptLimiter` | Mỗi replica budget riêng |
| Register | 10 request/phút/IP | ASP.NET fixed window in-process | Mỗi replica budget riêng |
| Chat | 20 tin/phút/(trip, sender) | In-process `TripChatRateLimiter` | Mỗi replica budget riêng |
| PIN | 5 lần/15 phút, khoá 15 phút | PostgreSQL challenge | Bền, đúng |
| Gateway | **Không rate limit toàn cục** | — | Không bảo vệ edge; Caddy body 2 MB là giới hạn duy nhất |

### 5.7 Secret và dữ liệu nhạy cảm

- Secret trong `.env`/`.env.prod` mode 0600; FCM service account mount read-only; TLS/keystore ngoài repo; không commit.
- Service token HS256 90 ngày, không refresh; rotate script + recreate Trip/Driver/Matching. Rotate Identity signing key làm mất hiệu lực mọi access/refresh/service token.
- Backup 6 DB + globals + Caddy state + Rabbit definitions + compose/Caddyfile/.env.prod + SHA256; archive 0600; có thể GPG; backup chứa PII/secret nên phải mã hoá offsite.
- **Chưa có retention/PII purge** cho Trip/chat/rating/outbox; log Docker 10 MB × 5, host 14 ngày.

---

## 6. Triển khai: local integration và production zero-cost

### 6.1 Local integration

| Thành phần | Vai trò | Điểm cần nhớ |
|---|---|---|
| `compose.yaml` | Stack local cơ bản | PostgreSQL/Redis/RabbitMQ + Gateway/Identity/Driver/Trip/Matching/Payment/Notification; port bind `127.0.0.1`; **không có Valhalla/Caddy**; Gateway thiếu `Services__*` → mobile route 503 |
| `compose.integration.yaml` | Overlay W10, project `ride-hailing-mobile-integration` | Bật messaging, cleanup, driver recovery, matching intake/execution, service token, Gateway `Services__*`; vẫn `Development`, loopback-only, **không production** |
| `compose.demo.yaml` | Identity demo cho Android debug | Layer trên integration; password demo cố định chỉ local; không dùng production |
| `compose.notification.yaml` | Registration + FCM local | Thêm port loopback `8086`; FCM secret mount read-only; mặc định base không mở port Notification |
| `compose.rabbit-ha.yaml` | 3-node quorum validation | Project riêng; **chỉ Rabbit HA**, PostgreSQL/Redis vẫn single; không phải whole-system HA |

Port local: Gateway 8080, Identity 8081, Driver 8082, Trip 8083, Matching 8084, Payment 8085, Notification không port (hoặc 8086 khi overlay), Postgres 5432, Redis 6379, Rabbit 5672/15672. Valhalla phải chạy ngoài và địa chỉ đặt qua `VALHALLA_BASE_URL`.

### 6.2 Production zero-cost

- **Compute:** Oracle Cloud Always Free Ampere A1 **2 OCPU/12 GB** hoặc PC; Ubuntu 24.04; Docker + Compose; systemd unit `toi-prod`. Không HA/SLA; Oracle có thể thu hồi instance idle (`docs/DEPLOY-ZERO-COST.md` §1, §4, §9).
- **12 service:** PostgreSQL 18.6, Redis 8.10.2, RabbitMQ 4.3.6, Gateway, Trip, Driver, Matching, Payment, Identity, Notification, Valhalla, Caddy (`deploy/prod/compose.yaml`).
- **Network:** `edge` bridge chỉ Caddy + Notification (egress ACME/FCM); `app` và `data` `internal: true`; chỉ Caddy publish 80/443. Backend chỉ nghe `http://+:8080` trong container.
- **Internal TLS:** Caddy terminate 8443–8450 bằng cert nội bộ SAN `tls`; backend tin CA qua `SSL_CERT_FILE`. Mapping: 8443 Trip, 8444 Driver, 8445 Matching, 8446 Identity, 8447 Payment, 8448 Gateway, 8449 Notification, 8450 Valhalla. Production code từ chối URL HTTP thường; Trip pricing gọi Valhalla trực tiếp HTTP nội bộ là ngoại lệ có chủ đích (Valhalla không auth).
- **Public edge:** DuckDNS + Let's Encrypt (TLS-ALPN-01/HTTP-01), HTTP→HTTPS redirect; `/auth/*` → Identity, `/notifications/*` → Notification, SSE → Gateway flush, còn lại → Gateway. HSTS/CSP/body 2 MB; **không WAF/rate limit**.
- **Tunnel fallback:** PC/CGNAT dùng Cloudflare Tunnel; đặt `TOI_HTTP_BIND=127.0.0.1`, Caddy HTTP-only; named tunnel cần domain; Quick Tunnel ephemeral, không hợp release. Không mở 80/443 khi dùng tunnel.

| Cổng | Dịch vụ | Phơi |
|---|---|---|
| 80 | Caddy | Public, chỉ redirect HTTP→HTTPS/ACME |
| 443 | Caddy | Public HTTPS |
| 5432 | PostgreSQL | Chỉ `data` |
| 6379 | Redis | Chỉ `data`; app không hỗ trợ AUTH |
| 5672/15672 | RabbitMQ | Chỉ `data` |
| 8002 | Valhalla | Chỉ `app` |
| 8080 (container) | Backend | Chỉ `app`; không host port |
| 8443–8450 | Caddy internal TLS | Chỉ `app` |

### 6.3 Migration

- Identity/Trip/Driver/Matching dùng EF; production bật `DatabaseMigrate__OnStartup=true` (Identity dùng `Identity__Database__MigrateOnStartup`). Trip message worker cũng gọi `MigrateAsync` khi kết nối broker, nên Trip có thể migrate dù flag tắt nếu Messaging bật.
- Payment/Notification dùng SQL initializer nhưng **bỏ qua ngoài Development/Testing** (`PaymentDatabaseInitializer.cs`, `NotificationDatabaseInitializer.cs`). `deploy/prod/compose.yaml` chỉ mount `infra/postgres/init` để tạo role/DB, **không chạy `psql` tạo schema Payment/Notification**. First boot production cần chuẩn bị schema thủ công hoặc bổ sung job migrate; nếu thiếu, Payment health 503, Notification `/health/live` vẫn xanh nhưng worker/job lỗi.
- Rollback binary sau forward migration không được bảo đảm; backup trước khi update (`deploy/prod/README.md`).

### 6.4 Backup, restore, healthcheck

- `scripts/deploy/backup.sh`: 6 DB + globals PostgreSQL, Caddy state, Rabbit definitions, compose/Caddyfile/.env.prod, SHA256; retention **14 daily + 8 weekly**, cron 03:15; archive 0600; optional GPG/rclone offsite.
- `restore.sh`: mặc định drill vào môi trường disposable; in-place cần `--in-place --confirm-production`, dừng app, drop/recreate 6 DB, restore, start; Caddy chỉ với `--with-caddy`.
- `healthcheck.sh`: container health, internal service `/health/ready`, public HTTPS, cert expiry, disk, backup age; exit 0 chỉ khi không có lỗi; có thể push Uptime Kuma.
- Health không sâu: Gateway/Identity ready luôn 200; Driver ready phụ thuộc DB/fact relay; Matching ready chủ yếu config/authority; Trip kiểm tra consumer; Payment query DB; Notification heartbeat file. Không có alerting/SLO tự động.

---

## 7. Tradeoff kiến trúc và giới hạn đã biết

### 7.1 Tradeoff

| Quyết định | Lý do | Hệ quả |
|---|---|---|
| **Monorepo, nhiều microservice deploy độc lập** | Chia ownership theo năng lực; chung contract/test; một repo Android + backend | Build/test lớn; boundary dễ bị xâm phạm; pilot chấp nhận |
| **Mỗi service một PostgreSQL DB/role** | Cưỡng chế ownership, không join xuyên service, cô lập lỗi | Không transaction xuyên service; phải outbox/projection; vận hành 6 DB |
| **Gateway mỏng + owner kiểm tra quyền** | Edge đơn giản, owner giữ policy nghiệp vụ | Gateway/service phải cùng cập nhật policy; lặp code; không BFF |
| **Đồng bộ cho lệnh, async cho trạng thái** | Trả kết quả rõ; giảm coupling; saga bền | Event trễ/duplicate; client refetch; at-least-once |
| **Outbox/inbox thay 2PC** | Không 2PC; bảo đảm không mất thay vì đúng ngay | Cần idempotency/fingerprint; dead/review khi hết retry |
| **SSE + polling thay WebSocket** | HTTP/proxy đơn giản; một chiều đủ snapshot; Caddy/OkHttp dễ | Không bidirectional/replay; 1 DB read/giây/connection; chat vẫn poll |
| **Server pricing + quote lock** | Giá công bằng/audit; client không sửa | Phụ thuộc Valhalla; TTL/route hash làm flow phức tạp |
| **Một APK, role từ server** | Giảm phân phối; UI/role gate theo token | Token Driver cần session grant; release chứa cả hai luồng |
| **Manual DI** | Minh bạch, không codegen, kiểm soát release/debug | Wiring dài; dễ quên repository |
| **Redis chỉ projection** | Matching nhanh; Redis lỗi không mất reservation | Redis không auth; projection cũ; phải rebuild |
| **Zero-cost một host** | Không phí cố định; đủ pilot | Không HA/SLA; Oracle idle reclaim; backup/restore là đường sống |
| **Payment simulator** | Tránh provider/PCI trong pilot | Không tiền thật; receipt/earnings chỉ projection |
| **FCM là hint** | Tách notification khỏi correctness | Không bảo đảm giao; backend-origin/deep link chưa xong |

### 7.2 Lệch tài liệu đã xác nhận

| Tài liệu | Nội dung lệch | Code/cấu hình hiện tại |
|---|---|---|
| `docs/ARCHITECTURE-TECHNICAL.md` §3 | “Active trip poll 3 giây” | `RiderActiveTripPollInterval = 5s`; 15s khi SSE khỏe (`RiderActiveTripScreen.kt`) |
| `docs/ARCHITECTURE-TECHNICAL.md` §12.1 #2 | Token thiếu claim phiên Driver nên lệnh Driver không qua được | `RuntimeAuthentication.SessionMatches(HttpContext)` chấp nhận header `X-Driver-Session-Epoch/Id`; Android gửi header từ grant. Claim vẫn thiếu, nhưng header path tồn tại và fail closed |
| `docs/02-architecture-engineering.md` §0.3, §11.2 | “YARP Gateway” | Gateway tự viết bằng `HttpClient`/`IHttpClientFactory`; không có package YARP (`Gateway.csproj`) |
| `deploy/prod/README.md` | “Gateway owns rate limiting” | Gateway không có rate limiter; chỉ Identity register/login/chat/PIN có limiter (`LoginAttemptLimiter`, `TripChatRateLimiter`) |
| `deploy/prod/README.md` | “Database migrations run on startup” | Chỉ EF service migrate; Payment/Notification SQL initializer bỏ qua Production; compose không có bước `psql` schema |
| `docs/ARCHITECTURE-TECHNICAL.md` §6.4 | Offer TTL mặc định 30 giây | Code default 30; `deploy/prod/.env.prod.example` và compose prod đặt `DRIVER_OFFER_TTL_SECONDS=120` (deployment override) |

### 7.3 Giới hạn/rủi ro chấp nhận

1. **Chưa có E2E hai thiết bị/no-adb có biên bản.** API-level test không thay device E2E; không tuyên bố production-ready.
2. **Identity token thiếu session claim.** Đường hiện tại dựa vào header session grant + Driver authority; nếu client không gửi header hoặc grant stale, các lệnh mutation trên Trip/offer bị 403. Đây là fence đúng nhưng coupling cao.
3. **Start guard vs arrival race.** Endpoint Start chỉ nhận `READY_TO_START`; nếu payment authorize về trước arrival, arrival chuyển `READY_TO_START → DRIVER_ARRIVED`, Start sau đó trả 409 `START_CONFLICT`. Domain cho phép start từ `DRIVER_ARRIVED` đã authorize nên guard lệch (`DriverTripEndpoints.cs`).
4. **Payment/Notification schema Production.** SQL initializer bỏ qua Production; first boot có thể thiếu bảng. Đây là gap deploy, không phải domain.
5. **FCM backend-origin data-only.** `FcmSender` gửi `data`; Android `onMessageReceived` bỏ qua nếu `message.notification == null`; chưa có biên bản giao từ worker. FCM hiện không đủ để hiển thị notification backend-origin.
6. **SSE 10 giây < heartbeat 15 giây.** Shared OkHttp read timeout 10 giây; stream có thể reconnect trước heartbeat; không replay/Last-Event-ID.
7. **Rate limit/lockout in-process.** Login/chat mỗi replica budget riêng; Gateway không rate limit; Caddy không WAF.
8. **Shared HS256, không rotation/kid/JWKS.** Lộ key = mint token; service token 90 ngày; access sống 15 phút sau logout.
9. **Admin API public edge, static key, không audit.** `/auth/*` qua Caddy; ai có key tạo/duyệt/khoá tài khoản được; chưa có UI/danh sách chờ/audit.
10. **Token Android không mã hoá.** DataStore app-private, không Keystore; root/backup thiết bị có thể đọc.
11. **FCM token refresh chưa nối coordinator.** `onNewToken` chỉ update store; chưa caller `onTokenRefresh`; token đổi giữa phiên chưa PUT.
12. **Không retention/PII purge.** Không job xoá Trip/chat/rating/outbox; backup chứa PII/secret; `.gitignore` thiếu mẫu service-account/access-token/pem/key.
13. **Single host, chưa chạy stack/restore drill có biên bản.** Không HA; Oracle idle reclaim; deploy docs chỉ validate config.
14. **Health/observability chưa sâu.** Identity/Gateway ready luôn 200; production không collector/alerting; OTel endpoint rỗng.
15. **R8 tắt, URL/APK chưa xác nhận.** `isMinifyEnabled=false`; cần rebuild release bằng URL ổn định và kiểm tra không còn demo/token/loopback/Quick Tunnel.
16. **Gateway thiếu route Trip `/driver/ratings/summary`.** Catch-all `/driver/{**path}` đẩy sang Driver; endpoint Trip không tới được qua edge. Ứng dụng debug demo có gọi route này (`ToiBackendClient.kt`).

### 7.4 Stale session, GEO và hệ quả

- **Stale session:** grant cũ/epoch cũ bị chặn ở `SessionMatches` và `DriverLifecycleSessionStore`; sample/command stale trả 409/403. Recovery tạo epoch mới; epoch cũ retire. Đây là lý do không được tự mint session local khi chưa có grant.
- **GEO stale:** Redis có thể trả Driver đã RESERVED/OFFLINE hoặc vị trí cũ; Matching chỉ coi là candidate. `ReserveDriver` trên PostgreSQL là trọng tài; conflict/unknown thì thử candidate khác hoặc chuyển stage. Marker trên map không bao giờ là assignment.
- **Tradeoff chấp nhận:** discovery nhanh nhưng có thể trễ; reservation đúng nhưng chậm hơn; client phải chịu được “đang kiểm tra” thay vì tạo effect thứ hai.

---

## 8. Bản đồ tham chiếu tài liệu cũ → tài liệu mới

| Nguồn cũ | Nội dung sử dụng | Mục mới |
|---|---|---|
| `docs/ARCHITECTURE-TECHNICAL.md` §1–§3 | Context, actor, container, Android | §1, §2, §3 |
| `docs/ARCHITECTURE-TECHNICAL.md` §4–§6 | Flow, dữ liệu, pricing/membership/FSM | §4, §7 |
| `docs/ARCHITECTURE-TECHNICAL.md` §7–§9 | Security, realtime, deploy | §5, §6 |
| `docs/ARCHITECTURE-TECHNICAL.md` §11–§12 | Tradeoff, gap, lệch tài liệu | §7 |
| `docs/SYSTEM-OVERVIEW.md` §2–§4, §6, §9 | Service map, flow Rider/Driver, zero-cost, risk | §1, §2, §3, §6 |
| `docs/00-product-scope-flows.md` §2, §4, §5, §7 | Actor/trust, lifecycle, distributed semantics, security | §1, §4, §5 |
| `docs/02-architecture-engineering.md` §0, §2–§18, §21, §23–§24 | Target Android/backend architecture, UDF, data, messaging, security | §2–§7 |
| `docs/05C-member-c-trust-closure-platform.md` §1–§2, §13, §16 | Outbox/inbox, Payment identity, FCM, PIN trust | §4, §5 |
| `docs/05D-member-d-driver-location-android.md` §1–§3, §7–§12 | Android platform, FGS, location, recovery, FCM | §3, §5 |
| `docs/TRIP-REALTIME.md`, `docs/TRIP-CHAT.md` | SSE/polling/chat contract | §3, §5 |
| `docs/PRICING-ENGINE.md`, `docs/MEMBERSHIP.md`, `docs/TRIP-QUOTE.md` | Pricing/quote/membership chi tiết | §4 |
| `docs/DEPLOY-ZERO-COST.md` | Oracle/PC, Caddy/DuckDNS/tunnel, backup/restore | §6 |
| `compose.yaml`, `compose.integration.yaml`, `compose.demo.yaml`, `compose.notification.yaml`, `compose.rabbit-ha.yaml` | Topology local/overlay | §2, §6 |
| `deploy/prod/compose.yaml`, `deploy/prod/Caddyfile`, `deploy/prod/README.md` | Production topology/ports/TLS | §6 |
| `backend/src/**/Program.cs`, `appsettings*.json`, migrations | Wiring, auth, data ownership | §2, §4 |
| `android/**/build.gradle.kts`, `libs.versions.toml`, `AppContainer.kt`, `AuthSessionManager.kt`, map/location code | Android implementation | §3, §5 |
| `infra/postgres/init/01-roles.sh`, `scripts/deploy/*.sh` | DB isolation, backup/health | §4, §6 |

---

**Kết luận ngắn:** Theo code, TỚI có một lát cắt pilot đầy đủ về auth + gate Driver, pricing/quote/membership, matching/PIN, chat, SSE/polling, receipt/rating, earnings và bundle deploy zero-cost. Kiến trúc đúng hướng “server authority + outbox + projection”, nhưng các tuyên bố production-ready/E2E/FCM backend-origin chưa có biên bản; các gap ở §7.2–§7.3 phải được xử lý hoặc chấp nhận có ghi chú trước khi demo/release.
