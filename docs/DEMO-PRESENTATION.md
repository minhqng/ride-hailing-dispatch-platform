# TỚI — Tổng quan pilot

**Ứng dụng gọi xe hai chiều · Hà Nội · một APK · chi phí hạ tầng 0đ trong hạn mức free tier**

*Tài liệu trình bày · 27/11/2026*

> **Cách đọc:** “Có code” không đồng nghĩa “đã chạy E2E”. Các mốc kiểm thử ở mục 9 là baseline v1.1.0, không phải rerun của cây merge hiện tại. Đây là pilot, không phải production.

## 1. TỚI trong một đoạn

TỚI là pilot gọi xe hai chiều cho Hà Nội, chạy trên **một APK Android** cho Rider và Driver. Ứng dụng dùng Compose/UDF, GPS thật, tìm điểm đến OSM và bản đồ MapLibre; backend .NET 10 giữ toàn bộ sự thật nghiệp vụ — giá, chuyến, tài xế, matching, thanh toán, thông báo — qua PostgreSQL, RabbitMQ, Redis và Valhalla tự host. Pilot tối ưu chi phí hạ tầng **0đ trong hạn mức free tier**, chỉ thu tiền mặt, và được thiết kế để chứng minh luồng hai phía nhất quán khi mạng chập chờn, offer hết hạn hoặc app bị kill.

## 2. Vấn đề → giải pháp

**Vấn đề**
- Đặt xe hai phía dễ “vỡ” khi trạng thái nằm ở client: rider thấy một giá, server chốt giá khác; offer hết hạn nhưng app vẫn cho accept.
- Pilot sinh viên thường phải chọn giữa dữ liệu giả và hạ tầng tốn tiền: map/route, queue, database, push.
- Khó chứng minh tính đúng khi process chết, mạng đổi, tài xế di chuyển và hai thiết bị lệch trạng thái.

**Giải pháp**
- Backend giữ authority; Android chỉ gửi lệnh và đọc snapshot. Quote lock, idempotency, reservation fencing và recovery xử lý các điểm rẽ.
- Zero-cost stack: Oracle Always Free, Caddy + DuckDNS hoặc Cloudflare Tunnel, Valhalla tự host, FCM, OSM.
- Một APK hai vai, một lifecycle chung; PIN, chat, receipt, rating và earnings đọc cùng dữ liệu Trip.

## 3. Kiến trúc

```mermaid
flowchart LR
    A["Android<br/>một APK · Rider + Driver<br/>Compose · GPS · OSM"] -->|HTTPS| E["Caddy 80/443<br/>hoặc Cloudflare Tunnel"]
    E --> G["Gateway<br/>auth · proxy · SSE"]
    G --> I["Identity"]
    G --> T["Trip"]
    G --> D["Driver"]
    G --> M["Matching"]
    G --> N["Notification"]
    G --> V["Valhalla<br/>route / matrix / trace"]
    T --> PG[("PostgreSQL<br/>DB riêng mỗi service")]
    D --> PG
    M --> PG
    I --> PG
    N --> PG
    P["Payment<br/>saga/outbox"] --> PG
    T --> MQ[("RabbitMQ<br/>outbox/saga")]
    D --> MQ
    M --> MQ
    N --> MQ
    P --> MQ
    M --> R[("Redis<br/>GEO projection")]
    T --> V
    G -.->|nội bộ / saga| P
```

**Thẩm quyền:** Trip giữ FSM và giá đã chốt; Driver giữ availability/reservation; Matching giữ phân bổ; Identity giữ tài khoản/token; Payment giữ hiệu ứng tiền; Notification chỉ là side effect. Gateway là mobile edge; Payment không có route mobile, đi qua saga/outbox.

## 4. Bản đồ năng lực

| Năng lực | Rider | Driver |
|---|---|---|
| **Auth** | Đăng ký, đăng nhập, refresh rotation, logout; lockout 5 lần/15 phút | Cùng Identity; tài khoản chờ duyệt bị chặn ở UI và policy backend |
| **GPS / OSM** | GPS thật; Nominatim (5 kết quả, timeout 5 giây); MapLibre/OpenFreeMap | Foreground service gửi vị trí thật khi online; dừng khi offline |
| **Quote / p1** | Quote server `p1-v1`; 3 hạng; surge theo khung giờ; VAT 8%; breakdown; TTL 5 phút; khóa quote | Nhận giá đã chốt trong offer; không tự tính lại |
| **Promo** | `TOI20` (20%, cap 30.000đ, đơn tối thiểu 50.000đ), `XEMAY15` (giảm 15.000đ); server validate và freeze | Thấy cước sau giảm trên offer/receipt |
| **Membership** | 30 ngày trượt; BRONZE/SILVER/GOLD/PLATINUM; giảm 3/5/8%; cap 50.000đ/chuyến; thẻ trong Account | Không có hạng riêng; thấy cước sau giảm |
| **Matching** | Progressive; tìm → gán; offer TTL; rescue/replacement | Offer hiện tại; accept/reject/expire; countdown |
| **Active trip** | Bản đồ, trạng thái, vị trí tài xế, cancel | Arrived, start, complete, unable-to-pickup |
| **PIN** | Đọc PIN; hết hạn/lock | Nhập PIN; sai trừ lượt; `PICKUP_PIN_LOCKED` |
| **Chat** | Text 500 ký tự; polling 2 giây; read receipt; badge chưa đọc | Cùng; đóng khi chuyến terminal |
| **Receipt / rating** | Receipt terminal; tip; 1–5 sao; history | Receipt; rating summary |
| **Earnings** | — | Gross/tip/net projection theo ngày và hạng |
| **Realtime** | SSE snapshot + polling fallback | SSE snapshot + polling fallback |

> Bảng mô tả năng lực đã nối backend, không phải biên bản E2E hai máy. Receipt hiện gộp discount promo; dòng membership discount có trong `pricing` payload nhưng UI chưa hiển thị riêng (mục 7).

## 5. Điểm kỹ thuật nổi bật

- **Giá có version + khóa quote.** Bảng `p1-v1` cố định theo hạng xe, km, phút, surge, promo và membership: xe máy 12.000đ + 10.000đ/km (1 km đầu đã gồm); ô tô 25.000đ + 15.000đ/km; xe lớn 35.000đ + 20.000đ/km; VAT 8% included, commission 20%. Quote `quote-v2` có TTL 5 phút, lưu snapshot + route hash; `CreateRide` đối chiếu chủ sở hữu, hạn, điểm đón/trả, hạng, payment, promo và route hash rồi **đóng băng đúng snapshot**, không tính lại. UI production chặn submit khi quote hết hạn/stale.
- **Membership 30 ngày trượt.** Chỉ tính chuyến `COMPLETED` và đã trả; tier theo số chuyến **hoặc** chi tiêu; giảm giá áp sau promo, trước VAT và trước ngưỡng giá tối thiểu; cập nhật idempotent trong transaction hoàn tất chuyến.
- **Chat không HMAC tự chế.** Dùng bearer token chuẩn và phân quyền theo `trips.rider_id` / `assigned_driver_id`; không thêm HMAC/key riêng. Có `clientMessageId` chống trùng, read receipt, unread, giới hạn 20 tin/phút/người/chuyến; Android poll 2 giây khi màn hình mở.
- **SSE + polling.** Trip phát snapshot khi `statusVersion` đổi, heartbeat 15 giây, đóng khi terminal hoặc sau 10 phút. SSE là tín hiệu, không phải authority; Android reconnect có backoff và vẫn poll/refetch canonical state. Gateway chuyển tiếp stream.
- **Valhalla thật.** Route/matrix/trace từ OSM Việt Nam, tự host; pricing gọi Valhalla với deadline 2 giây, Gateway 7 giây, cache theo toạ độ + hạng. Production fail closed `ROUTE_UNAVAILABLE`; app giữ polyline dự phòng thay vì bịa tuyến.
- **Deploy 0đ.** Oracle A1 2 OCPU/12 GB hoặc PC; Caddy chỉ mở 80/443; DuckDNS hoặc Cloudflare Tunnel; PostgreSQL/Redis/RabbitMQ/Valhalla không publish cổng; backup/restore/healthcheck có script. Một host, không HA/SLA.
- **Auth rotation + lockout.** Access 15 phút, refresh 30 ngày, refresh xoay vòng single-use và logout thu hồi session; lockout 5 lần/15 phút theo account + IP. Driver chưa duyệt bị chặn ở Gateway, Driver và Trip.

## 6. Kịch bản trình diễn 8–10 phút

**Trước giờ G**
- Hai điện thoại: Rider và Driver; tài khoản đã seed; Driver đang online gần điểm đón.
- Offer TTL đặt 300 giây; promo `TOI20` đã cấu hình; Rider có thẻ membership đúng hạng.
- Chuẩn bị ảnh/bản ghi dự phòng cho từng bước; không chiếu token, số điện thoại hay địa chỉ đầy đủ.

| Phút | Bước | Trên màn hình | Nếu lỗi |
|---|---|---|---|
| 0:00–0:30 | **Đăng nhập** | Rider đăng nhập; Driver đăng nhập ở máy thứ hai | Dùng phiên đã đăng nhập trên máy dự phòng; nếu không, chiếu clip 20 giây và nói rõ đây là clip, không phải live |
| 0:30–1:00 | **Home + bản đồ** | Bản đồ Hà Nội, GPS thật, điểm đón, tìm điểm đến OSM | Tile lỗi → dùng ảnh nền đã lưu; GPS yếu → nhập toạ độ tay |
| 1:00–2:00 | **Quote + promo** | Chọn hạng xe; quote server; nhập `TOI20`; breakdown base/km/phút/surge/promo/membership/VAT | Promo sai → dùng `TOI20`; quote lỗi → chiếu ảnh breakdown và nói server fail-closed, không bịa giá |
| 2:00–2:40 | **Đặt xe** | Bấm đặt; quote còn hạn; tạo chuyến; chuyển sang tìm tài xế | Giữ idempotency key và thử lại; nếu vẫn lỗi, mở chuyến đã tạo trước trên máy thứ hai |
| 2:40–4:00 | **Driver nhận offer + accept** | Driver thấy offer, giá, điểm đón, countdown; accept | Offer hết hạn → refresh với TTL 300 giây; không có offer → rebook; fallback clip màn hình Driver |
| 4:00–5:10 | **PIN + start** | Rider đọc PIN; Driver nhập PIN; start | PIN sai → đọc lại; bị lock → reset phiên và tạo chuyến mới; fallback clip PIN |
| 5:10–6:00 | **Chat** | Hai chiều gửi/nhận; read receipt; badge chưa đọc | Chờ 2 giây; nếu vẫn không lên, chiếu ảnh chat đã chuẩn bị; nói rõ polling, không phải push |
| 6:00–6:40 | **Hoàn tất** | Driver complete; hai máy chuyển terminal | Chỉ complete khi `IN_PROGRESS`; lỗi mạng → retry; nếu kẹt, complete qua API harness rồi refresh; fallback clip |
| 6:40–7:50 | **Receipt + rating** | Rider xem receipt, tip, 1–5 sao; Driver thấy cập nhật | Receipt chỉ mở sau terminal; nếu lỗi, chiếu ảnh receipt; không tự tạo rating |
| 7:50–9:00 | **Membership + earnings** | Rider mở thẻ membership; Driver mở Income | API lỗi → chiếu ảnh đã lưu; nói rõ đây là projection, không phải payout |
| 9:00–9:30 | **Kết** | Chốt: một lifecycle, hai vai, backend giữ sự thật | — |

> Nguyên tắc: live đến đâu nói đến đó. Nếu một bước lỗi, nói rõ lỗi và chuyển sang ảnh/bản ghi; không diễn lại thao tác giả.

## 7. Thực tế / cấu hình / chưa có

| Mức | Nội dung | Ghi chú |
|---|---|---|
| **Thực — đã nối backend** | Auth, refresh rotation, lockout, gate Driver chưa duyệt; GPS/OSM; quote `p1-v1`, promo, membership; create → matching → offer → accept → arrived → PIN → start → complete; chat + read receipt; receipt/rating/history; earnings projection; SSE; Valhalla route | Có test/API-level; **chưa có E2E hai thiết bị no-adb** |
| **Cấu hình / seed** | Tài khoản pilot, driver row + session, offer TTL 300 giây, `rider-demo` GOLD, `TOI20`/`XEMAY15`, Valhalla tiles, URL công khai | Là cấu hình triển khai, không phải logic sản phẩm |
| **Chưa có** | Thanh toán thật, xác nhận tiền mặt/admin mark PAID, refund/chargeback; gọi điện; đặt xe hẹn giờ; nhiều điểm dừng; KYC/duyệt hồ sơ; payout; FCM backend-origin/deep link; admin console/audit; notification center; HA/SLA | Ngoài phạm vi pilot hiện tại |
| **Chưa xác minh** | E2E hai thiết bị; production Identity; release APK đúng URL công khai; DEX sạch hằng số debug; chặn admin endpoint ở edge | Xem mục 9 và `docs/PRE-DEMO-AUDIT.md` |

**Giới hạn đã biết:** Payment là simulator, tiền mặt thu ngoài app; receipt/earnings là projection. Receipt chưa tách dòng membership discount. API `CreateRide` vẫn chấp nhận request không `quoteId` cho tương thích, dù UI production chặn. SSE không replay/`Last-Event-ID`; chat không push và đóng sau terminal.

## 8. Câu hỏi thường gặp

**1. Vì sao microservices?**
Để tách authority: Trip giữ FSM/giá, Driver giữ reservation, Matching giữ phân bổ, Identity giữ token, Payment giữ hiệu ứng tiền. Đây là lựa chọn theo boundary nghiệp vụ, không phải để “scale” cho pilot; cái giá là vận hành nhiều service hơn.

**2. Bảo mật đến đâu?**
Access 15 phút, refresh 30 ngày xoay vòng một lần, logout thu hồi; lockout 5 lần/15 phút; role + ownership + gate `driverApproved`. Còn hạn chế: khóa HS256 dùng chung, không `kid`/JWKS; rate limit trong process; chưa pentest.

**3. Làm sao 0đ?**
Oracle Always Free 2 OCPU/12 GB (hoặc PC), Caddy + DuckDNS/Cloudflare Tunnel, FCM free, Valhalla và OSM tự host. Không SLA, có rủi ro thu hồi idle, hết capacity hoặc free-tier đổi chính sách.

**4. Scale được không?**
Pilot chạy một host, không HA. Service tách theo authority, có outbox/saga và Redis GEO. Muốn scale ngang phải chuyển rate limit/session sang store chung, thêm connection cap cho SSE và test tải; chưa làm.

**5. Thanh toán thật chưa?**
Chưa. Payment là simulator authorize/capture/void; tiền mặt thu ngoài app. Receipt/earnings phản ánh điều Trip/Payment quan sát được, không phải payout hay sao kê ngân hàng. Chưa có admin mark PAID/refund.

**6. Membership tính thế nào?**
Cửa sổ 30 ngày trượt, chỉ chuyến `COMPLETED` và đã trả; tier theo số chuyến hoặc chi tiêu; giảm 3/5/8%, cap 50.000đ/chuyến; áp sau promo, trước VAT/minimum. `rider-demo` được override GOLD bằng cấu hình, không qua HTTP.

**7. Map/route lấy từ đâu?**
Nominatim/OSM cho tìm kiếm, MapLibre/OpenFreeMap cho tile, Valhalla tự host cho route/matrix/trace. Pricing fail closed nếu route lỗi; app giữ polyline dự phòng. Nominatim công cộng không SLA.

**8. Test đã chạy chưa?**
Baseline v1.1.0: Android JVM 802/802; connected 197/197 và 6/6; backend build 0
lỗi; 6 project Testcontainers 1168/1177 (9 lỗi `/bin/sh` trên Windows).
**Chưa có E2E hai máy**; xem mục 9.

## 9. Bằng chứng

| Hạng mục | Kết quả | Nguồn | Trạng thái |
|---|---|---|---|
| Android JVM v1.1.0 | **802/802** (app 28, data 246, domain 62, presentation 466) | `README.md`; `docs/INTEGRATION-2026-11-26-V1.1.0.md` | Đã có biên bản; không phải post-merge |
| Connected v1.1.0 | **197/197** presentation; **6/6** app | `README.md`; `docs/INTEGRATION-2026-11-26-V1.1.0.md`; `evidence/integration-2026-11-26/r8-runtime/fix-v1.1.0/` | Đã có biên bản, head `e9a0d7a` |
| Backend Release build | **0 errors**, 17 warnings | `README.md`; `docs/INTEGRATION-2026-11-26-V1.1.0.md` | Đã có biên bản |
| 6 project Testcontainers | **1168/1177**; 9 lỗi `/bin/sh` trên Windows | `evidence/integration-2026-11-26/testcontainers/README.md` | Đã chạy; 1 project fail do host OS, không phải full backend |
| API-level lifecycle | create → reserve → accept → PIN verify → start → complete, `isPaymentAuthorized=true` | `docs/DEMO-READINESS-2026-11-26.md` | **API-level**, chưa device |
| Valhalla | route 4,913 km / 341 giây; matrix 2,082 km / 194 giây | `docs/DEMO-READINESS-2026-11-26.md` | Đã đo; không phải E2E |
| E2E hai thiết bị | Chưa có | `README.md`; `docs/DEMO-READINESS-2026-11-26.md` | **Chưa xác minh** |
| Production Identity | In progress, chưa accepted | `README.md` | **Chưa accepted** |
| FCM backend-origin | Pending; mới chứng minh client/topic | `README.md`; `docs/DEMO-READINESS-2026-11-26.md` | **Chưa chứng minh** |
| Deploy 0đ | Config validated bằng `docker compose config`/`caddy validate`; chưa start stack | `docs/DEPLOY-ZERO-COST.md` | **Chưa chạy stack** |
| Release gate | **NO-GO** theo audit: URL Quick Tunnel, DEX còn hằng số debug, admin endpoint lộ ở edge | `docs/PRE-DEMO-AUDIT.md` | **P0 chưa đóng** |

> Các mốc 802/802, 197/197 và 6/6 là baseline v1.1.0, không phải rerun của cây merge hiện tại. Không dùng chúng để claim E2E hoặc production readiness.

## 10. Ảnh cần chuẩn bị

| Ảnh | Nội dung cần thấy | Tên gợi ý |
|---|---|---|
| Home | Bản đồ, điểm đón GPS, ô tìm điểm đến, CTA đặt xe | `docs/assets/presentation/01-rider-home.png` |
| Booking + quote | 3 hạng xe, promo đã áp, breakdown, tổng tiền, CTA | `docs/assets/presentation/02-booking-quote-promo.png` |
| Active trip + PIN | Tuyến đường, tài xế, trạng thái, PIN, nút chat | `docs/assets/presentation/03-active-trip-pin.png` |
| Chat | Tin hai chiều, read receipt, badge chưa đọc | `docs/assets/presentation/04-chat.png` |
| Income | Gross/tip/net, theo ngày/hạng | `docs/assets/presentation/05-driver-income.png` |
| Receipt + rating | Cước, promo, tip, tổng, 1–5 sao | `docs/assets/presentation/06-receipt-rating.png` |
| Membership | Hạng, quyền lợi, tiến độ 30 ngày | `docs/assets/presentation/07-membership.png` |

> Chưa có ảnh trong repo; đây là placeholder. Khi chụp: che token, số điện thoại, họ tên đầy đủ và địa chỉ chính xác; không để lộ hostname hay thông báo hệ thống.
