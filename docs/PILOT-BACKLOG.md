# TỚI — Backlog pilot

> **Ngày:** 2026-11-27. **Căn cứ:** code + tài liệu trong worktree, không phải
> biên bản kiểm thử. Ước lượng là **người-ngày thô**, chưa gồm thời gian chờ
> duyệt/thiết bị/tunnel. Chỉ gọi "xong" khi có biên bản hoặc bằng chứng chạy
> tương ứng.

## Cách đọc trạng thái

- **Có code:** đọc thấy triển khai; chưa chắc đã chạy.
- **Có test file:** test tồn tại trong repo; chưa chắc đã chạy/pass.
- **Có biên bản:** có receipt/log/ảnh trong repo.
- **Chưa có:** không thấy triển khai trong phạm vi đã đọc.

Hiện tại chưa có biên bản E2E 2 thiết bị/no-adb cho luồng đặt xe. Vì vậy mọi
mục P0 dưới đây đều là **điều kiện trước demo**, không phải việc "đã xong".

## Đối chiếu trạng thái (2026-11-27)

- **Đã có code:** gate `driverApproved` ở Gateway/Driver/Trip (403
  `DRIVER_NOT_APPROVED`), pricing `p1-v1` + quote lock, chat, membership, vị trí
  thật Rider/Driver.
- **Đang làm:** sửa GoOnline, xác minh PIN, nhãn địa chỉ/place label, tuyến
  đường tài xế trên active-trip map.
- **Chưa có bằng chứng:** E2E hai thiết bị/no-adb, release APK đúng URL, admin
  duyệt/audit. "Đã có code" không phải "đã chạy".

---

# P0 — Trước demo

## P0-1. Auth release

**Mục tiêu:** APK release chỉ dùng Identity thật, không có token/demo identity;
đăng ký, đăng nhập, refresh, logout và trạng thái Driver chờ duyệt hoạt động trên
bản release.

**Hiện trạng (theo code):**
- `ProductionAuthRepository` + `AuthSessionManager` + `DataStoreAuthTokenStore`
  đã có; release (`DEBUG=false`) chọn production auth, debug mới dùng demo.
- Identity có register/login/refresh/logout/session; access 15 phút, refresh 30
  ngày, refresh xoay vòng; Driver tự đăng ký ở trạng thái chờ duyệt.
- Android chặn navigation khi `driverApproved=false`; Gateway và policy `Driver`
  của Driver/Trip cũng trả 403 `DRIVER_NOT_APPROVED` khi claim chưa duyệt
  (`DriverApproval`, có test ở Driver/Trip/Gateway). Còn lại là xác nhận trên
  bản release và công cụ admin duyệt.
- Chưa có biên bản chạy release trên thiết bị sạch. BuildConfig release vẫn
  sinh trường mật khẩu demo mặc định (chỉ dùng ở nhánh debug) — cần kiểm tra
  APK không mang giá trị này.

**Phụ thuộc:**
- Backend: Identity, Gateway `/auth`, migration duyệt tài khoản.
- UI: `AuthGraph`, `LoginScreen`, `RegisterScreen`, màn hình chờ duyệt.
- Build: URL identity public, `DEBUG=false`, keystore hợp lệ.

**Ước lượng:** 0,5–1 ngày xác nhận; 1–2 ngày nếu phải sửa wiring/token.

**Rủi ro:** release vô tình rơi vào demo identity; token còn sót sau logout;
refresh rotation làm mất phiên; token phát trước khi duyệt vẫn mang claim false
và bị 403 cho tới khi refresh/đăng nhập lại; Admin key lộ hoặc dùng chung.

**Tiêu chí xong:**
- [ ] Cài release sạch, đăng ký Rider mới, đăng nhập, kill/relaunch vẫn còn
      phiên hợp lệ.
- [ ] Access token hết hạn → refresh một lần, không logout loop.
- [ ] Logout → không back vào màn hình đã đăng nhập; token bị xoá.
- [ ] Driver mới → màn hình chờ duyệt; **gọi API tài xế bằng token chưa duyệt
      bị 403/401 ở backend trên bản release** (gate đã có code/test).
- [ ] Log/ảnh không có token, mật khẩu, demo password.

## P0-2. E2E no-adb

**Mục tiêu:** Chứng minh luồng rider + driver trên **hai điện thoại thật**, dùng
release APK và tunnel công khai, không phụ thuộc `adb reverse`/USB/emulator.

**Hiện trạng (theo tài liệu):** `docs/E2E-PILOT-CHECKLIST.md` đã có checklist
đầy đủ; repo chưa có biên bản hoàn thành. Đây là P0 lớn nhất.

**Phụ thuộc:**
- Backend: Postgres/Trip/Identity/Gateway/Driver/Matching/Notification healthy;
  migration pricing/membership/identity/chat đã apply; driver seed AVAILABLE.
- Hạ tầng: Caddy/tunnel ổn định; URL public; điện thoại 4G.
- UI: release APK đúng URL; chat/receipt/membership/earnings đã nối.

**Ước lượng:** 1–2 ngày chạy + sửa lỗi; có thể lâu hơn nếu tunnel/thiết bị lạ.

**Rủi ro:** offer TTL mặc định 30 giây hết hạn giữa demo; quên seed Driver;
tunnel đổi URL; app chết giữa chuyến; chat poll chậm; session cũ còn active.

**Tiêu chí xong:**
- [ ] Checklist mục 0–6 có ảnh/video/log cho: login, GPS/OSM, quote/promo,
      create, offer/accept, PIN, start, chat, complete, receipt/rating,
      membership, earnings.
- [ ] Không có `adb reverse`/USB trong lúc test; một máy dùng 4G.
- [ ] SSE reconnect sau khi tắt/mở mạng; chat không trùng tin.
- [ ] Không còn P0/P1 defect mở sau buổi chạy.
- [ ] Lưu trip id, log backend, URL tunnel và video hai phía.

## P0-3. Release APK đúng URL

**Mục tiêu:** APK phát cho tester trỏ đúng Gateway/Identity public, không chứa
`10.0.2.2`, `127.0.0.1`, `localhost`, demo activity hay token debug.

**Hiện trạng (theo code):**
- `build.gradle.kts` nhận `-PgatewayBaseUrl` và `-PidentityBaseUrl`; mặc định
  vẫn là `10.0.2.2` (emulator).
- APK release hiện có (theo audit 2026-11-27) mang URL Cloudflare Quick Tunnel
  tạm; quick tunnel có thể hết hạn. Source mặc định vẫn là `10.0.2.2`. Không
  dùng bản APK này để phát.
- `ToiDemoActivity` nằm trong `src/debug`, không vào release; vẫn phải kiểm tra
  APK thực tế.

**Phụ thuộc:** URL DuckDNS/tunnel ổn định; DNS/TLS; Caddy; keystore.

**Ước lượng:** 0,5 ngày build/verify.

**Rủi ro:** quên `-P...` → APK trỏ emulator; quick tunnel hết hạn sau demo;
identity URL sai → login fail; APK unsigned; cleartext HTTP bị chặn ở release.

**Tiêu chí xong:**
- [ ] Build release với đúng hai URL HTTPS; ghi lại commit + URL + SHA-256 APK.
- [ ] `apksigner verify` pass; versionCode/versionName đúng.
- [ ] Quét APK không thấy `10.0.2.2`, `127.0.0.1`, `localhost`, demo password,
      `ToiDemoActivity`.
- [ ] Cài trên máy sạch, login được qua 4G; không cần USB.

## P0-4. Receipt cash

**Mục tiêu:** Hoá đơn chuyến tiền mặt phản ánh đúng số tiền và trạng thái thu;
không hiển thị "đã thu/đã capture" khi chưa có bằng chứng.

**Hiện trạng (theo code):**
- `GET /rides/{id}/receipt` đã có fare/tip/discount/total/charged, breakdown
  thuế/commission, payment method/status và rating.
- Với chuyến CASH hoàn tất, Payment simulator vẫn authorize nên receipt thường
  là `AUTHORIZED`; UI hiển thị "đã uỷ quyền" và `chargedMinor` bằng tổng, nhưng
  **không** có nghĩa tài xế đã thu tiền. Nếu authorization thiếu, status là
  `NOT_AUTHORIZED`. Chưa có trạng thái cash riêng (`CASH_COLLECTED`/
  `CASH_NOT_CONFIRMED`).

**Phụ thuộc:**
- Backend: Trip receipt/rating; quy ước trạng thái cash (ví dụ
  `CASH_COLLECTED`/`CASH_NOT_CONFIRMED`) và test.
- UI: dialog receipt/history, nhãn tiếng Việt; driver receipt nếu có.
- Payment: không bắt buộc cho P0, nhưng phải thống nhất ai xác nhận thu.

**Ước lượng:** 0,5–1 ngày.

**Rủi ro:** đổi enum/status làm vỡ test/UI; hiển thị "đã thu" khi tài xế chưa
xác nhận; nhầm `charged` với `captured`; ảnh hưởng membership "paid".

**Tiêu chí xong:**
- [ ] Chuyến CASH hoàn tất: receipt hiện cước + tip + tổng, phương thức "Tiền
      mặt", trạng thái nói rõ "thu ngoài app/chưa xác nhận" (hoặc trạng thái
      được chốt trong tài liệu).
- [ ] Không có chữ "đã capture/đã thu" nếu chưa có xác nhận.
- [ ] Rider và Driver thấy cùng số tiền; history mở lại được.
- [ ] Test backend/UI cho CASH, CARD/WALLET không chọn được, receipt terminal.

## P0-5. Chat basic

**Mục tiêu:** Rider và Driver chat text được trong chuyến đã gán/đang chạy;
không trùng tin, không lộ chuyến cho người ngoài, đóng đúng trạng thái.

**Hiện trạng (theo code):**
- Backend có gửi/list/read/unread; giới hạn 500 ký tự; `clientMessageId`; 20
  tin/phút/người gửi/chuyến; terminal trả `CHAT_CLOSED`.
- Android có màn hình chat, poll 2 giây, badge 5 giây, read receipt.
- Có test file; chưa có biên bản E2E trên thiết bị.

**Phụ thuộc:** Gateway route `/rides/**`; Trip chat; Android navigation/chat;
trạng thái chuyến đúng.

**Ước lượng:** 1 ngày xác nhận/sửa.

**Rủi ro:** polling chậm hoặc tốn pin; chat đóng trước khi kịp nhắn; IME che ô
nhập; 429 khi demo; chat không đọc lại được sau COMPLETED.

**Tiêu chí xong:**
- [ ] Hai chiều gửi/nhận trong ≤3 giây khi màn hình mở.
- [ ] Badge chưa đọc tăng/giảm đúng; mở chat thì mark read.
- [ ] Retry cùng `clientMessageId` không tạo tin thứ hai.
- [ ] Terminal → không gửi được, UI hiện trạng thái đóng.
- [ ] Người không thuộc chuyến nhận 404, không lộ chuyến.

## P0-6. Admin duyệt tài xế

**Mục tiêu:** Trước demo, người vận hành duyệt được Driver mới và từ chối/khoá
tài khoản có kiểm soát, không thao tác trực tiếp vào DB. Backend phải chặn API
tài xế khi chưa duyệt, không chỉ dựa vào UI.

**Hiện trạng (theo code):** Identity có `POST /auth/accounts/{id}/approve`,
`enable`, `disable`, `mfa/enroll|activate`; các endpoint admin cần header
`X-Identity-Admin-Key`. Gate `driverApproved` đã áp ở Gateway và policy `Driver`
của Driver/Trip (403 `DRIVER_NOT_APPROVED`, có test). Chưa có endpoint danh sách
tài khoản/chờ duyệt, chưa có UI/CLI admin, chưa có audit ai duyệt/khi nào.

**Phụ thuộc:** Identity admin key; danh sách account id (DB/query tạm hoặc bổ
sung endpoint read-only); audit; thông báo trạng thái cho Driver.

**Ước lượng:** 1–2 ngày cho CLI/HTTP + audit; 3–5 ngày nếu làm màn hình admin
có phân trang/audit.

**Rủi ro:** admin key lộ hoặc dùng chung; duyệt nhầm tài khoản; không có audit;
token cũ vẫn dùng được sau khi disable (chưa có revocation tức thời); admin UI
thành bề mặt tấn công mới.

**Tiêu chí xong:**
- [ ] Duyệt/disable idempotent; có audit ai/khi nào; key không nằm trong repo.
- [ ] Token Driver chưa duyệt gọi API tài xế → 403 `DRIVER_NOT_APPROVED`
      (gate đã có code/test; xác nhận trên bản release).
- [ ] Danh sách chờ duyệt nhìn thấy được mà không query DB thủ công.
- [ ] Driver thấy trạng thái chờ/đã duyệt/bị khoá và không vào shell sai.

---

# P1 — Sau demo

## P1-1. Cash/manual payment + admin mark PAID

**Mục tiêu:** Có cách xác nhận tiền mặt đã thu (tài xế hoặc admin), cập nhật
receipt/earnings mà không giả lập Payment provider.

**Phụ thuộc:**
- Backend: Trip endpoint xác nhận cash, idempotent, audit ai/khi nào; có thể
  dùng admin key hoặc role riêng; Payment không cần provider thật.
- UI: nút "Đã thu tiền" cho Driver (có xác nhận), màn hình/admin CLI để mark;
  receipt hiển thị trạng thái.

**Ước lượng:** 2–4 ngày.

**Rủi ro:** tranh chấp "đã thu/chưa thu"; tài xế tự đánh dấu sai; không có
refund/chargeback; ảnh hưởng membership và earnings; cần audit log.

**Tiêu chí xong:** mark PAID idempotent; receipt đổi trạng thái; earnings tính
đúng; có audit; không thể mark chuyến chưa COMPLETED.

## P1-2. Profile edit

**Mục tiêu:** Người dùng sửa tên hiển thị/số điện thoại (và ảnh đại diện nếu
muốn), không đổi role/approval.

**Phụ thuộc:**
- Backend: Identity endpoint `PATCH /auth/me` (hoặc tương đương), validate
  email/phone, cập nhật session claim nếu cần.
- UI: màn hình tài khoản Rider/Driver, trạng thái lỗi/thành công.

**Ước lượng:** 1–2 ngày.

**Rủi ro:** trùng số điện thoại; đổi identifier ảnh hưởng login; PII trong log;
session cũ vẫn giữ tên cũ.

## P1-3. Driver call/chat push

**Mục tiêu:** Rider gọi tài xế hoặc nhận push chat; giảm phụ thuộc việc mở app.

**Phụ thuộc:**
- Backend: API trả số điện thoại che/masked hoặc token gọi; Notification gửi
  FCM data cho chat/offer; deep link.
- UI: nút gọi trong active trip/chat; xử lý quyền gọi; push handler.

**Ước lượng:** 3–5 ngày.

**Rủi ro:** lộ số điện thoại/PII; FCM không đảm bảo giao; quy định store về
quyền gọi; deep link mở sai chuyến; không có tổng đài.

## P1-4. Saved places

**Mục tiêu:** Lưu nhà/cơ quan/địa điểm quen, chọn nhanh khi đặt xe.

**Phụ thuộc:**
- Backend: bảng rider_places + CRUD, giới hạn số lượng, validate toạ độ.
- UI: mục trong tìm điểm đến/account; thêm/xoá/đổi tên.

**Ước lượng:** 2–3 ngày.

**Rủi ro:** PII vị trí; trùng địa điểm; toạ độ sai; đồng bộ nhiều thiết bị.

## P1-5. Receipt share

**Mục tiêu:** Chia sẻ hoá đơn dạng text/ảnh cho người khác mà không lộ token.

**Phụ thuộc:**
- UI: Android share intent, tạo ảnh/text từ receipt; che thông tin nhạy cảm.
- Backend: không bắt buộc; nếu dùng link chia sẻ thì cần token ngắn hạn/read-only.

**Ước lượng:** 1–2 ngày.

**Rủi ro:** lộ địa chỉ/số điện thoại; link share vĩnh viễn; ảnh chứa token;
không có chữ ký số.

## P1-6. Driver earnings breakdown

**Mục tiêu:** Driver thấy gross → commission → tax → net theo ngày/hạng, thay vì
chỉ tổng gross.

**Phụ thuộc:**
- Backend: Trip earnings đã có `taxMinor`, `commissionMinor`, `driverNetMinor`,
  `netTotalMinor`; cần trả/đảm bảo đủ field và test.
- UI: bảng chi tiết trong Driver Income; nhãn rõ "projection", không phải payout.

**Ước lượng:** 1–2 ngày.

**Rủi ro:** commission là projection Trip, không phải settlement; tip không chịu
thuế/commission; chuyến cash không capture; sai số làm tài xế hiểu nhầm thu nhập.

---

# P2 — Sau pilot

## P2-1. Schedule ride (đặt xe hẹn giờ)

**Mục tiêu:** Đặt trước thời điểm, matching theo cửa sổ, nhắc trước giờ.

**Phụ thuộc:** Trip thêm `scheduledAt`/state; Matching lên lịch; Notification;
UI chọn giờ; chính sách huỷ/no-show. **Ước lượng:** 1–2 tuần.
**Rủi ro:** không có tài xế đúng giờ; tranh chấp huỷ; múi giờ; giá thay đổi.

## P2-2. Multi-stop

**Mục tiêu:** Nhiều điểm dừng trong một chuyến, tính giá/ETA lại.

**Phụ thuộc:** Trip waypoint model/FSM; Valhalla route nhiều điểm; pricing;
UI thêm/xoá điểm; receipt. **Ước lượng:** 2–4 tuần.
**Rủi ro:** giá phức tạp; tài xế bỏ điểm; state/route hash; hoàn tiền.

## P2-3. SOS/share trip

**Mục tiêu:** Chia sẻ hành trình trực tiếp hoặc gửi SOS cho liên hệ.

**Phụ thuộc:** Trip share token/read-only link; Notification/SMS; UI nút SOS;
chính sách dữ liệu. **Ước lượng:** 1 tuần.
**Rủi ro:** lộ vị trí; link bị lạm dụng; không có tổng đài 115/113; trách nhiệm
pháp lý.

## P2-4. KYC upload

**Mục tiêu:** Driver tải giấy tờ, admin duyệt, lưu trữ có kiểm soát.

**Phụ thuộc:** Identity/Driver storage, mã hoá, antivirus, admin review, audit;
UI upload/trạng thái. **Ước lượng:** 2–4 tuần.
**Rủi ro:** PII nhạy cảm; rò rỉ; quy định lưu trữ; không có OCR/đối chiếu tự động.

## P2-5. Payout

**Mục tiêu:** Chuyển tiền cho tài xế theo kỳ, đối soát commission/tax.

**Phụ thuộc:** Payment provider/bank, ledger, KYC, thuế, đối soát; UI sao kê.
**Ước lượng:** 3–6 tuần (hoặc hơn).
**Rủi ro:** phí giao dịch; gian lận; tuân thủ; không còn zero-cost.

## P2-6. Notification center

**Mục tiêu:** Lưu thông báo trong app, trạng thái đã đọc, deep link ổn định.

**Phụ thuộc:** Notification persistence/read state; FCM; UI danh sách.
**Ước lượng:** 1 tuần.
**Rủi ro:** FCM trễ/mất; trùng thông báo; deep link hỏng; PII.

## P2-7. Animation overhaul

**Mục tiêu:** Làm mới animation/chuyển cảnh, giữ hiệu năng và accessibility.

**Phụ thuộc:** UI/design system; không cần backend. **Ước lượng:** 1–2 tuần.
**Rủi ro:** giật trên máy yếu; ảnh hưởng TalkBack; tăng APK; regression màn hình.

---

## Thứ tự đề xuất

1. P0-3 (release URL) → P0-1 (auth release) → P0-6 (admin duyệt) → P0-2
   (E2E no-adb).
2. P0-4 (receipt cash) và P0-5 (chat basic) chạy song song trong lúc E2E.
3. Chỉ tag pilot sau khi P0-2 pass, P0-6 có bằng chứng, receipt/chat không còn
   P0 defect.
4. P1-1 (mark PAID) và P1-6 (earnings breakdown) làm trước vì cùng dữ liệu
   tiền; P1-2/P1-4/P1-5 là UI-heavy; P1-3 cần quyết định privacy.
5. P2 chỉ bắt đầu sau khi có biên bản pilot và quyết định chi phí/compliance.
