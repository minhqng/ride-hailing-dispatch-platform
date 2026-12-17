# Kiến trúc và công nghệ

TỚI là ứng dụng gọi xe hai chiều cho Hà Nội: **một APK Android** dùng chung cho
Rider và Driver, chạy trên backend .NET 10 nhiều service. Giá tính bằng VND theo
bảng `p1-v1`, khu vực `HANOI`. Android gửi lệnh và hiển thị trạng thái; backend
giữ toàn bộ sự thật nghiệp vụ.

Xem thêm: [tính năng và luồng](features.md), [vận hành](operations.md),
[demo runbook](demo-runbook.md).

## 1. Nguyên tắc nền

1. Server sở hữu trạng thái chuyến (FSM), giá đã khoá, assignment, reservation,
   thanh toán và PIN đón khách.
2. SSE, FCM, bản đồ và đồng hồ đếm ngược trên máy chỉ là **tín hiệu**; client
   luôn đọc lại trạng thái chuẩn từ server.
3. Lệnh có tác dụng phụ mang danh tính logic ổn định (idempotency key,
   operation id, `expectedVersion`). Timeout là `UNKNOWN` và phải đối soát, không
   coi là thất bại.
4. Thiếu cấu hình hoặc credential thì **fail closed**, không sinh principal/token giả.
5. Mỗi service một database và một role; không join, không FK xuyên service.

### Actor

| Actor | Quyền chính | Ràng buộc |
|---|---|---|
| Rider | Đăng ký/đăng nhập, quote, đặt chuyến (ngay hoặc hẹn giờ), huỷ trước khi bắt đầu, xem PIN, chat, thanh toán, hoá đơn/đánh giá, membership | Chỉ thấy chuyến của mình; một chuyến active tại một thời điểm |
| Driver | Online/offline, gửi vị trí, nhận/từ chối offer, đến điểm đón, xác minh PIN, bắt đầu/hoàn thành, xác nhận thu tiền mặt, chat, thu nhập | Phải có claim `driverApproved=true` và phiên Driver hiện hành; chỉ thao tác trên assignment của mình |
| Admin | Tạo/duyệt/khoá tài khoản | Header tĩnh `X-Identity-Admin-Key`; chưa có UI admin |

**Dịch vụ bên ngoài:** Nominatim (tìm/reverse địa chỉ từ Android, giới hạn Việt
Nam, 5 kết quả, timeout 5 s); OpenFreeMap (vector tile cho MapLibre, không cần API
key); Valhalla self-host (route, ma trận, map-matching cho pricing và chỉ đường);
FCM (tín hiệu cập nhật); DuckDNS, Let's Encrypt, Cloudflare Tunnel (DNS, TLS,
đường ra cho bản một host).

## 2. Thành phần hệ thống

```mermaid
flowchart TB
  A["APK Android<br/>Rider + Driver"]
  C["Caddy (production)<br/>TLS public + TLS nội bộ"]
  G["Gateway"]
  I["Identity"]
  T["Trip"]
  D["Driver"]
  M["Matching"]
  P["Payment"]
  N["Notification worker"]
  V["Valhalla"]
  PG[("PostgreSQL<br/>6 DB / 6 role")]
  R[("Redis<br/>GEO projection")]
  Q[("RabbitMQ")]
  X["Nominatim / OpenFreeMap"]
  F["FCM"]

  A -->|HTTPS + JWT| C --> G
  A -.-> X
  G --> I & T & D & M & N & V
  T -->|pricing| V
  T -->|assignment, phiên Driver| D
  M -->|reserve| D
  M -->|candidate-start| T
  I & T & D & M & P & N --> PG
  D & M --> R
  T & D & M & P & N --> Q
  N --> F
```

| Thành phần | Trách nhiệm | Dữ liệu |
|---|---|---|
| **Gateway** | Edge mỏng: xác thực bearer, allowlist path, proxy REST/SSE, proxy `/routing/*` tới Valhalla kèm cache; giữ nguyên `Host` gốc khi forward | Không có DB |
| **Identity** | Tài khoản, login/refresh/logout, phiên, duyệt Driver, khoá đăng nhập, MFA TOTP (backend) | `identity_db` |
| **Trip** | FSM chuyến, quote/price lock, pricing/promo, membership, chuyến hẹn giờ, điểm dừng, PIN, chat, hoá đơn/đánh giá, thu nhập, xác nhận tiền mặt, sandbox thanh toán online, saga và outbox | `trip_db` |
| **Driver** | Availability, vị trí, reservation, chấp nhận offer, khôi phục phiên, start/complete phía Driver, hồ sơ tài xế, tự sửa Redis GEO projection | `driver_db` + Redis |
| **Matching** | Matching theo vòng/stage trên Redis GEO, gọi Driver để reserve, read model `/nearby-drivers` | `matching_db` |
| **Payment** | Bộ mô phỏng authorize/capture/void có ledger, outbox/inbox | `payment_db` |
| **Notification** | Đăng ký thiết bị FCM, inbox chống trùng, delivery job, gửi FCM HTTP v1 | `notification_db` |

### Công nghệ

| Lớp | Phiên bản |
|---|---|
| Backend | .NET 10 / ASP.NET Core, EF Core 10.0.12, Npgsql 10.0.3, RabbitMQ.Client 7.2.1, StackExchange.Redis 3.3.1, OpenTelemetry 1.17.0 |
| Hạ tầng | PostgreSQL 18.6, Redis 8.10.2, RabbitMQ 4.3.6, Caddy 2.10.2, Valhalla (dữ liệu OSM Việt Nam) |
| Android | Kotlin 2.4.20, AGP 9.4.1, `compileSdk 37`, `targetSdk 36`, `minSdk 26`, JDK 17, Compose BOM 2026.09.00, Navigation Compose 2.10.2, Retrofit 3.0.0, OkHttp 4.12.0, MapLibre Compose 0.20.0, Firebase BOM 35.2.0 |

### Đồng bộ và bất đồng bộ

- **Đồng bộ (HTTP):** Gateway → service owner (deadline 10 s); Trip → Driver
  authority; Matching → Trip/Driver; Trip → Valhalla khi tính giá (2 s); Gateway
  → Valhalla (7 s). Kết quả không rõ trả `UNKNOWN`, không retry mù.
- **Bất đồng bộ (RabbitMQ):** outbox ghi cùng transaction nghiệp vụ, consumer ghi
  inbox/receipt rồi mới ACK. At-least-once, không 2PC. Gateway là reverse proxy
  tự viết trên `IHttpClientFactory` (không dùng YARP).

## 3. Android

### Module

| Module | Trách nhiệm | Ràng buộc |
|---|---|---|
| `:domain` | Model, use case, port, `AppError`/`RetryDirective` | Kotlin/JVM thuần, không Android SDK |
| `:data` | Retrofit/OkHttp, DTO/mapper, repository, token store, uploader vị trí, đăng ký FCM | Chỉ implement port của `:domain` |
| `:presentation` | Màn hình Compose, ViewModel, UI state, design system, bản đồ, chat | Không phụ thuộc implementation của `:data` |
| `:app` | `AppContainer`, NavHost, `MainActivity`, foreground service, FCM service | Composition root (phụ thuộc cả ba module), không chứa luật nghiệp vụ |

### UDF, DI và phiên

- ViewModel giữ `StateFlow<UiState>`, màn hình collect theo lifecycle; action là
  sealed type; UI state bất biến. Chat không optimistic: chỉ hiển thị tin server trả.
- Fence theo generation/`statusVersion`: snapshot cũ không ghi đè snapshot mới khi
  polling và SSE chạy song song.
- **DI thủ công** (không Hilt/Koin): `RideHailingApp` tạo `AppContainer`;
  `DataModule` dựng OkHttp/Retrofit/DataStore.
- Một `AuthSessionManager` sở hữu token: refresh trước khi hết hạn, authenticator
  401 refresh **một lần** rồi retry, refresh tuần tự hoá bằng `Mutex`.
- Token lưu trong DataStore app-private (`auth_tokens`), loại khỏi backup; không
  lưu mật khẩu, không log token.
- Logout: huỷ đăng ký FCM → `/auth/logout` → xoá token → dừng tracking.

### Vòng cập nhật

| Vòng | Chu kỳ |
|---|---|
| Poll chuyến đang diễn ra | 5 s; 15 s khi SSE đang khoẻ |
| SSE reconnect | backoff 1 → 15 s; read timeout 45 s (3 nhịp heartbeat) |
| Chat | 2 s khi màn chat mở; badge chưa đọc 5 s |
| Offer khi app ở nền | 5 s khi Driver AVAILABLE/RESERVED, 15 s khi không đủ điều kiện |
| Thanh toán sandbox | 2 s khi đang chờ kết quả |

Khởi động có `StartupRecoveryViewModel` đọc phiên + chuyến/Driver chuẩn một lần;
sau process death app chỉ dựa vào DataStore + refetch, không có authority cục bộ.

### Bản đồ, vị trí và foreground service

- **Bản đồ:** MapLibre Compose, style OpenFreeMap positron, attribution OSM.
- **Route:** `POST /routing/route` qua Gateway → Valhalla; release không tự vẽ
  đường thẳng khi route lỗi.
- **Vị trí Rider:** `LocationManager` thật; không bịa toạ độ khi bị từ chối
  quyền, tắt GPS hoặc timeout.
- **Vị trí Driver:** `AndroidLocationSource` (GPS → Network → Passive), lấy fix
  mới mỗi 15 s kể cả khi đứng yên để luôn nằm trong cửa sổ freshness 60 s của
  Matching; `DriverTrackingCoordinator` là collector duy nhất; buffer có giới hạn;
  mỗi mẫu mang session/sequence. Khi bắt đầu phiên chia sẻ, app không phát lại fix
  cũ; phản hồi `STALE_FIX` chỉ bỏ qua mẫu đó.
- **Phiên chia sẻ vị trí:** `DriverLifecycleSessionStore` giữ epoch/session qua
  DataStore; khi server trả 409 do mất phiên, app tự khôi phục một lần.
- **Foreground service:** `LocationForegroundService` loại `location`, chỉ giữ
  notification; go-offline theo thứ tự backend → coordinator → FGS. Manifest
  không xin quyền vị trí nền.
- **Chỉ đường Driver:** route từ vị trí tài xế tới điểm đón (trước khi bắt đầu)
  hoặc điểm trả (sau khi bắt đầu), tự tính lại sau mỗi ~300 m di chuyển; giọng nói tiếng
  Việt đọc hướng dẫn rẽ (`TextToSpeech`, có nút tắt); ETA động theo vị trí và
  thời lượng route.

### Điều hướng và thông báo

- Navigation Compose type-safe: route `@Serializable` chỉ mang ID.
  `RootDestinationResolver` chọn Auth/Rider/Driver graph theo vai trò server trả.
- Rider 5 tab: Trang chủ, Chuyến đi, Đặt xe, Ưu đãi, Tài khoản. Driver 5 tab:
  Tổng quan, Chuyến, Tìm khách, Thu nhập, Tài khoản.
- `ToiFirebaseMessagingService` đọc cả tin dạng data (`TripChanged`,
  `PaymentChanged`) và chỉ hiển thị nội dung chung; bấm thông báo mở app bình
  thường, không điều hướng theo payload.
- `DriverOfferBackgroundNotifier` hiển thị thông báo "Chuyến mới" độ ưu tiên cao
  khi Driver online nhưng app ở nền; bấm mở đúng màn nhận chuyến.
- Deep link `toi://payment/return?tripId=…` đưa người dùng về app sau trang
  thanh toán sandbox.

## 4. Dữ liệu và messaging

### PostgreSQL theo service

Sáu cặp DB/role `<service>_db` / `<service>_app` (identity, driver, trip,
matching, payment, notification), tạo bởi `infra/postgres/init/01-roles.sh` (thu
hồi quyền `PUBLIC`). Identity, Driver, Trip, Matching dùng EF migrations;
Payment và Notification dùng `payment-schema.sql` / `notification-schema.sql`,
chỉ tự chạy ở Development/Testing.

### Dữ liệu then chốt của Trip

- `trips`: trạng thái, `version` (OCC), fare snapshot, assignment/reservation,
  điểm dừng, mốc đến/hoàn thành, mốc thu tiền mặt và trả online; unique index bảo
  đảm một chuyến active mỗi Rider.
- `trip_quotes`: quote là **price lock** 5 phút, lưu breakdown, `route_hash`,
  promo và membership.
- `ride_create_keys`: idempotency của `POST /rides`; cùng key khác nội dung trả
  `IDEMPOTENCY_CONFLICT`.
- `trip_pickup_challenges`: PIN 6 số sinh bằng CSPRNG, bảo vệ bằng Data Protection,
  hạn 30 phút, sai 5 lần trong 15 phút thì khoá 15 phút.
- `cash_collections`: một xác nhận thu tiền mặt cho mỗi chuyến CASH đã hoàn thành.
- Chuyến hẹn giờ, phiên thanh toán sandbox, saga thanh toán, outbox, receipt
  message, đánh giá, membership, chat và con trỏ đã đọc.

Giá tính hoàn toàn ở server (bảng giá, surge, promo, membership, VAT, hoa hồng);
chi tiết ở [features.md](features.md) mục 4.

### Redis projection

- Key `driver:candidates` (GEO) và `driver:projection:{driverId}` (metadata),
  ghi bằng Redis Function `*_v4` chạy nguyên tử, có fence theo version, epoch phiên
  và độ mới của mẫu vị trí.
- Matching đọc `GEOSEARCH` rồi lọc `AVAILABLE` + vị trí còn mới; kết quả chỉ là
  ứng viên, reservation thật luôn qua PostgreSQL của Driver.
- **Tự sửa:** `DriverProjectionRepairService` chạy 5 s sau khi Driver khởi động và
  mỗi 60 s, đối chiếu PostgreSQL (trạng thái, version, epoch, vị trí ≤ 5 phút) để
  dựng lại projection khi Redis restart hoặc mất dữ liệu.

### Outbox, inbox và RabbitMQ

- Envelope `MessageEnvelopeV1` (`messageId`, `messageType`, `schemaVersion`,
  `correlationId`, `causationId`, `aggregateId`, `aggregateVersion`, `payload`).
- Exchange `ride.events.v1` và `ride.commands.v1`; mỗi queue owner có
  `.retry/.dead`; queue quan trọng dùng quorum.
- Publisher confirm + manual ACK sau khi ghi inbox/receipt. Duplicate cùng nội
  dung là no-op; khác nội dung là conflict.
- Trip phát `RideRequested`, lệnh thanh toán và `NotificationRequested`; nhận sự
  kiện `Driver*`, `Matching*`, `Payment*`.

### Mô hình nhất quán

Strong trong một transaction của một service; eventual giữa các service, Redis và
FCM. OCC/version + unique index là trọng tài cuối. `COMPLETED` là terminal: lỗi
capture sau khi hoàn thành đi theo forward recovery của Payment.

## 5. Realtime và bảo mật

### SSE

- `GET /rides/{id}/events` (Rider) và `GET /driver/rides/{id}/events` (Driver);
  quyền sở hữu được kiểm trước byte đầu tiên.
- Frame `snapshot` khi `statusVersion` đổi, `heartbeat` mỗi 15 s; stream đóng khi
  chuyến kết thúc hoặc sau 10 phút. Không replay; reconnect đọc snapshot mới.
- Gateway không buffer, idle timeout 10 phút; Caddy flush ngay cho route SSE.
- Chat là REST + polling: mở từ khi có tài xế giữ chỗ tới khi chuyến kết thúc
  (sau đó `CHAT_CLOSED`), `clientMessageId` chống trùng, read cursor.

### FCM

Đăng ký `PUT/DELETE /notifications/installations/{id}` (token active thuộc một
tài khoản). Trip outbox → `notification.requested` → inbox chống trùng → job theo
thiết bị → FCM HTTP v1, payload chỉ gồm `eventType/resourceType/resourceId/notificationId`.
FCM là gợi ý, không bảo đảm giao; app luôn refetch.

### JWT, phiên Driver và PIN

- HS256, issuer/audience/key từ cấu hình, key ≥ 32 byte, `ClockSkew=0`. Access
  token 15 phút, refresh 30 ngày xoay vòng dùng một lần. Service token mang role
  `TripService`/`DriverService`/`MatchingService` và subject cố định.
- Phiên Driver: header `X-Driver-Session-Epoch`/`X-Driver-Session-Id` lấy từ grant
  server cấp; Trip so với assignment của Driver authority, sai thì 403
  `DRIVER_SESSION_INVALID`.
- Offer TTL do server quyết (mặc định 30 s, 1–300 s, Trip và Driver cùng giá trị).
- PIN chỉ Rider sở hữu chuyến đọc được, không có trong snapshot/SSE/log; bắt đầu
  chuyến cần PIN `VERIFIED` và đúng assignment.

### Giới hạn tần suất

Login 5 lần sai/15 phút theo account + IP; register 10 request/phút/IP; chat 20
tin/phút mỗi người gửi mỗi chuyến (ba giới hạn này nằm trong bộ nhớ tiến trình);
PIN 5 lần/15 phút rồi khoá 15 phút (PostgreSQL). Gateway và Caddy không có rate
limit toàn cục; Caddy giới hạn body 2 MB.

## 6. Triển khai

| Môi trường | File | Ghi chú |
|---|---|---|
| Local integration | `compose.yaml` + `compose.integration.yaml` | Project `ride-hailing-mobile-integration`, cổng loopback, bật messaging, matching, rescue, chuyến hẹn giờ và sandbox thanh toán |
| Identity demo (debug) | thêm `compose.demo.yaml` | Phiên demo cho bản debug, chỉ Development |
| Notification + FCM local | thêm `compose.notification.yaml` | Mount service account read-only, cổng loopback 8086 |
| Production một host | `deploy/prod/compose.yaml` | 12 service, chỉ Caddy publish 80/443, TLS nội bộ 8443–8450 |

Cổng local: Gateway 8080 (demo dùng 8090), Identity 8081, Driver 8082, Trip 8083,
Matching 8084, Payment 8085; PostgreSQL 5432, Redis 6379, RabbitMQ 5672/15672;
Valhalla 8002. Lệnh chi tiết ở [operations.md](operations.md).

## 7. Quyết định kiến trúc và giới hạn

| Quyết định | Lý do | Hệ quả |
|---|---|---|
| Mỗi service một DB/role, deploy độc lập | Cưỡng chế ownership, cô lập lỗi | Phải dùng outbox/projection, vận hành 6 DB |
| Gateway mỏng, owner kiểm quyền | Edge đơn giản | Policy lặp ở Gateway và service |
| Outbox/inbox thay 2PC | Không mất message | Event trễ/trùng; cần idempotency, client refetch |
| SSE + polling thay WebSocket | Đơn giản qua proxy | Không hai chiều, chat vẫn poll |
| Pricing ở server + quote lock | Giá công bằng, client không sửa được | Phụ thuộc Valhalla |
| Một APK, vai trò từ server | Một bản phân phối | Bản build chứa cả hai luồng |
| Redis chỉ là projection | Redis lỗi không mất reservation | Projection có thể cũ; có job tự sửa |
| Payment mô phỏng, FCM chỉ là gợi ý | Không cần nhà cung cấp/PCI; correctness không phụ thuộc push | Không có tiền thật; không bảo đảm giao |

Giới hạn đã biết:

- Dùng chung khoá HS256, không `kid`/JWKS; service token dài hạn, không refresh.
  Admin API dùng key tĩnh, chưa có audit và UI.
- Token trên Android lưu DataStore app-private, không mã hoá bằng Keystore. Token
  FCM đổi giữa phiên chỉ được đăng ký lại ở lần `register()` kế tiếp.
- Redis không bật AUTH (chỉ bảo vệ bằng network); RabbitMQ plaintext trong Docker;
  Valhalla không auth/TLS riêng; không WAF/rate limit ở edge.
- Chưa có job retention/xoá PII cho chuyến, chat, đánh giá.
- Production chạy một host, không HA/SLA; schema Payment/Notification áp thủ công.
