# TỚI 1.3.6

Bản phát hành hoàn thiện của TỚI, ứng dụng đặt và điều phối chuyến xe công nghệ
trên Android cho khu vực Hà Nội: một APK dùng chung cho Khách hàng và Tài xế,
chạy trên backend .NET 10 gồm các dịch vụ độc lập. Tổng quan dự án ở
[README](../README.md), danh sách tính năng ở [features.md](features.md), kiến
trúc ở [architecture.md](architecture.md), cách trình diễn ở
[demo-runbook.md](demo-runbook.md).

## Tính năng

**Khách hàng**
- Đăng ký, đăng nhập, tự làm mới phiên; hồ sơ và hạng thành viên Bronze → Silver
  → Gold → Platinum.
- Bản đồ OpenStreetMap với GPS thật, tìm điểm đến tiếng Việt, điểm đến gần đây.
- Báo giá theo tuyến Valhalla cho ba hạng xe, giá khoá 5 phút, mã ưu đãi
  `TOI20`/`XEMAY15`, thêm điểm dừng, đặt ngay hoặc hẹn 15/30/60 phút.
- Theo dõi tài xế và thời gian đến trực tiếp, PIN đón khách, chat, gọi tổng đài,
  huỷ trước khi bắt đầu.
- Thanh toán tiền mặt hoặc online qua cổng sandbox nội bộ; hoá đơn chi tiết, đánh
  giá kèm tip, lịch sử chuyến.

**Tài xế**
- Bật nhận chuyến, chia sẻ vị trí bằng foreground service.
- Đề nghị chuyến tự hiện, có thông báo "Chuyến mới" khi app ở nền.
- Chỉ đường có giọng nói tiếng Việt, xác minh PIN, bắt đầu và hoàn thành chuyến,
  xác nhận đã thu tiền mặt, báo không đón được khách (Ride Rescue).
- Thu nhập theo ngày và theo chuyến, điểm đánh giá.

**Hệ thống**
- Ghép tài xế theo vòng bán kính 3/10/25 km trên Redis GEO, giữ chỗ chính thức
  trên PostgreSQL; projection Redis tự dựng lại khi mất dữ liệu.
- Lệnh idempotent, outbox/inbox qua RabbitMQ, chống tạo chuyến trùng và chặn một
  chuyến vừa thu tiền mặt vừa trả online.
- JWT xoay vòng, phiên tài xế gắn theo phân công, PIN mã hoá và giới hạn số lần thử.
- Thông báo đẩy FCM, OpenTelemetry, bộ triển khai production một máy chủ với Caddy.

## Tải và cài

- File `TOI-1.3.6.apk`: package `dev.ridehailing.mobile.qa`, `versionName
  1.3.6-qa-local`, `versionCode 7` (biến thể `qaRelease`, bật R8, 311 file).
- SHA-256: `A26CCD06203C7042C533447A419469229FFEBFDC1683B8F948B2E4B2C69EE36D`
- APK kết nối backend qua cáp USB, base URL `http://127.0.0.1:8090/`:
  ```
  adb -s <serial> reverse tcp:8090 tcp:8090
  adb -s <serial> install TOI-1.3.6.apk
  ```
- APK được ký bằng khoá test, khác khoá của bản `v1.3.6-demo`. Máy đang cài bản
  đó cần gỡ trước (`adb -s <serial> uninstall dev.ridehailing.mobile.qa`), nếu
  không sẽ gặp `INSTALL_FAILED_UPDATE_INCOMPATIBLE`; gỡ app sẽ xoá phiên đăng
  nhập trên máy.

Backend chạy theo mục "Cài đặt và chạy" trong [README](../README.md) với
`GATEWAY_PORT=8090` trong `.env`; tài khoản demo và kịch bản ở
[demo-runbook.md](demo-runbook.md).

## Kiểm thử

| Nhóm | Kết quả |
|---|---|
| Unit test Android | 1.606 đạt (domain 69, data 463, presentation 1.043, app 31) |
| Test backend | 2.125 đạt trên 11 project |
| UI test trên thiết bị | 234/234 kịch bản đạt trên Samsung SM-X110 chạy Android 15 và Android 16 |
| E2E thanh toán qua API | 45/45 ca đạt |

## Giới hạn đã biết

- Thanh toán là mô phỏng: tiền mặt ghi nhận bằng xác nhận của tài xế, cổng online
  là sandbox nội bộ, không có tiền thật.
- Máy cài APK cần bật "USB debugging" để dùng `adb reverse`. HTTP loopback chỉ bật
  cho `qaRelease`; biến thể `release` bắt buộc HTTPS production.
- Chưa có KYC tài xế, chi trả thu nhập, gọi điện che số và giao diện quản trị.
