# TỚI — Ride-Hailing & Dispatch Platform

TỚI là ứng dụng gọi xe hai phía cho Hà Nội: **một APK Android** dùng chung cho Khách
(Rider) và Tài xế (Driver), chạy trên **backend .NET 10 nhiều dịch vụ độc lập**
(Gateway, Identity, Driver, Trip, Matching, Payment, Notification) với PostgreSQL,
Redis, RabbitMQ và Valhalla tự host.

Server là nguồn sự thật duy nhất cho vòng đời chuyến, khoá giá, ghép tài xế, thanh toán
và mã PIN đón khách; ứng dụng chỉ gửi lệnh và hiển thị trạng thái chuẩn từ server.

**Phiên bản hiện tại:** `1.3.6` (tag `v1.3.6-demo`) — xem
[ghi chú phát hành](docs/release-notes-1.3.6.md).

## Tính năng

**Khách hàng**

- Đăng ký, đăng nhập, làm mới phiên; hồ sơ cá nhân và hạng thành viên
  (Bronze → Silver → Gold → Platinum, giảm 3/5/8%).
- Bản đồ MapLibre + OpenFreeMap với GPS thật; tìm điểm đến qua Nominatim (giới hạn
  Việt Nam) và danh sách điểm đến gần đây.
- Báo giá xe máy / ô tô theo tuyến Valhalla, giá khoá 5 phút; mã ưu đãi (`TOI20`,
  `XEMAY15`), phụ phí cao điểm, VAT 8%.
- Thêm điểm dừng, đặt lịch (bây giờ / 15 / 30 / 60 phút), màn hình chờ ghép tài xế.
- Theo dõi chuyến realtime (SSE + polling), ETA tài xế, PIN 6 số để xác nhận đón,
  chat trong chuyến, nút gọi tổng đài, huỷ trước khi bắt đầu.
- Thanh toán tiền mặt hoặc online qua cổng **sandbox nội bộ** (không phải tiền thật);
  biên lai, đánh giá và lịch sử chuyến.

**Tài xế**

- Duyệt tài khoản tài xế, hồ sơ xe và biển số.
- Bật/tắt nhận chuyến với dịch vụ chia sẻ vị trí nền (heartbeat 20 giây, từ chối vị
  trí cũ hơn 60 giây).
- Lời mời chuyến tự hiện (đếm ngược 30 giây), có thông báo khi ứng dụng chạy nền;
  nhận / từ chối, tự quay lại chuyến đang giữ khi mở lại ứng dụng.
- Chỉ đường tới điểm đón / trả kèm hướng dẫn giọng nói tiếng Việt; xác minh PIN,
  bắt đầu, hoàn thành, xác nhận đã thu tiền mặt.
- Thu nhập theo ngày và lịch sử chuyến.

**Backend**

- JWT access 15 phút / refresh 30 ngày có xoay vòng, thu hồi khi đăng xuất, khoá sau
  5 lần đăng nhập sai.
- Ghép tài xế lũy tiến theo bán kính trên Redis GEO; projection tự dựng lại từ
  PostgreSQL khi Redis mất dữ liệu.
- Outbox/inbox qua RabbitMQ, lệnh idempotent, worker thông báo FCM, OpenTelemetry
  (Jaeger, Prometheus, Grafana tuỳ chọn).

## Kiến trúc

```text
ANDROID (một APK)                       BACKEND (.NET 10, dịch vụ độc lập)
:app → :presentation + :data + :domain   Gateway · Identity · Driver
Compose · UDF · StateFlow                Trip (FSM, giá, PIN, thanh toán sandbox)
không giữ quyền quyết định cục bộ        Matching (Redis GEO) · Payment · Notification
        │ HTTPS / SSE                           PostgreSQL (mỗi dịch vụ một DB)
        └─────────────── Gateway ──────────────  RabbitMQ · Redis · Valhalla · OTel
```

- `:domain` là Kotlin thuần, không phụ thuộc Android.
- Mỗi dịch vụ backend có cơ sở dữ liệu riêng; không dịch vụ nào tham chiếu mã của
  dịch vụ khác.
- FCM, SSE và deep link chỉ là tín hiệu để ứng dụng tải lại trạng thái từ server.
  Thiếu cấu hình hoặc thông tin xác thực thì hệ thống từ chối (fail closed).

Chi tiết: [docs/architecture.md](docs/architecture.md).

## Cấu trúc thư mục

| Thư mục | Nội dung |
| --- | --- |
| `android/` | Ứng dụng Kotlin/Compose (`:app`, `:presentation`, `:data`, `:domain`) |
| `backend/` | Các dịch vụ .NET 10, worker, building blocks và test |
| `deploy/prod/` | Bộ compose triển khai một máy chủ với Caddy, backup/restore |
| `infra/` | Khởi tạo PostgreSQL, OTel/Prometheus/Grafana, Valhalla |
| `scripts/` | Dựng stack demo, seed dữ liệu, driver bot, E2E API, tiện ích triển khai |
| `docs/` | Kiến trúc, tính năng, vận hành, kịch bản demo |

## Chạy nhanh

Yêu cầu: Docker Engine + Compose, Python 3.9+, Android Studio (hoặc JDK 17 + Android
SDK `platforms;android-36` và `platforms;android-37.0`).

**1. Backend**

```powershell
Copy-Item .env.example .env   # điền giá trị local; đặt GATEWAY_PORT=8090 cho APK demo
docker compose -p ride-hailing-mobile-integration `
  -f compose.yaml -f compose.integration.yaml up -d
curl.exe -fsS http://127.0.0.1:8090/health/ready
```

Overlay tích hợp cần khoá ký và service token cục bộ (tạo bằng
`scripts/local-integration/mint-token.py`) — xem
[docs/operations.md](docs/operations.md).

**2. APK demo (qaRelease qua cáp USB)**

```powershell
cd android
.\gradlew.bat :app:assembleQaRelease `
  -PqaGatewayBaseUrl=http://127.0.0.1:8090/ `
  -PqaIdentityBaseUrl=http://127.0.0.1:8090/ `
  -PqaAllowLoopbackCleartext=true
adb -s <serial> reverse tcp:8090 tcp:8090
adb -s <serial> install -r app\build\outputs\apk\qaRelease\<apk-đã-ký>.apk
```

`qaRelease` có package riêng `dev.ridehailing.mobile.qa` và cần ký bằng khoá test
(`-PqaStoreFile=… -PqaStorePassword=… -PqaKeyAlias=… -PqaKeyPassword=…`). Bản `release`
phân phối bắt buộc hai URL HTTPS thật (`-PgatewayBaseUrl`, `-PidentityBaseUrl`) và
`android/keystore.properties`.

Kịch bản một lệnh (stack → tunnel → build → ký → cài):
`pwsh -NoProfile -File scripts/demo/start-demo.ps1 -Serial <serial>`. Tài khoản demo,
các bước trình diễn và cách xử lý sự cố: [docs/demo-runbook.md](docs/demo-runbook.md).

**3. Kiểm thử**

```powershell
cd android; .\gradlew.bat test                         # unit test JVM
cd android; .\gradlew.bat connectedDebugAndroidTest   # UI test trên máy thật/emulator
cd backend; dotnet test                                # cần Docker cho Testcontainers
python scripts/e2e/toi_pilot_e2e.py                    # E2E API, cấu hình biến E2E_*
```

## Tài liệu

- [Kiến trúc và công nghệ](docs/architecture.md)
- [Tính năng và luồng nghiệp vụ](docs/features.md)
- [Vận hành, kiểm thử và phát hành](docs/operations.md)
- [Kịch bản demo](docs/demo-runbook.md)
- [Ghi chú phát hành 1.3.6](docs/release-notes-1.3.6.md)
- [Hướng dẫn đóng góp](CONTRIBUTING.md)

## Giới hạn đã biết

- Thanh toán online là **sandbox nội bộ** trong Trip service, không có đối soát hay
  hoàn tiền; demo chủ yếu dùng tiền mặt.
- Bản `qaRelease` cho phép HTTP loopback chỉ để demo qua USB; bản phát hành thật cần
  tên miền HTTPS ổn định (URL được nhúng vào APK lúc build).
- Chưa có KYC, đối soát/chi trả cho tài xế, gọi điện ẩn số.
- FCM cần `google-services.json` và tài khoản dịch vụ Firebase riêng (không lưu trong repo).
- Tài xế cần vị trí GPS mới; mỗi tài khoản tài xế chỉ nên chạy trên một thiết bị.
