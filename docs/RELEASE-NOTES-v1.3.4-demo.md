# TỚI v1.3.4-demo (môn Mobile)

APK sideload cho demo cuối kỳ. Không cần Google Play, không dịch vụ trả phí.

## Tải & cài

- `TOI-1.3.4-demo.apk` (asset bên dưới), package `dev.ridehailing.mobile.qa`.
- Đã ký bằng keystore demo; cài đè bản cũ được (`adb install -r`).
- SHA-256: `3fbd85f1cfd7c40bd3db0f70d0bfa84e10d0c22f853b7f1d2cfba94b669eea35`

## Có gì mới ở 1.3.4

### Cổng thanh toán giả lập (Sandbox nội bộ)
- Rider bấm **Thanh toán online (Sandbox)** trên chuyến đang đi → mở trang checkout của chính hệ thống (không phải bên thứ ba).
- Trang checkout ghi rõ “Sandbox nội bộ, không phải giao dịch thật”, có **Thanh toán thử** / **Huỷ**.
- Webhook nội bộ `POST /sandbox/ipn` ký **HMAC-SHA256**, kiểm tra chữ ký constant-time, từ chối chữ ký sai (400), chống replay (idempotent, giữ mốc thanh toán đầu tiên).
- Hoá đơn rider hiển thị **Đã thanh toán online**, **Trực tuyến (Sandbox)**, thời điểm thanh toán; tài xế thấy **Khách đã trả online** và không còn nút “Đã thu tiền mặt”.
- Deep link `toi://payment/return?tripId=…` đưa người dùng về app; app tự poll trạng thái 2 giây/lần.

### Hạ tầng & độ ổn định
- Driver service tự dựng lại GEO `driver:candidates` từ PostgreSQL sau khi Redis mất dữ liệu (log `Driver projection repair rebuilt N of M`).
- Gateway forward `Host` gốc → link checkout luôn đúng tunnel, không phụ thuộc cấu hình.
- `start-demo.ps1` pin phiên WSL để VM không tự tắt giữa demo (nguyên nhân các lỗi 502 trước đây).
- Driver Home tự mở chuyến đang giữ; offer hiện địa chỉ thật; giờ hạn ưu đãi/PIN theo giờ máy.

### Giữ nguyên từ 1.3.2–1.3.3
- Header tài xế hiện tên + biển số từ `GET /driver/profile`.
- Xác nhận **Đã thu tiền mặt** (idempotent) và hoá đơn tiền mặt.
- Rider ETA “Tài xế còn ~N phút”; CTA “Chưa chia sẻ vị trí”.
- Turn-by-turn + ETA tài xế, heartbeat vị trí 20 giây.

## Giới hạn đã biết

- **Phiên chia sẻ vị trí sau force-stop/clear app tài xế**: upload vị trí bị `409 STALE_COMMAND` cho tới khi bấm **Tạm dừng nhận chuyến → Bật nhận chuyến**. Đừng kill app tài xế sát giờ demo.
- Cổng thanh toán là **giả lập nội bộ** (nằm trong Trip service), không dùng cho production.
- Tunnel là quick tunnel của Cloudflare: đổi URL mỗi lần chạy lại `start-demo.ps1`, phải cài lại APK tương ứng.
- Hoá đơn lịch sử không hiển thị mã tài xế nội bộ (đã ẩn theo thiết kế).

## Tài khoản demo

- Rider: `rider-demo@toi.local` / `RiderDemo123!`
- Driver: `driver-demo@toi.local` / `DriverDemo123!`

## Kiểm thử tại thời điểm phát hành

- Backend: 295 test Trip cũ + 6 test mới cho sandbox/xác nhận tiền mặt.
- Android: `:data:testDebugUnitTest`, `:presentation:testDebugUnitTest`, `:app:assembleQaRelease` PASS.
- E2E 2 tablet thật (Galaxy Tab A9 Wi-Fi): đặt xe → nhận chuyến → PIN → chạy chuyến → hoàn thành → **thanh toán Sandbox** → hoá đơn “Đã thanh toán online”; nhánh tiền mặt vẫn chạy song song.
