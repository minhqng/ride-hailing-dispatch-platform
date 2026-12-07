# TỚI — Tính năng và luồng sản phẩm (mở rộng sau 05D)

> **Ngày:** 2026-11-27 · **Worktree:** `leader-ui-v2-toi`, nhánh `main`
> **Vai trò:** tài liệu tổng hợp tính năng/luồng sau bộ playbook `05A–05D`.
> **Cách đọc:** “Thực” = đọc thấy code/API và luồng đã nối tới client hoặc có
> contract rõ; “Cấu hình” = hành vi phụ thuộc config/seed/credential, không phải
> logic sản phẩm đầy đủ; “Chưa có” = không thấy triển khai trong phạm vi đã đọc.
> Tài liệu mô tả **code và tài liệu đang có**, không phải biên bản E2E. Không có
> claim hai thiết bị/no-adb nếu chưa có receipt tương ứng.

Tài liệu này không thay thế `00`–`05D`. Khi có xung đột, contract `00`–`05D`
thắng; các ghi chú “đính chính tài liệu cũ” ở §9.2 chỉ giải thích chênh lệch
giữa tài liệu và code hiện tại.

---

## 1. Ma trận tính năng Rider / Driver / Admin

### 1.1 Bảng trạng thái

| Năng lực | Rider | Driver | Admin | Trạng thái | Ghi chú ngắn |
|---|---|---|---|---|---|
| Đăng ký, đăng nhập, refresh rotation, logout | Có | Có | — | **Thực** | Access 15 phút, refresh 30 ngày; logout thu hồi session |
| Duyệt tài xế và gate `driverApproved` | Thấy màn hình chờ | Bị chặn UI + 403 | API theo `id` | **Thực** | Chưa có danh sách chờ/audit/UI |
| Khoá đăng nhập sai 5 lần/15 phút | Có | Có | — | **Thực** | Theo account + IP, in-process |
| Home map, GPS thật, trạng thái quyền/GPS tắt | Có | Có | — | **Thực** | MapLibre/OpenFreeMap; không bịa toạ độ |
| Tìm điểm đến OSM + nhập toạ độ tay | Có | — | — | **Thực** | Nominatim giới hạn Việt Nam, 5 kết quả, timeout 5 giây |
| Quote 3 hạng, breakdown, quote lock | Có | Nhận giá trong offer | — | **Thực** | `p1-v1`, TTL 5 phút, route hash |
| Thanh toán tiền mặt | Có | Có | — | **Thực** | Payment simulator; tiền mặt thu ngoài app |
| Thẻ/ví | UI hiện nhưng tắt | — | — | **Chưa có** | API contract có `CARD/WALLET`, nhưng không có provider thật |
| Promo `TOI20`, `XEMAY15` | Có | Thấy cước sau giảm | Cấu hình | **Cấu hình** | Mã nằm trong deployment config, không có bảng promo toàn cầu |
| Tạo chuyến + idempotency | Có | — | — | **Thực** | `POST /rides`, `quoteId` tùy chọn |
| Matching theo vòng/stage + offer | Theo dõi trạng thái | Offer hiện tại | — | **Thực** | Offer TTL mặc định 30 giây; demo khuyến nghị 300 giây |
| Active trip: driver card, route, driver dot | Có | Có | — | **Thực** | Thiếu vị trí thì ẩn marker, không nội suy |
| Pickup PIN | Đọc PIN | Nhập PIN | — | **Thực** | 6 số, hạn 30 phút, sai 5 lần khoá 15 phút |
| Chat trong chuyến | Có | Có | — | **Thực** | Poll 2 giây, read receipt/unread; đóng khi terminal |
| Huỷ chuyến trước khi start | Có | — | — | **Thực** | Không huỷ sau `IN_PROGRESS`; chưa áp phí huỷ |
| Arrive / start / complete | Theo dõi | Có | — | **Thực** | Start cần payment authorized + PIN verified |
| Unable-to-pickup / Ride Rescue | Thấy `RECOVERING` | Báo unable, bị `Superseded` | — | **Thực** | Tối đa 1 chu kỳ; replacement cần config |
| Receipt + rating 1–5 + tip | Có | Tổng hợp rating | — | **Thực** | Receipt chỉ sau terminal; 1 rating/chuyến |
| Rider history | Có | — | — | **Thực** | Keyset cursor; filter client trên trang đã tải |
| Driver trips theo từng chuyến | — | Chỉ aggregate ngày | — | **Chưa có** | Không có endpoint per-trip history |
| Membership | Có | — | Override config | **Thực** | Backend + thẻ trong Account; override là config |
| Driver earnings | — | Gross/tip/total | — | **Thực** | API có net fields; UI mới hiển thị gross |
| SSE snapshot | Có | Có | — | **Thực** | Heartbeat 15 giây; không replay/Last-Event-ID |
| Chat read/unread | Có | Có | — | **Thực** | `otherLastRead*`, `unreadCount`, badge 5 giây |
| FCM | Client/token | Client/token | Credential | **Cấu hình** | Backend-origin smoke đã có; production project chưa |
| HyperIsland / Super Island | — | Code extras | — | **Cấu hình** | Phụ thuộc Xiaomi/HyperOS; chưa có biên bản thiết bị |
| Nearby drivers | Chỉ demo/debug | — | — | **Thực** backend | Production home không render; demo dùng marker mẫu |
| Admin console, danh sách chờ, audit | — | — | — | **Chưa có** | Chỉ API duyệt/enable/disable bằng `id` + admin key |
| Admin pricing/promo/membership | — | — | Config file | **Cấu hình** | Không có CRUD/audit |

### 1.2 Cách đọc ma trận

- **“Thực” không đồng nghĩa “đã E2E”**: ví dụ quote, chat, SSE, PIN, earnings đều
  có code/API và test file, nhưng repo chưa có biên bản chạy hai thiết bị
  no-adb. `docs/SYSTEM-OVERVIEW.md` mục 7 và `docs/PILOT-BACKLOG.md` P0-2 nói rõ
  điều này.
- **“Cấu hình”** thường là các quyết định triển khai có thể đổi mà không sửa
  logic: mã promo, offer TTL, membership override, danh sách tài khoản demo,
  credential FCM, URL công khai.
- **“Chưa có”** là không thấy implementation, không phải “đang ẩn sau feature
  flag”. Các mục này được liệt kê lại ở §9.

---

## 2. Luồng Rider

### 2.1 Auth và role

Rider đăng ký bằng email hoặc số điện thoại, đăng nhập và nhận access token
15 phút + refresh token 30 ngày. Refresh xoay vòng một lần; logout thu hồi
session và xoá token cục bộ. Sai mật khẩu bị khoá sau 5 lần trong 15 phút
(`docs/SYSTEM-OVERVIEW.md` §3.1, §9; `backend/src/Services/Identity/LoginAttemptLimiter.cs`).

Role do server quyết định, không phải toggle local. Tài khoản Driver chưa duyệt
vẫn đăng nhập được nhưng Android chặn vào shell tài xế; token mang claim
`driverApproved=false` và Gateway/Driver/Trip trả `403 DRIVER_NOT_APPROVED` nếu
gọi API tài xế. Sau khi admin duyệt, token cũ vẫn mang claim cũ cho tới khi
refresh/đăng nhập lại — đây là hành vi cần nói khi demo
(`docs/SYSTEM-OVERVIEW.md` §4.1; `docs/PILOT-BACKLOG.md` P0-1).

### 2.2 Home map và GPS

Rider Home là bản đồ full-bleed dùng MapLibre + style OpenFreeMap (dữ liệu OSM),
có attribution `© OpenFreeMap · © OpenStreetMap`. Điểm đón lấy từ
`LocationManager` thật. UI có các trạng thái: chưa cấp quyền, bị từ chối, GPS
tắt, timeout, và có fix hợp lệ. Khi không có fix, app **không** vẽ một toạ độ
giả; map hiển thị trạng thái trung tính và hành động thử lại
(`android/presentation/src/main/java/dev/ridehailing/mobile/presentation/rider/home/RiderHomeScreen.kt`;
`.../presentation/map/RideMap.kt`).

### 2.3 Tìm điểm đến OSM và toạ độ tay

Ô tìm kiếm gọi Nominatim với `countrycodes=vn`, `accept-language=vi`, tối đa 5
kết quả, timeout 5 giây, có User-Agent theo policy. Có reverse geocode để đổi
toạ độ thành nhãn dễ đọc. Nếu mạng lỗi hoặc không có kết quả, UI hiện lỗi/empty
state; người dùng vẫn có thể nhập toạ độ thủ công và toạ độ được validate
(`android/.../rider/booking/search/NominatimRiderPlaceSearch.kt`).

### 2.4 Quote, hạng xe, thanh toán, promo

`POST /quotes` là nguồn giá duy nhất cho preview. Server tính `p1-v1` theo hạng
xe, km, phút, surge theo khung giờ, promo và membership; trả breakdown additive
gồm base/distance/time/booking/surge/promo/membership/VAT/total. Quote có
`quote-v2`, TTL 5 phút, lưu snapshot + route hash
(`docs/TRIP-QUOTE.md`; `docs/PRICING-ENGINE.md` §2–4).

UI cho chọn `MOTORBIKE / CAR / LARGE_CAR`; mỗi lần đổi hạng sẽ gọi quote mới.
Payment chỉ bật `CASH`; `CARD` và `WALLET` vẫn hiện nhưng bị disable và copy nói
rõ lý do. Promo chỉ được gửi sau khi người dùng bấm áp dụng; mã do server
validate, không có discount tự tính ở client. Khi quote hết hạn hoặc stale, nút
đặt xe bị chặn và UI yêu cầu refresh
(`android/.../rider/booking/RiderBookingViewModel.kt`;
`.../rider/booking/MapFirstBookingForm.kt`).

### 2.5 Tạo chuyến

`POST /rides` nhận hạng, payment method, `quoteId` và promo. Nếu có `quoteId`,
Trip kiểm tra chủ sở hữu, hạn, điểm đón/trả, hạng, payment, promo, route hash và
price version rồi đóng băng đúng snapshot; không tính lại. Sai/hết hạn trả
`QUOTE_INVALID` hoặc `QUOTE_EXPIRED` trước khi ghi. Idempotency key chống tạo
trùng khi retry/double-tap (`docs/PRICING-ENGINE.md` §4;
`backend/src/Services/Trip/Api/CreateRideEndpoints.cs`).

Điểm cần nói rõ: API vẫn chấp nhận `POST /rides` **không có** `quoteId` để tương
thích, dù UI production chặn submit khi quote stale. Đây là gap `P1-5` trong
`docs/PRE-DEMO-AUDIT.md`, không phải quote lock đã bị bỏ.

### 2.6 Matching

Sau khi tạo chuyến, Rider thấy trạng thái tìm kiếm → có tài xế được giữ chỗ →
tài xế nhận → PIN. Client đọc snapshot chuẩn và có thể dùng SSE; countdown/offer
chỉ là presentation. Rider không thấy danh tính tài xế cho tới khi assignment
hiện tại được Trip trả về (`docs/SYSTEM-OVERVIEW.md` §3.5–3.6;
`docs/TRIP-REALTIME.md`).

### 2.7 Active trip: driver card, route, driver dot

Màn hình active trip vẽ điểm đón/trả, route Valhalla và vị trí tài xế hiện tại.
Driver card lấy từ `GET /rides/{tripId}/driver-profile`; vị trí lấy từ
`GET /rides/{tripId}/driver-location` (Trip gọi Driver service-only). Cả hai
đều yêu cầu Rider sở hữu chuyến và chuyến đang active/assigned. Nếu thiếu vị
trí, marker bị ẩn; app không nội suy toạ độ. Driver profile có thể null
displayName/rating; UI không bịa (`docs/TRIP-REALTIME.md` §“Rider map current
driver location”, §“Rider active-trip driver profile”).

### 2.8 Pickup PIN

Sau khi có assignment, server tạo một `PickupChallenge` gắn với
`tripId + matchingRound + reservationId + driverId`. PIN 6 chữ số, hạn 30 phút.
Rider đọc PIN qua authenticated state. Driver nhập PIN; sai được trả số lần
còn lại, sai 5 lần trong 15 phút bị khoá 15 phút. Start bị chặn nếu challenge
chưa `VERIFIED`, hết hạn, bị revoke hoặc không thuộc assignment hiện tại
(`backend/src/Services/Trip/Application/PickupChallengeFactory.cs`;
`.../PickupChallengeService.cs`;
`backend/src/BuildingBlocks/Security/PickupPinAttemptPolicy.cs`).

PIN không phải credential tài khoản, không xuất hiện trong notification/log
chung. Rescue revoke challenge cũ trước khi assignment mới active.

### 2.9 Chat

Chat mở khi chuyến đã có tài xế và chưa terminal:
`DRIVER_RESERVED`, `DRIVER_ACCEPTED`, `DRIVER_ARRIVED`, `READY_TO_START`,
`IN_PROGRESS`. Nội dung text tối đa 500 ký tự, không control character. UI poll
2 giây khi màn hình mở; badge chưa đọc poll 5 giây. Có `clientMessageId` chống
trùng, read receipt (`otherLastRead*`), `unreadCount`, giới hạn 20 tin/phút/
người gửi/chuyến. Terminal trả `409 CHAT_CLOSED`; lịch sử vẫn lưu trong DB
nhưng endpoint không mở lại (`docs/TRIP-CHAT.md`;
`android/.../presentation/chat/TripChatViewModel.kt`).

### 2.10 Huỷ chuyến

Rider chỉ huỷ được trước khi chuyến start (`MATCHING` đến trước
`IN_PROGRESS`). UI có dialog xác nhận và trạng thái conflict khi version đã
thay đổi; sau khi xác nhận, Trip chuyển terminal `CANCELLED` và cleanup
reservation/matching theo policy. Không có huỷ giữa chuyến, không có phí huỷ
được áp trong slice này (`android/.../rider/activetrip/RiderActiveTripViewModel.kt`;
`docs/PRICING-ENGINE.md` §8).

### 2.11 Receipt và rating

Receipt chỉ mở sau terminal (`COMPLETED`, `CANCELLED`, `MATCH_FAILED`). Response
có fare, tip, discount, total, charged, payment method/status, breakdown
thuế/commission/driver net, membership tier/discount và rating nếu có. Rider
đánh giá 1–5 sao + tip; mỗi chuyến một rating; retry giống hệt trả canonical
success, khác nội dung trả `RATING_CONFLICT`
(`docs/TRIP-PRODUCT-PARITY.md` §3–4; `docs/PRICING-ENGINE.md` §7).

Hai giới hạn cần nói:

1. UI receipt gộp promo + membership thành một dòng “Ưu đãi / thành viên”; chưa
   tách dòng membership riêng dù payload có `membershipDiscountMinor`
   (`android/.../rider/history/RiderTripHistoryReceiptSheet.kt`).
2. Dòng “Đã thu” lấy `chargedMinor` (= total khi completed) kể cả khi payment
   status mới là `AUTHORIZED`. Với tiền mặt, đây **không** phải bằng chứng tài
   xế đã thu tiền. Đây là P0-4 trong `docs/PILOT-BACKLOG.md`.

### 2.12 History

`GET /rides?limit=20&cursor=...` trả active + terminal của đúng Rider, keyset
`created_at DESC, trip_id DESC`, cursor opaque. UI lọc all/completed/cancelled
trên các trang đã tải (filter presentation, không phải server filter) và mở lại
receipt/rating (`docs/TRIP-PRODUCT-PARITY.md` §5;
`android/.../rider/history/RiderTripHistoryScreen.kt`).

### 2.13 Membership

Thẻ membership nằm trong Rider Account, đọc `GET /membership/me`: tier hiện tại,
quyền lợi, thống kê 30 ngày, tiến độ lên hạng kế. Sau khi chuyến hoàn tất,
Driver complete gọi recompute trong cùng transaction nên hạng có thể lên ngay.
Chi tiết công thức ở §5 (`android/.../rider/membership/RiderMembershipSection.kt`;
`docs/MEMBERSHIP.md`).

### 2.14 Process death / recovery

Rider chỉ lưu **recovery reference** (account scope, activeTripId, màn hình
gần nhất), không lưu các boolean như `driverAssigned=true` hay
`paymentCaptured=true`. Khi app bị kill/relaunch, app đọc lại canonical
`/rides/active` (hoặc trip id đã lưu) rồi render; nếu trip đã terminal/không
còn visible thì về Home. Đây là lý do SSE/FCM chỉ là tín hiệu, không phải
authority (`docs/01-trip-matching-safety-contract.md` §3.10;
`docs/SYSTEM-OVERVIEW.md` §3.6).

---

## 3. Luồng Driver

### 3.1 Login và duyệt tài khoản

Driver tự đăng ký ở trạng thái chờ. Android hiện màn hình chờ và không cho vào
shell tài xế khi `driverApproved=false`. Backend cũng chặn: Gateway, policy
`Driver` của Driver và Trip trả `403 DRIVER_NOT_APPROVED` nếu token chưa duyệt,
kể cả khi bỏ qua app (`docs/SYSTEM-OVERVIEW.md` §4.1).

Duyệt hiện bằng API `POST /auth/accounts/{id}/approve` (và `enable`/`disable`)
với header admin key; **chưa có** endpoint danh sách chờ, UI admin hay audit ai
duyệt/khi nào. Sau khi duyệt phải refresh/đăng nhập lại để token mang claim
mới. Admin key phải ở ngoài repo (`docs/PILOT-BACKLOG.md` P0-6).

### 3.2 Online và gửi vị trí

Go-online chỉ hợp lệ khi có quyền vị trí, location service bật và backend
reachable. Khi online, foreground service gửi mẫu GPS thật; mẫu được buffer có
giới hạn và conflate trước khi upload. Go-offline dừng tracking, dọn session.
App kill/relaunch có recovery; không tracking khi offline hoặc backend không
sẵn sàng. Lỗi upload hiện trạng thái riêng, không tự đổi Driver sang AVAILABLE
(`docs/SYSTEM-OVERVIEW.md` §4.2;
`android/.../presentation/driver/home/DriverHomeViewModel.kt`;
`android/app/src/main/java/dev/ridehailing/mobile/service/LocationForegroundService.kt`).

### 3.3 Offer: accept / reject / expire

Driver nhận offer hiện tại kèm countdown. Countdown chỉ là presentation; server
mới là nguồn expiry. `POST /driver/trips/{id}/accept` idempotent theo assignment;
reject gửi reason, expire chỉ được gửi sau deadline và server có thể trả
`NotExpired` nếu offer vẫn còn. Offer TTL mặc định 30 giây; checklist demo
khuyến nghị đặt 300 giây cho cả Trip và Driver
(`docs/SYSTEM-OVERVIEW.md` §4.3;
`backend/src/Services/Trip/Api/DriverOfferEndpoints.cs`;
`android/.../driver/offer/DriverOfferScreen.kt`).

Stale/duplicate accept được xử lý theo snapshot chuẩn: accept cũ không tạo
chuyến thứ hai, offer đã expired trả conflict và UI yêu cầu refresh.

### 3.4 Arrive, PIN, start, complete

- `POST /driver/rides/{id}/arrived` ghi `DRIVER_ARRIVED` + `arrivedAt`, idempotent
  theo `(tripId, reservationId, matchingRound, expectedVersion)`.
- Driver nhập PIN tại điểm đón; verify thành công mới được start.
- `start` chỉ hợp lệ khi Trip đang `READY_TO_START` (hoặc `DRIVER_ARRIVED` đã
  payment-authorized), đúng assignment, payment authorized và challenge
  `VERIFIED`.
- `complete` chỉ hợp lệ sau start; Trip ghi `completedAt`, cập nhật membership
  Rider trong cùng transaction, và vẫn terminal dù capture sau đó lỗi.
- Với chuyến CASH đã hoàn tất, tài xế được phân công xác nhận toàn bộ cước qua
  `POST /driver/rides/{id}/cash-collection`. Yêu cầu dùng phiên tài xế hiện tại,
  assignment và phiên bản chuyến hợp lệ. Gửi lại cùng mã thao tác và dữ kiện
  trả về xác nhận đã lưu. Khoản tip ngoài ứng dụng không thuộc số cước xác nhận.

Nguồn: `docs/TRIP-PRODUCT-PARITY.md` §2; `docs/SYSTEM-OVERVIEW.md` §4.4–4.6;
`backend/src/Services/Trip/Api/DriverTripEndpoints.cs`.

### 3.5 Unable-to-pickup / Ride Rescue

Driver có nút “Không thể đón khách” ở các trạng thái trước start. Lệnh
`POST /rides/{tripId}/unable-to-pickup` gửi kèm `expectedVersion`,
`reservationId`, `matchingRound`; server xác minh actor + assignment + state +
rescue count. Chuyến sang `RECOVERING`, challenge/PIN cũ bị revoke, reservation
cũ được release có fencing. Nếu release UNKNOWN, chuyến ở `RECOVERING` và phải
reconcile đúng reservation đó; không mở round mới. Khi cleanup conclusive,
`matchingRound += 1`, chuyến về `MATCHING`, giữ nguyên `tripId` và
`FareSnapshot`; replacement nhận PIN mới. Tối đa **một** chu kỳ rescue
(`docs/01-trip-matching-safety-contract.md` §6.9;
`backend/src/Services/Trip/Domain/Trip.cs` `StartRescue`;
`backend/src/Services/Trip/Api/DriverRideEndpoints.cs`).

Không có state tên `REPLACING` trong code. “Replacement” là một round matching
mới sau `RECOVERING`; Driver cũ thấy UI `Superseded`, mất quyền thao tác. Nếu
replacement bị release trước accept, Trip terminal bằng
`CANCELLED(RESCUE_NO_DRIVER)` thay vì rescue vô hạn.

**Giới hạn vận hành quan trọng:** replacement round cần bật
`Matching:ReplacementAuthority:Enabled` + `TripReplacementAuthority` và
`ReplacementTransport:Enabled` + `DriverReplacementEvidence`; stack integration
mặc định chỉ bật `Matching:Ordinary:Enabled`. Nếu thiếu, lệnh unable vẫn được
nhận nhưng không có offer replacement. `scripts/demo/README-driver-bot.md` ghi
rõ điều kiện này.

### 3.6 Chat

Driver dùng cùng endpoint chat với Rider; quyền được suy ra từ
`trips.assigned_driver_id`. Khi rescue đổi assignment, Driver cũ mất quyền đọc/
gửi, Driver mới thấy hội thoại. Chat đóng ở terminal. Không có push/WebSocket;
poll 2 giây khi màn hình mở (`docs/TRIP-CHAT.md` §“Who may chat”, §“Trip states”).

### 3.7 Earnings

`GET /driver/earnings/summary|daily?days=30` trả số chuyến completed, số
payment-authorized/captured, gross fare, tips, total, theo hạng và theo ngày UTC.
API còn trả `taxMinor`, `commissionMinor`, `driverNetMinor`, `netTotalMinor`.
Đây là **projection gross** của Trip, không phải payout/ngân hàng
(`docs/TRIP-EARNINGS.md`; `docs/PRICING-ENGINE.md` §7).

UI Driver Income hiện chỉ hiển thị gross/tip/total và chart theo ngày; chưa
parse/hiển thị commission/tax/net, dù backend đã có field. Đây là P1-6 trong
`docs/PILOT-BACKLOG.md` (`android/.../driver/income/DriverIncomeScreen.kt`).

### 3.8 Trips

Tab Trips của Driver không phải lịch sử từng chuyến. Backend không có endpoint
per-trip history cho Driver; UI dựng danh sách từ daily earnings aggregate
(ngày, số chuyến, gross, tip, total) và có thể mở active trip nếu đang phục vụ.
Không có route/fare của từng chuyến trong tab này
(`android/.../driver/trips/DriverTripsScreen.kt`).

### 3.9 Account và logout

Account hiển thị trạng thái dispatch, thông tin xe/profile nếu server có, rating
nếu có, và logout. Field thiếu hiện “Đang cập nhật”, không bịa. Logout dừng
tracking, thu hồi session và xoá token; không tự mutate Trip/Driver business
state (`android/.../driver/account/DriverAccountScreen.kt`;
`docs/00-product-scope-flows.md` §4.2).

### 3.10 Recovery

Driver lưu session/recovery reference, không lưu trip truth. Sau process death,
app đọc lại `/driver/state` + `/driver/rides/active`, rồi route tới Home, Offer,
Accepted/Arrived/ReadyToStart/InProgress hoặc Superseded. FGS không tự khởi động
lại nếu platform không cho; UI phải hiện trạng thái và cho người dùng resume
(`docs/05D-member-d-driver-location-android.md` D-W05, D-W13;
`docs/SYSTEM-OVERVIEW.md` §4.2).

---

## 4. Pricing P1/P2

### 4.1 Bảng giá P1 (`p1-v1`)

Tiền là số nguyên VND (minor unit = đồng). Bảng có version; nếu config
`Pricing:TableVersion` hoặc region không hợp lệ, Trip fail startup thay vì fall
back im lặng (`docs/PRICING-ENGINE.md` §1).

| Hạng | Base | Km đầu đã gồm | Mỗi km | Mỗi phút | Booking | Tối thiểu |
|---|---:|---:|---:|---:|---:|---:|
| `MOTORBIKE` | 12.000 | 1 km | 10.000 | 300 | 2.000 | 20.000 |
| `CAR` | 25.000 | 1 km | 15.000 | 500 | 5.000 | 55.000 |
| `LARGE_CAR` | 35.000 | 1 km | 20.000 | 700 | 5.000 | 85.000 |

`GET /pricing/tiers` là projection read-only cho nhãn “từ ...” ở Home; không
khoá giá và không cần destination (`docs/PRICING-ENGINE.md` §1).

### 4.2 Công thức và thứ tự

```text
subtotal        = base + distance + time + booking
minAdjustment   = max(0, minimumFare - subtotal)
fareBeforeSurge = subtotal + minAdjustment
surge           = round(subtotal * surgeBps / 10000)
rideGross       = subtotal + surge
promoDiscount   = eligible ? min(cap, percentOrFixed) : 0
afterPromo      = max(0, rideGross - promoDiscount)
membershipDisc  = round(afterPromo * membershipBps / 10000), capped
afterMembership = max(0, afterPromo - membershipDisc)
minAdjustment   = max(0, minimumFare - afterMembership)
preTax          = afterMembership + minAdjustment + tolls + parking + waiting
tax             = INCLUDED ? round(preTax * vat / (1 + vat))
                           : round(preTax * vat)
total           = preTax + (EXCLUDED ? tax : 0)
commissionBase  = total - tax
commission      = round(commissionBase * commissionRate)
driverNet       = max(0, commissionBase - commission)
```

Quy tắc làm tròn duy nhất: **round half away from zero** về đồng nguyên. Breakdown
phải additive; không có bước làm tròn toàn cục thứ hai
(`docs/PRICING-ENGINE.md` §2).

Fixture route `10.772,106.698 → 10.818,106.652` (~7,17 km, ~17,21 phút
straight-line) cho kết quả golden:

| Hạng | Total | Tax 8% included | Commission 20% | Driver net |
|---|---:|---:|---:|---:|
| MOTORBIKE | 80.861 | 5.990 | 14.974 | 59.897 |
| CAR | 131.153 | 9.715 | 24.288 | 97.150 |
| LARGE_CAR | 175.444 | 12.996 | 32.490 | 129.958 |

Đây là fixture, không phải giá production cho cùng toạ độ trong traffic.

### 4.3 Route metrics

`IRouteMetricsProvider` gọi Valhalla `POST /route` với costing `motorcycle` cho
MOTORBIKE và `auto` cho CAR/LARGE_CAR, đơn vị km. Timeout mặc định 2 giây;
cache in-memory keyed theo pickup/dropoff làm tròn 5 chữ số (~1,1 m) + tier,
TTL 5 phút. Route hash là SHA-256 trên toạ độ đã làm tròn, tier, bucket 100 m và
source, để chấp nhận jitter nhỏ nhưng từ chối route khác materially
(`docs/PRICING-ENGINE.md` §3).

Failure policy: Development dùng Haversine (`STRAIGHT_LINE`); Production fail
closed `503 ROUTE_UNAVAILABLE`; `Pricing:AllowStraightLineFallback=true` mới cho
phép fallback rõ ràng. Không có chuyện “route lỗi thì tự đổi giá”.

### 4.4 Surge

Surge là bucket giờ local Hà Nội (UTC+7, không DST): mặc định 17:00–19:59,
`Bps=2000` (+20%), cap `MaxBps=5000` (+50%). `SurgeBps` được lưu trong
FareSnapshot và trả về `surgeMinor` + `surgeMultiplier`. Không client/header/
query nào được gửi multiplier. Đây là **cấu hình theo giờ**, không phải demand
engine (`docs/PRICING-ENGINE.md` §5).

### 4.5 Promo

Promo là deployment config: code, percent/fixed, `MaxDiscountMinor`,
`MinSubtotalMinor`, active window, `Active`. Code case-insensitive, chuẩn hoá
upper-case, một mã/chuyến. Unknown/inactive/out-of-window trả
`400 PROMO_INVALID`; dưới `MinSubtotalMinor` cũng bị từ chối, không silently
ignore. Code + discount được đóng băng trong snapshot
(`docs/PRICING-ENGINE.md` §6).

Cấu hình hiện tại trong `backend/src/Services/Trip/appsettings.json`:
`TOI20` (20%, cap 30.000đ, min 50.000đ) và `XEMAY15` (fixed 15.000đ, min
30.000đ). Không có bảng ngân sách/giới hạn dùng toàn cầu.

### 4.6 VAT và commission

Mặc định `Tax:Mode=INCLUDED`, `VatRate=0.08`; tax vẫn được lưu để receipt hiển
thị. Commission mặc định 20%, tính trên phần tax-exclusive của Rider; driver net
= tax-exclusive − commission. Tip cộng sau tax/commission và không bị Trip đánh
thuế (`docs/PRICING-ENGINE.md` §7).

### 4.7 Quote lock

`POST /quotes` (`quote-v2`) lưu snapshot đầy đủ, route hash, tier, payment,
promo, `expiresAt` (5 phút) trong `trip_quotes`. `CreateRide` với `quoteId`:

1. quote phải thuộc Rider đang đăng nhập;
2. `now < expiresAt`, nếu không `QUOTE_EXPIRED`;
3. pickup/dropoff, tier, payment, promo phải khớp;
4. recompute route hash và yêu cầu cùng route/source;
5. yêu cầu `p1-v1` và amount additive/không đổi;
6. đóng băng snapshot, **không re-price**.

Mọi mismatch là `QUOTE_INVALID` trước khi ghi. Legacy quote thiếu breakdown
không redeem được. Retry idempotent được resolve từ claim đã commit trước, nên
retry sau khi quote hết hạn vẫn replay đúng chuyến
(`docs/PRICING-ENGINE.md` §4; `docs/TRIP-QUOTE.md` §“Redemption”).

### 4.8 Receipt và earnings fields

Receipt giữ các field cũ `fareMinor`, `tipMinor`, `discountMinor`, `totalMinor`,
`chargedMinor` và thêm `pricing` breakdown, `taxMinor`, `taxMode`,
`commissionMinor`, `driverNetMinor` (fare net, tip excluded),
`membershipTier`, `membershipDiscountMinor`. Earnings summary/daily giữ
gross/tips/total và thêm `taxMinor`, `commissionMinor`, `driverNetMinor`,
`netTotalMinor`, cùng fields theo tier/ngày
(`docs/PRICING-ENGINE.md` §7; `docs/TRIP-EARNINGS.md`).

Receipt CASH chỉ ghi số tiền đã thu khi có xác nhận của tài xế cho assignment
hiện tại. Chuyến CASH trước khi có xác nhận vẫn hiển thị chờ xác nhận, kể cả khi
Payment simulator đã capture. Với thanh toán mô phỏng, `chargedMinor` chỉ gồm
cước capture. Tip được lưu riêng và có trạng thái chưa thu hoặc ngoài ứng dụng.
`GET /driver/earnings/trips` phân trang lịch sử thu nhập của tài xế đang đăng
nhập. Thu nhập là số liệu dự kiến từ fare đã khoá. Chuyến cũ thiếu breakdown được
đánh dấu riêng trong lịch sử và các tổng hợp.

### 4.9 P2 — chưa có

`p2-v1`, dynamic/demand pricing, ML surge, traffic feed/ETA promise, promo
budget/global-use, toll/parking/waiting lifecycle, cancellation-fee wiring,
multi-stop/scheduled pricing, price lock dài hạn và settlement/payout đều
**chưa có**. `PricingInputs` có hook cho toll/parking/waiting nhưng quote/create
hiện truyền 0; `CancellationFeePolicy` có code nhưng cancel endpoint không áp vì
thiếu timestamp/adjustment bền vững (`docs/PRICING-ENGINE.md` §8, §10;
`docs/00-product-scope-flows.md` §3.4).

---

## 5. Membership

### 5.1 Hạng và ngưỡng

| Hạng | Chuyến completed+paid | Chi tiêu 30 ngày | Giảm |
|---|---:|---:|---:|
| BRONZE | — | — | 0% |
| SILVER | 5 | 1.000.000đ | 3% |
| GOLD | 20 | 5.000.000đ | 5% |
| PLATINUM | 50 | 15.000.000đ | 8% |

Mặc định đủ **một trong hai** ngưỡng (`RequireBothThresholds=false`); đặt
`true` để yêu cầu cả hai. Window mặc định 30 ngày trượt, kết thúc tại thời điểm
request. Chỉ `COMPLETED` được tính; CANCELLED/MATCH_FAILED bị loại. “Paid” nghĩa
là có xác nhận thu tiền của tài xế với CASH, hoặc Payment đã authorize với
phương thức khác. Spend là
`fare_amount_minor` đã đóng băng sau discount, không gồm tip
(`docs/MEMBERSHIP.md` §“Tiers”, §“Storage”).

### 5.2 Thứ tự discount, cap, minimum

```text
base + distance + time + booking
  → surge
  → promo
  → membership discount (rate, cap 50.000đ/chuyến)
  → minimum-fare clamp
  → tolls/parking/waiting
  → tax
```

Discount membership tính trên **post-promo** amount, cap mặc định 50.000đ, và
không thể làm fare thấp hơn minimum. Vì minimum clamp chạy sau discount, chuyến
ngắn vẫn có thể trả đúng giá tối thiểu của hạng. Quote lock đóng băng luôn
tier/discount; `CreateRide` không quote thì resolve membership hiện tại; không
field request nào chọn được tier (`docs/MEMBERSHIP.md` §“Pricing integration”).

### 5.3 Override và tiến độ

Override là deployment config, không phải HTTP input. Ví dụ
`Membership:Overrides:rider-demo = GOLD`: account này resolve GOLD + 5% ngay cả
khi chưa có chuyến; row `isOverride=true` được persist lần đọc đầu. Xoá override
sau demo để về tier tính toán. Đây là seed demo, không phải admin API
(`docs/MEMBERSHIP.md` §“Demo seed”).

`GET /membership/me` trả `tier`, `isOverride`, `nextTier`, `benefits`,
`stats` 30 ngày, `progress` (trips/spend/overall; `null` ở PLATINUM) và
`updatedAt`. Row được recompute idempotent khi complete; concurrent first insert
được giải quyết bằng primary key (`docs/MEMBERSHIP.md` §“Endpoint”, §“Storage”).

### 5.4 Giới hạn

Không có điểm/expiry/downgrade schedule/points ledger; không có refund marker
(hiện chỉ loại terminal state); không có admin endpoint; override là config.
Backend + UI đã nối, nhưng chưa có biên bản E2E trên thiết bị.

---

## 6. Matching và Ride Rescue

### 6.1 Vòng, stage, GEO

Matching chạy theo `MatchingRound` (bắt đầu round 1; chỉ tăng sau rescue) và
tối đa 3 stage:

| Stage | Bán kính | Candidate budget | Ý nghĩa |
|---|---:|---:|---|
| S0 | 1.000 m | 5 | Precision-first |
| S1 | 3.000 m | 10 | Mở rộng cân bằng |
| S2 | 6.000 m | 20 | Mở rộng cuối, có bound |

Stage phải mở rộng đơn điệu; S0 chỉ sang S1 khi **mọi** attempt hiện tại
conclusive, S1 → S2 tương tự, S2 hết → `NO_DRIVER`. UNKNOWN không được phép mở
stage tiếp cho tới khi reconcile xong. Cấu hình nằm trong
`backend/src/Services/Matching/Domain/ProgressiveMatchingPolicy.cs`; freshness
mặc định 60 giây (`MatchingPolicy.cs`).

Discovery dùng Redis GEO projection (`driver:candidates`) + metadata; ứng viên
phải `AVAILABLE`, location fresh, trong radius, compatible vehicle và chưa bị
reject conclusive. Redis/marker chỉ là discovery; assignment thật do Driver
reservation authority quyết định. Ranking deterministic theo snapshot + config,
có tie-break ổn định; không dùng ML/demographic/rating
(`docs/00-product-scope-flows.md` §4.5; `docs/01-trip-matching-safety-contract.md`
§7).

### 6.2 `GET /nearby-drivers` — read model riêng tư

Backend Matching có endpoint Rider-only trả về **cell 250 m**, không trả driver
id/toạ độ thô. `radiusMeters` mặc định 1.000, clamp 200–5.000; `maxResults`
mặc định 8, clamp 1–20. Cell có dưới 3 driver bị suppress (k-anonymity); count
chỉ trả bucket; response có `hintOnly=true`, `projection=coarse-cells-v1`,
`Cache-Control: no-store`. Redis lỗi trả `503 DEPENDENCY_UNAVAILABLE`, không trả
“empty world” (`docs/MATCHING-REALTIME.md` §1).

Tuy nhiên, **production Rider Home hiện không render nearby cells/markers**.
Màn hình TỚI demo/debug có vẽ marker xe mẫu (`ToiDemoData.nearbyCars`) và chỉ
dùng API cho advisory label. Vì vậy không nên nói “Rider thấy xe thật quanh
mình” khi demo production shell (`android/.../presentation/toi/ToiRiderHomeScreen.kt`).

### 6.3 Ride Rescue / replacement

Rescue là quyết định của Trip, không phải Matching tự rematch. Trigger hợp lệ:
`DRIVER_ACCEPTED`, `DRIVER_ARRIVED`, `READY_TO_START` (trước `IN_PROGRESS`).
Luồng:

1. Driver gửi unable kèm assignment hiện tại; Trip verify actor/version/round/
   reservation.
2. Trip → `RECOVERING`; revoke pickup challenge/PIN cũ.
3. Release **đúng** reservation cũ với fencing. UNKNOWN → ở `RECOVERING`,
   reconcile cùng reservation, không mở round mới.
4. Conclusive → `matchingRound += 1`, Trip → `MATCHING`, cùng `tripId` và
   `FareSnapshot`.
5. Replacement accept → assignment mới → PIN mới.
6. Driver cũ thành `Superseded`; late accept/start/reservation evidence của
   Driver cũ không thể advance Trip.
7. Không có replacement → `CANCELLED(RESCUE_NO_DRIVER)`; replacement bị release
   trước accept cũng terminal theo policy, không rescue vô hạn.

Payment authorization đã có được giữ cho cùng Trip/Fare và tái sử dụng khi
replacement accept; không tạo logical charge thứ hai
(`docs/01-trip-matching-safety-contract.md` §6.9;
`backend/src/Services/Trip/Domain/Trip.cs` `StartRescue`,
`CancelAfterRescueNoDriver`).

### 6.4 Giới hạn hiện tại

- Tối đa **1** rescue/chuyến; không có handover giữa chuyến.
- Không có state `REPLACING`; chỉ `RECOVERING` → `MATCHING` round mới.
- Replacement round cần opt-in transport/evidence như §3.5; stack demo mặc định
  chỉ bật ordinary matching, nên rescue live có thể dừng ở `RECOVERING` nếu
  chưa cấu hình.
- Không có admin can thiệp/force rematch; không có rescue sau khi đã start.
- Không có ML/demand matching; stage/radius/budget là config.

---

## 7. Realtime và notification

### 7.1 SSE snapshot

Trip có hai endpoint SSE:

| Endpoint | Role | Ownership |
|---|---|---|
| `GET /rides/{tripId}/events` | Rider | `trips.rider_id` = subject |
| `GET /driver/rides/{tripId}/events` | Driver | `trips.assigned_driver_id` = subject |

Frame `snapshot` chỉ phát khi `statusVersion` đổi; `heartbeat` mỗi 15 giây;
stream đóng khi terminal, khi row không còn visible/unassigned, khi client
disconnect hoặc sau 10 phút. Không có `Last-Event-ID`/replay buffer; reconnect
đọc lại snapshot mới. Payload là đúng `TripSnapshotDto` mà actor đã đọc được,
không chứa PIN/bearer/operation key (`docs/TRIP-REALTIME.md`).

Gateway proxy stream, tắt buffering, flush từng chunk, giữ `text/event-stream`,
idle timeout 10 phút. Android `TripEventClient` đọc frame qua OkHttp, reconnect
có backoff và vẫn poll/refetch canonical state
(`backend/src/Gateway/MobileAuthorityRoutes.cs`;
`android/data/.../trip/TripEventClient.kt`).

**Giới hạn đã biết:** Android dùng chung OkHttp read timeout 10 giây, ngắn hơn
heartbeat 15 giây, nên stream idle có thể reconnect trước heartbeat đầu tiên;
backoff che lỗi nhưng đây vẫn là P1-7 trong `docs/PRE-DEMO-AUDIT.md`. SSE cũng
không có per-subject/global connection cap và không replay event.

### 7.2 Polling dự phòng

Polling là correctness path, không chỉ fallback. Active trip đọc canonical
snapshot theo nhịp; chat poll 2 giây khi mở; badge unread poll 5 giây. Khi SSE
lỗi/disconnect, ViewModel vẫn poll và refetch sau mỗi action. Notification/SSE
không bao giờ được dùng làm sự thật nghiệp vụ
(`docs/SYSTEM-OVERVIEW.md` §3.6; `docs/TRIP-REALTIME.md` §Caveats).

### 7.3 Chat read/unread

`GET /rides/{id}/messages` trả `items`, `nextAfterId`,
`otherLastReadMessageId`, `otherLastReadAt`, `unreadCount`. `POST .../messages/read`
gửi `lastMessageId`; cursor monotonic, replay idempotent, gửi id cũ không kéo
cursor lùi. `GET .../messages/unread` là badge summary. Tin của chính mình không
tính unread (`docs/TRIP-CHAT.md`).

### 7.4 FCM / HyperIsland

- **FCM client**: token lifecycle đã nối; debug/demo dùng Firebase project
  `ride-hailing-5451b`, topic `toi-demo`; release dùng token thật khi có
  `google-services.json`. Token không log/lưu unsafe.
- **Backend-origin FCM**: `scripts/demo/fcm-backend-smoke.ps1` đã có biên bản
  `notification_jobs.state=Delivered` với token debug thật; payload là
  **data-only**, nên đường hiển thị notification từ backend chưa được chứng
  minh đầy đủ. Production Firebase project/service account vẫn là việc triển
  khai.
- **Gateway**: `/notifications` đã có route trong `MobileAuthorityRoutes.cs`;
  stack Notification vẫn là compose opt-in (`compose.notification.yaml`).
- **HyperIsland/Super Island**: `ToiTripLiveUpdateNotifier` dựng
  `miui.focus.param`/`miui.focus.pics` khi protocol ≥ 3 và `canShowFocus`;
  đây là code path phụ thuộc thiết bị Xiaomi/HyperOS. Repo **chưa có** biên bản
  xác nhận Focus trên máy thật; checklist E2E yêu cầu “verified or documented”.

Nguồn: `docs/fcm-client-plan.md` (các mục 2026-11-27);
`android/app/src/main/java/dev/ridehailing/mobile/notification/ToiTripLiveUpdateNotifier.kt`;
`docs/E2E-PILOT-CHECKLIST.md` §4.

---

## 8. Demo script 8–10 phút

### 8.1 Preflight

1. Backend healthy: Gateway, Identity, Trip, Driver, Matching; Postgres/Redis/
   RabbitMQ/Valhalla sẵn sàng; migration pricing/membership/chat/identity đã áp.
2. Seed Driver authority + profile, approve account, cho Driver online gần điểm
   đón. Seed rider-demo; bật override GOLD nếu muốn khoe membership.
3. Đặt `DriverOffer:TtlSeconds=300` cho **cả Trip và Driver**; promo `TOI20`
   active; reset dữ liệu demo để không còn active trip/offer cũ.
4. Hai điện thoại Rider/Driver. Nếu release gate chưa đóng, dùng debug build và
   **nói rõ là debug**, không gọi là E2E release.
5. Chuẩn bị fallback: ảnh Home/quote/active/PIN/chat/receipt/membership/income;
   một clip 20–30 giây; `driver_bot.py` chỉ dùng khi được phép và phải disclose.
6. Che token, số điện thoại, địa chỉ đầy đủ, hostname/tunnel trên màn hình.

### 8.2 Timeline

| Phút | Việc làm | Kỳ vọng trên màn hình | Fallback | Điều phải nói |
|---|---|---|---|---|
| 0:00–0:25 | Mở đầu | Hai máy, một app | — | “Pilot, không phải production; tiền mặt; backend giữ sự thật” |
| 0:25–1:10 | Rider login → Home → GPS → tìm OSM | Map Hà Nội, điểm đón thật, kết quả OSM | GPS yếu → nhập toạ độ tay; tile lỗi → ảnh nền | GPS/OSM thật, không bịa điểm đón |
| 1:10–2:05 | Chọn hạng → quote → nhập `TOI20` | 3 hạng, breakdown, promo, tổng | Promo lỗi → bỏ mã, quote lại; quote lỗi → ảnh breakdown | Giá server khoá 5 phút; VAT 8%; chỉ CASH |
| 2:05–2:35 | Bấm đặt xe | Chuyển sang tìm tài xế | Giữ idempotency key, thử lại; mở trip đã tạo trước | Double-tap không tạo hai chuyến |
| 2:35–3:30 | Driver nhận offer → accept → arrived | Countdown, giá, điểm đón; Rider thấy đã đến | Offer hết hạn → rebook; không offer → kiểm tra online/radius | Countdown là UI; server quyết expiry |
| 3:30–4:20 | Rider đọc PIN → Driver nhập → start | PIN hiện; start thành công; route + driver dot | PIN sai → đọc lại; lock → tạo chuyến mới | PIN 6 số, hạn 30 phút, khoá sau 5 lần sai |
| 4:20–5:00 | Chat hai chiều | Tin nhắn, read receipt, badge | Chờ 2 giây; vẫn lỗi → ảnh chat | Polling 2 giây, không phải push |
| 5:00–6:00 | Driver complete | Hai máy terminal | Retry/refresh; nếu kẹt, dùng API harness và nói rõ | Complete chỉ sau start; capture lỗi không rollback |
| 6:00–7:00 | Rider receipt + rating | Fare/discount/tip/total/charged; 1–5 sao | Ảnh receipt; không tự tạo rating | “Đã thu” là chargedMinor, chưa chắc đã thu tiền mặt |
| 7:00–8:00 | Membership + Driver Income | Tier/progress; gross/tip/total | Ảnh đã lưu | Membership override; earnings là projection, không payout |
| 8:00–8:45 | Kiến trúc/giới hạn | Quote lock, idempotency, SSE/polling, rescue 1 vòng | — | Nêu rõ phần chưa có |
| 8:45–9:15 | Kết | Một lifecycle, hai vai | — | Không gọi production-ready |

Nếu còn thời gian và **đã cấu hình replacement transport**, có thể chèn 60–90
giây Rescue sau 8:45: Driver bấm “Không thể đón khách” → Rider `RECOVERING` →
replacement accept → PIN mới. Nếu chưa cấu hình, **không diễn** rescue; nói đây
là phần có code nhưng chưa bật replacement trong stack demo.

### 8.3 Fallback ladder

1. **Retry có kiểm soát**: refresh snapshot, giữ nguyên idempotency key; không
   bấm tạo chuyến mới khi outcome unknown.
2. **Đổi mạng/thiết bị**: hotspot/4G, tắt/mở app, dùng máy dự phòng đã login.
3. **Ảnh/clip đã chuẩn bị**: chỉ dùng khi nói rõ “đây là ảnh/clip”, không diễn
   lại thao tác giả.
4. **API harness/driver bot**: chỉ dùng khi disclose “tài xế đang do bot/API
   đóng”, không gọi là hai điện thoại live.
5. **Bỏ qua bước không quan trọng**: chat/receipt có thể chuyển sang ảnh; không
   bỏ PIN/start vì đây là điểm chứng minh trust.

### 8.4 Những gì phải disclose

- Đây là **pilot**, không phải production; chưa có SLA/HA.
- Chưa có biên bản E2E hai thiết bị/no-adb, trừ khi buổi demo có quay và lưu
  receipt.
- Chỉ tiền mặt; Payment là simulator; “Đã thu” không đồng nghĩa tài xế đã thu.
- Membership `rider-demo` có thể là override GOLD bằng config.
- Earnings là gross projection, không phải payout; UI chưa hiện net.
- Receipt UI gộp promo/membership; chưa tách dòng.
- Rescue cần replacement transport opt-in; mặc định demo stack có thể không có.
- FCM backend-origin mới ở mức smoke/data-only; HyperIsland chưa có biên bản
  thiết bị.
- Không có KYC, payout, gọi điện, đặt hẹn giờ, nhiều điểm dừng, notification
  center, admin console.

---

## 9. Khoảng trống tính năng

### 9.1 Bảng gap

| Gap | Trạng thái | Ảnh hưởng | Ghi chú |
|---|---|---|---|
| Xác nhận tiền mặt / admin mark PAID | **Chưa có** | Receipt/earnings có thể hiểu nhầm là đã thu | P1-1; cần idempotent + audit |
| Gọi điện / masked call | **Chưa có** | Rider/Driver chỉ chat trong app | P1-3; cần số che/token gọi + policy |
| Chat push/deep link | **Chưa có** | Phải mở app; chat chỉ poll | FCM data-only; notification center chưa có |
| Đặt xe hẹn giờ | **Chưa có** | Chỉ đặt ngay | P2-1 |
| Nhiều điểm dừng | **Chưa có** | Chỉ pickup → dropoff | P2-2; pricing/route hash chưa hỗ trợ |
| KYC/duyệt hồ sơ | **Chưa có** | Admin duyệt tay, không giấy tờ/OCR | P2-4 |
| Payout/đối soát | **Chưa có** | Earnings chỉ là projection | P2-5 |
| Hoàn tiền/chargeback | **Chưa có** | Không có refund marker | Ảnh hưởng membership “paid” |
| Thẻ/ví thật | **Chưa có** | UI tắt; API simulator | Không có provider |
| Phí huỷ, toll/parking/waiting | **Chưa có** | Quote/create truyền 0 | Policy có code, chưa nối lifecycle |
| Sửa hồ sơ | **Chưa có** | Chỉ hiển thị field có sẵn | P1-2 |
| Saved places | **Chưa có** | Phải nhập lại điểm đến | P1-4 |
| Chia sẻ receipt | **Chưa có** | Chỉ xem trong app | P1-5 |
| Driver earnings net UI | **Chưa có** | Chỉ gross/tip/total | API đã có net fields |
| Receipt tách membership discount | **Chưa có** | Gộp “Ưu đãi / thành viên” | Payload đã có field |
| Driver per-trip history | **Chưa có** | Chỉ aggregate ngày | Không có endpoint |
| Admin console/danh sách chờ/audit | **Chưa có** | Duyệt bằng HTTP/DB | P0-6 |
| Admin pricing/promo/membership | **Cấu hình** | Sửa file/env, không CRUD/audit | Không có UI |
| Notification center | **Chưa có** | Không lưu/đọc lại thông báo | P2-6 |
| SOS/share trip | **Chưa có** | Không có link chia sẻ an toàn | P2-3 |
| MFA UI | **Chưa có** | Backend có enroll/activate, app chưa có | Không thuộc demo |
| iOS | **Chưa có** | Chỉ scaffold | Không có build/sign |
| HA/SLA, WAF, global rate limit | **Chưa có** | Một host, limiter in-process | Không gọi production |

### 9.2 Đính chính tài liệu cũ

Một số tài liệu trong repo đã lệch so với code hiện tại; khi đọc nên ưu tiên
code + `SYSTEM-OVERVIEW`/`PRICING-ENGINE`/`MEMBERSHIP`/`TRIP-CHAT` mới:

- `MEMBERSHIP.md` §Limitations còn ghi “Android/UI is not wired”, nhưng
  `RiderAccountScreen` + `RiderMembershipSection` đã đọc `GET /membership/me`.
  Contract backend vẫn đúng; câu UI đã cũ.
- `TRIP-EARNINGS.md` ghi “Android is not changed”, nhưng `DriverIncomeScreen` đã
  tồn tại; UI chỉ gross, chưa net.
- `MATCHING-REALTIME.md` nói SSE bị defer **trong slice Matching**; Trip SSE là
  slice riêng và đã có endpoint. Đừng suy ra “không có SSE” cho toàn hệ thống.
- `README.md` mục “Open gates” có các dòng parity cũ; `docs/README.md` và
  `SYSTEM-OVERVIEW` phản ánh pilot implementation mới hơn.
- `fcm-client-plan.md` có nhiều mốc cập nhật; mốc cuối ghi backend-origin smoke
  `Delivered`, nhưng production project/credential và hiển thị data-only vẫn mở.

### 9.3 Ưu tiên trước demo và sau demo

**Trước demo (P0):** E2E no-adb hai máy; release APK đúng URL; admin duyệt có
danh sách/audit tối thiểu; sửa nhãn “Đã thu”/trạng thái cash; xác nhận quote
expiry trên UI; xác nhận chat/receipt/membership/earnings trên thiết bị.

**Sau demo (P1):** cash mark PAID; earnings net UI; receipt tách membership;
Driver per-trip history; profile edit; call/chat push; saved places; receipt
share.

**Sau pilot (P2):** schedule, multi-stop, KYC, payout, notification center, real
payment/refund, SOS/share, iOS, HA/SLA.

---

### 9.4 Nguồn chính

- `docs/SYSTEM-OVERVIEW.md` — trạng thái pilot, kiến trúc, flows, giới hạn.
- `docs/00-product-scope-flows.md` — scope P0/P1/P2, lifecycle, matching, rescue,
  PIN, notification, process death.
- `docs/01-trip-matching-safety-contract.md` — state machine, invariant, §6.9
  Rescue, §7 ranking.
- `docs/03-verification-demo.md` — test layers, demo runbook, release gates.
- `docs/05A` — Rider/Trip/Saga/Outbox/Rescue/Pickup Challenge.
- `docs/05B` — Driver authority, Matching, Redis GEO, reservation/OCC.
- `docs/05C` — Payment, RabbitMQ/outbox, Notification/FCM, trust/release.
- `docs/05D` — Android Driver, FGS/location, Offer/Trip, FCM/deeplink, recovery.
- `docs/PRICING-ENGINE.md`, `docs/TRIP-QUOTE.md`, `docs/MEMBERSHIP.md`,
  `docs/TRIP-CHAT.md`, `docs/TRIP-EARNINGS.md`, `docs/TRIP-REALTIME.md`,
  `docs/MATCHING-REALTIME.md`, `docs/TRIP-PRODUCT-PARITY.md`.
- `docs/E2E-PILOT-CHECKLIST.md`, `docs/DEMO-PRESENTATION.md`,
  `docs/PILOT-BACKLOG.md`, `docs/fcm-client-plan.md`.
- Code: `backend/src/Services/Trip/Api/*`, `.../Trip/Domain/Trip.cs`,
  `.../Matching/Domain/ProgressiveMatchingPolicy.cs`,
  `.../Matching/Application/NearbyDrivers.cs`,
  `android/presentation/.../rider/*`, `.../driver/*`, `.../chat/*`,
  `.../map/RideMap.kt`, `android/data/.../trip/TripEventClient.kt`.

> Tài liệu này chỉ mô tả những gì đọc thấy trong worktree. Không có test, build,
> Docker, adb hay commit nào được chạy trong phiên soạn tài liệu.
