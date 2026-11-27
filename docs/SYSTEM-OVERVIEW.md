# TỚI — Tổng quan hệ thống pilot

> **Ngày:** 2026-11-27. **Phạm vi:** worktree `leader-ui-v2-toi`, nhánh `main`.
> Tài liệu mô tả **code/tài liệu đang có**, không phải biên bản kiểm thử.
> "Theo code" nghĩa là đọc thấy triển khai, **không** có nghĩa đã chạy E2E.

## 1. TỚI là gì, phạm vi pilot

TỚI là ứng dụng gọi xe hai chiều cho Hà Nội, **một APK** cho Rider và Driver.
Android dùng Compose/UDF/StateFlow, chỉ gửi lệnh và hiển thị trạng thái; backend
.NET giữ sự thật nghiệp vụ.

Đây là **pilot zero-cost**, không phải production:

- Giá VND, bảng `p1-v1`, khu vực `HANOI`; UI chỉ cho **tiền mặt**.
- Payment là simulator, **không thanh toán thật**.
- Rider dùng ngay; Driver phải được admin duyệt (Android chặn UI; Gateway/Driver/
  Trip trả 403 `DRIVER_NOT_APPROVED` khi claim `driverApproved` không phải true —
  xem mục 4/9); **không KYC tự động**.
- Một máy chủ (Oracle Always Free hoặc PC), Caddy + DuckDNS/tunnel, không HA/SLA.
- Phạm vi demo: auth → GPS/OSM → quote/promo → tạo chuyến → matching → PIN →
  chuyến → chat → receipt/rating → membership; Driver: online → offer → đến →
  PIN → start → chat → complete → earnings.

**Ngoài phạm vi:** thẻ/ví thật, payout, hoàn tiền, KYC, bảo hiểm, đặt xe hẹn
giờ, nhiều điểm dừng, SOS/chia sẻ, notification center đầy đủ, phát hành iOS.

## 2. Kiến trúc

```text
Android (Rider + Driver, một APK)
  Compose · GPS · OSM/Nominatim · MapLibre
        │ HTTPS (Caddy ở production)
        ▼
Gateway ── /auth → Identity
        ├─ /rides, /quotes, /membership, /driver/**, /driver/earnings → Trip
        ├─ /driver/** (còn lại) → Driver
        ├─ /nearby-drivers → Matching · /notifications → Notification
        └─ /routing/** → Valhalla
        ▼
Trip · Driver · Matching · Identity · Payment · Notification
        ├─ PostgreSQL: mỗi service một DB/role
        ├─ RabbitMQ: outbox/saga
        ├─ Redis: projection GEO của Matching
        └─ Valhalla: route/matrix/trace nội bộ
```

**Thẩm quyền:** Trip sở hữu FSM chuyến và giá đã chốt; Driver sở hữu
availability/reservation; Matching sở hữu phân bổ; Identity sở hữu tài khoản/
token; Payment sở hữu hiệu ứng thanh toán; Notification chỉ là side effect. SSE,
FCM, bản đồ và countdown chỉ là tín hiệu, client phải đọc lại trạng thái chuẩn.

| Service | Trách nhiệm | API/dữ liệu chính | Trạng thái theo code |
| --- | --- | --- | --- |
| **Gateway** | Edge, bearer auth, proxy, SSE, routing | `/auth`, `/rides`, `/quotes`, `/membership/me`, `/driver/**`, `/notifications`, `/nearby-drivers`, `/routing/*` | Có code; chưa có biên bản live |
| **Identity** | Tài khoản, login/refresh/logout, session, duyệt Driver, lockout, MFA backend | `identity_db`; access 15 phút, refresh 30 ngày | Có code; MFA chưa có UI |
| **Driver** | Online/offline, vị trí, reservation, accept, session recovery | `driver_db`; `/driver/state`, `/driver/location` | Có code |
| **Trip** | FSM, FareSnapshot, quote lock, pricing, promo, membership, chat, receipt, earnings | `trip_db`; `/rides`, `/quotes`, `/membership/me`, `/rides/{id}/messages`, `/receipt`, `/driver/earnings/*` | Có code; chưa E2E 2 máy |
| **Matching** | Matching tăng dần, Redis GEO, nearby read-only | `matching_db`; `/nearby-drivers` | Có code; privacy-limited |
| **Payment** | Giả lập authorize/capture/void, outbox/saga | `payment_db`; không có provider thật | Simulator |
| **Notification** | Worker FCM, đăng ký thiết bị | `notification_db`; FCM service-account | Có code; backend-origin chưa chứng minh |
| **Valhalla** | Route/matrix/trace từ OSM Việt Nam | cổng nội bộ `8002`, không public | Có cấu hình; không auth/TLS riêng |

Production chỉ Caddy mở 80/443; Postgres/Redis/RabbitMQ/Valhalla/backend không
publish cổng. Caddy dùng TLS nội bộ cho service; mạng `app`/`data` internal.

## 3. Luồng Rider

1. **Auth.** Đăng ký email/số điện thoại → đăng nhập → access + refresh token.
   Refresh xoay vòng một lần; logout thu hồi session, xoá token. Rider vào shell
   5 tab; Driver chưa duyệt thấy màn hình chờ và bị chặn ở UI. Token vẫn mang
   claim `driverApproved=false`; Gateway và policy `Driver` của Driver/Trip từ
   chối bằng 403 `DRIVER_NOT_APPROVED` (xem mục 4 và 9).
2. **GPS/OSM.** Điểm đón lấy từ `LocationManager` thật, có trạng thái từ chối
   quyền/GPS tắt/timeout, không bịa toạ độ. Tìm điểm đến bằng Nominatim (giới
   hạn Việt Nam, 5 kết quả, timeout 5 giây), có nhập toạ độ thủ công. Tuyến lấy
   qua Gateway → Valhalla; lỗi routing không được đổi thành giá khác.
3. **Quote/promo.** `POST /quotes` tính `p1-v1` theo hạng xe, km, phút, surge,
   promo, membership. Quote TTL 5 phút, `quote-v2`, lưu snapshot + route hash.
   UI hiện breakdown; `TOI20` (20%, tối đa 30.000đ, đơn tối thiểu 50.000đ) và
   `XEMAY15` (giảm 15.000đ) là cấu hình deployment, không có bảng promo toàn cầu.
4. **Tạo chuyến.** `POST /rides` nhận hạng, payment, `quoteId`, promo. UI chỉ
   cho **CASH**; CARD/WALLET hiện nhưng vô hiệu. Có `quoteId` thì Trip kiểm tra
   chủ sở hữu, hạn, điểm đón/trả, hạng, payment, promo, route hash rồi **đóng
   băng đúng snapshot**; hết hạn `QUOTE_EXPIRED`, sai `QUOTE_INVALID`.
   Idempotency key chống tạo trùng.
5. **Matching → PIN.** Matching chạy theo vòng/stage, tạo offer TTL mặc định 30
   giây (checklist demo khuyến nghị 300 giây). Rider thấy tìm kiếm → tài xế được
   gán → PIN. Rider đọc PIN, Driver nhập để verify; sai quá số lần bị khoá, PIN
   hết hạn bị từ chối. Start bị chặn nếu chưa verify.
6. **Chuyến đi.** `MATCHING → DRIVER_RESERVED → DRIVER_ACCEPTED →
   DRIVER_ARRIVED/READY_TO_START → IN_PROGRESS → COMPLETED`, cùng `RECOVERING`,
   `CANCELLED`, `MATCH_FAILED`. Rider theo dõi bằng SSE
   (`GET /rides/{id}/events`) + polling dự phòng; SSE phát khi `statusVersion`
   đổi, heartbeat 15 giây, đóng khi terminal hoặc sau 10 phút.
   Bản đồ dùng MapLibre + style OpenFreeMap (dữ liệu OSM); active trip vẽ điểm
   đón/trả, tuyến Valhalla và vị trí tài xế lấy từ `GET /rides/{id}/driver-location`
   (kèm `driver-profile`). Thiếu vị trí thì ẩn marker, không nội suy toạ độ.
7. **Chat.** Mở khi đã gán tài xế và chưa terminal. Text tối đa 500 ký tự; UI
   poll 2 giây khi mở, badge chưa đọc 5 giây. Có `clientMessageId` chống trùng,
   read receipt, unread; giới hạn 20 tin/phút/người gửi/chuyến (in-process).
8. **Receipt/rating.** Sau terminal, `GET /rides/{id}/receipt` trả cước, tip,
   giảm giá, tổng, trạng thái thanh toán, breakdown thuế/commission, rating.
   Rider đánh giá 1–5 sao + tip; mỗi chuyến một rating. History lọc
   all/completed/cancelled và mở lại receipt.
9. **Membership.** `GET /membership/me` trả hạng, quyền lợi, thống kê 30 ngày,
   tiến độ. BRONZE/SILVER/GOLD/PLATINUM; ngưỡng 5/20/50 chuyến hoặc 1/5/15
   triệu đồng; giảm 3/5/8%, tối đa 50.000đ/chuyến. Discount áp sau promo, trước
   thuế và trước ngưỡng giá tối thiểu.

## 4. Luồng Driver

1. **Login/duyệt.** Driver tự đăng ký ở trạng thái chờ. API duyệt có
   (`POST /auth/accounts/{id}/approve`, header `X-Identity-Admin-Key`), nhưng
   chưa có màn hình admin, danh sách chờ hay audit; phải duyệt thủ công bằng
   HTTP/DB. Android chặn navigation khi `driverApproved=false`; Gateway/Driver/
   Trip cũng từ chối API tài xế bằng 403 `DRIVER_NOT_APPROVED` nếu token chưa
   duyệt, kể cả khi bỏ qua app.
2. **Online/vị trí.** Go-online tạo session; foreground service gửi vị trí thật
   khi được phép. Go-offline dừng tracking, dọn session; app kill/relaunch có
   recovery. Không tracking khi offline/backend không sẵn sàng.
3. **Offer.** Driver nhận offer hiện tại có countdown; từ chối đóng offer, chấp
   nhận mở chuyến. Offer hết hạn/stale accept được xử lý theo trạng thái chuẩn.
4. **Đến/PIN.** `POST /driver/rides/{id}/arrived` ghi `DRIVER_ARRIVED` +
   `ArrivedAt`; Rider thấy đã đến. Driver nhập PIN tại điểm đón; verify thành
   công mới start. Sai PIN trả số lần còn lại; quá giới hạn
   `PICKUP_PIN_LOCKED`.
5. **Start/chat.** Start ghi `IN_PROGRESS`; chat mở trong trạng thái đã gán/đang
   chạy. Chưa có push/WebSocket, chỉ polling.
6. **Complete/earnings.** `POST /driver/rides/{id}/complete` chỉ hợp lệ sau
   start; Trip ghi `CompletedAt`, cập nhật membership Rider trong cùng giao dịch.
   Driver xem `GET /driver/earnings/summary|daily`: gross, tip, total, số chuyến,
   theo hạng/ngày UTC. Đây là **projection gross**, không phải payout.

## 5. Tính năng theo code (P1/P2)

| Nhóm | Hiện có | Giới hạn |
| --- | --- | --- |
| **Auth** | Register/login/refresh rotation/logout/session, duyệt Driver, lockout 5 lần/15 phút | Backend + Android; release dùng Identity thật, debug có demo; gate `driverApproved` ở Gateway/Driver/Trip (403); chưa có biên bản release E2E |
| **Pricing P1** | `p1-v1`, 3 hạng, surge theo giờ, thuế 8% included, commission 20%, quote lock 5 phút, breakdown | Server chốt giá; surge là cấu hình theo giờ, không phải demand engine |
| **Pricing P2** | Chưa có `p2-v1`, dynamic/demand pricing, multi-stop pricing hay price lock dài hạn | Chỉ là backlog; không có code/bảng giá P2 |
| **Promo** | `TOI20`, `XEMAY15`, hạn/mức tối thiểu, discount đóng băng | Không có ngân sách/giới hạn dùng toàn cầu |
| **Membership** | Hạng, quyền lợi, thống kê 30 ngày, tiến độ, giảm giá | Backend + section UI; chưa có điểm/expiry |
| **Chat basic** | Gửi/list, phân quyền, đóng khi terminal, retry idempotent | Polling 2 giây, không push |
| **Chat advanced** | Read receipt, unread, `clientMessageId`, rate limit 20/phút | Không media/typing/edit; không đọc lại sau COMPLETED |
| **Real location** | GPS thật Rider/Driver, trạng thái quyền/provider/timeout | Không bịa điểm đón |
| **OSM** | Nominatim search/reverse, giới hạn Việt Nam | Dịch vụ công cộng, không SLA |
| **Routing** | Valhalla qua Gateway, cache, deadline 7 giây; pricing 2 giây | Lỗi báo lỗi, không tự đổi giá |
| **Realtime/SSE** | Snapshot Rider/Driver, heartbeat, terminal close, reconnect backoff | Không replay/Last-Event-ID; polling fallback |
| **Receipt/rating** | Receipt terminal, breakdown, tip, rating 1–5, history | Cash chưa có trạng thái "đã thu" riêng |
| **Earnings** | Summary/daily gross, tip, theo hạng/ngày | UI chưa có commission/tax/net breakdown |
| **FCM** | Client, token lifecycle, worker gửi | Backend-origin chưa chứng minh |
| **Deploy** | Compose 12 service, Caddy, DuckDNS, backup/restore/healthcheck, systemd | Bundle đã chuẩn bị; tài liệu ghi config validate, **chưa** chạy stack |
| **Release** | Ký APK, keystore ngoài repo, R8 tắt | APK hiện có nhưng URL/test chưa xác nhận |

**Chưa có:** thanh toán thật/refund/chargeback, admin mark PAID, sửa hồ sơ,
saved places, đặt xe hẹn giờ, nhiều điểm dừng, SOS/share, KYC upload, payout,
notification center, chat push, gọi tài xế, MFA UI.

## 6. Hạ tầng 0đ

| Thành phần | Lựa chọn | Ghi chú |
| --- | --- | --- |
| Compute | Oracle A1 **2 OCPU/12 GB** hoặc PC | Oracle có thể thu hồi idle; A1 có thể hết capacity |
| Runtime | Ubuntu 24.04, Docker, systemd `toi-prod` | Một host, không HA |
| Edge | Caddy 80/443, Let's Encrypt | Chỉ Caddy public |
| DNS/tunnel | DuckDNS; Cloudflare Tunnel cho PC/CGNAT | Quick Tunnel tạm, không hợp release |
| Routing | Valhalla self-hosted | Không public 8002 |
| Push | FCM | Free, không đảm bảo giao |
| Backup | `scripts/deploy/backup.sh`: 6 DB, role, Caddy state, Rabbit definitions, env, SHA256 | 14 daily + 8 weekly; chứa PII/secret |
| Restore/health | `restore.sh` có drill; `healthcheck.sh` container/HTTPS/cert/disk/backup | Phải diễn tập định kỳ |

Chi phí 0đ đạt được trong hạn mức, nhưng không SLA; có rủi ro card xác minh,
overage, idle reclamation, DuckDNS/Let's Encrypt/FCM. Chi tiết:
`docs/DEPLOY-ZERO-COST.md`.

## 7. Trạng thái: đã xong / đang làm / chưa có

**Theo code, đã có:** auth production + gate `driverApproved`; pricing/quote/
promo/membership; quote/booking/receipt/rating; chat + read receipt; GPS/OSM/
Valhalla; SSE + polling; Driver location/offer/PIN; earnings UI; deploy bundle;
release signing config.

**Đang làm/cần xác nhận:** E2E no-adb 2 thiết bị; release APK đúng URL; auth
release trên máy sạch; **công cụ admin duyệt/audit**; FCM backend-origin; live
Gateway routing; deploy Oracle; restore drill; chat/receipt/membership trên thiết
bị. Chưa có biên bản trong repo. Không có test nào được chạy trong phiên soạn
tài liệu này; sự tồn tại của test file không phải bằng chứng pass.

**Chưa có/giới hạn:** thanh toán thật, admin mark PAID, sửa hồ sơ, saved places,
schedule, multi-stop, SOS/share, KYC, payout, notification center, chat push/
gọi điện, MFA UI, **admin console/duyệt + audit**, rate limit toàn Gateway.
Pilot chạy một host, chat polling, SSE không replay, surge theo giờ,
receipt/earnings là projection, R8 tắt, không SLA.

## 8. Chạy/test ngắn gọn

```powershell
cd android
.\gradlew.bat test lint :app:assembleDebug
.\gradlew.bat :app:assembleRelease `
  -PgatewayBaseUrl=https://<tunnel-ổn-định>/ `
  -PidentityBaseUrl=https://<tunnel-ổn-định>/

dotnet build backend/RideHailing.Backend.slnx -c Release
dotnet test backend/tests/Trip.Tests/Trip.Tests.csproj -c Release
docker compose config
```

Stack local cần `.env` cục bộ (không commit), Postgres/Redis/RabbitMQ, Valhalla;
xem `README.md`, `docs/TOI-BACKEND-MODE.md`. Trước demo, làm đầy đủ
`docs/E2E-PILOT-CHECKLIST.md`: release đúng URL, hai điện thoại, bỏ adb
reverse/USB, test 4G, login/booking/offer/PIN/start/complete/chat/receipt/
membership/earnings/SSE reconnect. Đây là điều kiện exit, không phải tài liệu
tham khảo.

**Tài liệu cũ có thể lệch:** `SECURITY-AUDIT-2026-11-27.md` ghi M1 "chưa có
lockout", nhưng code đã có `LoginAttemptLimiter`; `TRIP-PRODUCT-PARITY.md`,
`TRIP-EARNINGS.md` có thể còn câu "Android chưa nối", nhưng code đã có quote/
earnings UI. `TRIP-QUOTE.md` và `TRIP-REALTIME.md` đã được cập nhật theo code
ngày 2026-11-27. Khi đọc, ưu tiên code + tài liệu mới (`PRICING-ENGINE`,
`MEMBERSHIP`, `TRIP-CHAT`) và cập nhật lại các tài liệu cũ.

## 9. Bảo mật và rủi ro

- **Token:** HS256, access 15 phút, refresh 30 ngày, refresh xoay vòng; dùng
  chung signing key, không `kid`/JWKS/rotation tự động. Lộ key là mint được token.
  Không log/dán token vào ticket/ảnh.
- **Rate limit:** login khoá 5 lần/15 phút theo account+IP; chat 20 tin/phút/
  người gửi/chuyến; PIN có lockout. **Chưa có** rate limit tổng ở Gateway, WAF
  hay quota toàn cục; các limiter là in-process, multi-replica sẽ có budget riêng.
- **Không thanh toán thật:** Payment simulator; receipt chỉ phản ánh điều Trip/
  Payment quan sát được. Tiền mặt thu ngoài app; không refund/chargeback. UI
  hiện vẫn có dòng "Đã thu" lấy `chargedMinor` (= tổng khi completed) dù trạng
  thái có thể chỉ là `AUTHORIZED`; P0-4 yêu cầu sửa nhãn/trạng thái trước demo.
- **Không KYC tự động:** Driver do admin duyệt bằng admin key; không upload giấy
  tờ/OCR/background check/bảo hiểm. Admin key phải giữ ngoài repo. Admin API
  chưa có audit ai duyệt/khi nào; chưa có UI danh sách chờ.
- **Duyệt Driver:** token chưa duyệt vẫn xác thực được nhưng bị 403
  `DRIVER_NOT_APPROVED` ở Gateway và policy `Driver` của Driver/Trip. Service
  identity không mang role Driver nên không bị ảnh hưởng. Còn thiếu công cụ admin
  danh sách chờ/audit; duyệt hiện bằng HTTP/DB với admin key.
- **Secret:** `.env`, `.env.prod`, `keystore.properties`, keystore, FCM
  service-account, `google-services.json`, token không được commit. Root
  `.gitignore` chưa phủ `service-account*.json`, `access-token*`, `*.pem`,
  `*.key`.
- **Release:** BuildConfig release vẫn sinh trường mật khẩu demo mặc định (chỉ
  dùng ở debug). Source mặc định URL `10.0.2.2`; APK release hiện có (theo audit
  2026-11-27) trỏ Cloudflare Quick Tunnel tạm. Phải rebuild bằng URL ổn định và
  kiểm tra APK không có demo activity/token/loopback/`trycloudflare.com`.
- **Hạ tầng:** Redis không auth, RabbitMQ plaintext trong Docker, Valhalla không
  auth, backup chứa PII/secret, Docker socket tương đương root. Chấp nhận cho
  pilot một host, không cho production.
- **Dữ liệu:** vị trí, số điện thoại, lịch sử chuyến, chat là PII; log tối thiểu,
  không chụp màn hình có token, mã hoá backup offsite.

## 10. Kết luận

Theo code/tài liệu, TỚI đã có lát cắt pilot khá đầy đủ: auth thật + gate Driver
chưa duyệt, pricing/quote/promo/membership, GPS/OSM/Valhalla, matching/PIN, chat,
SSE, receipt/rating, earnings và bundle deploy 0đ. Nhưng **chưa có bằng chứng E2E
no-adb, chưa xác nhận release APK đúng URL, chưa có công cụ admin duyệt/audit,
chưa có thanh toán thật hay KYC**. Chỉ nên gọi "pilot demo" sau khi checklist E2E
và release gate có biên bản; không gọi production-ready. Việc còn lại được xếp ưu
tiên trong `docs/PILOT-BACKLOG.md`.
