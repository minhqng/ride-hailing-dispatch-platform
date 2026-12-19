# TỚI — Nền tảng đặt và điều phối chuyến xe công nghệ

![Android](https://img.shields.io/badge/Android-Kotlin%20%7C%20Compose-3DDC84?logo=android&logoColor=white)
![Backend](https://img.shields.io/badge/Backend-.NET%2010-512BD4?logo=dotnet&logoColor=white)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-18-4169E1?logo=postgresql&logoColor=white)
![Redis](https://img.shields.io/badge/Redis-GEO-DC382D?logo=redis&logoColor=white)
![RabbitMQ](https://img.shields.io/badge/RabbitMQ-outbox%2Finbox-FF6600?logo=rabbitmq&logoColor=white)
![Release](https://img.shields.io/badge/release-v1.3.6-blue)

**TỚI** là ứng dụng gọi xe hai phía cho khu vực Hà Nội. Một APK Android dùng
chung cho **Khách hàng (Rider)** và **Tài xế (Driver)**; vai trò do server quyết
định khi đăng nhập. Phía sau là backend **.NET 10** gồm các dịch vụ độc lập
(Gateway, Identity, Driver, Trip, Matching, Payment, Notification), mỗi dịch vụ
một cơ sở dữ liệu PostgreSQL riêng, giao tiếp qua HTTP và RabbitMQ, định vị
ứng viên bằng Redis GEO và tính tuyến bằng Valhalla tự host.

Server là nguồn sự thật duy nhất cho vòng đời chuyến, giá đã khoá, phân công tài
xế, thanh toán và mã PIN đón khách. Ứng dụng chỉ gửi lệnh và hiển thị trạng thái
chuẩn mà server trả về.

> **Phiên bản phát hành:** [`v1.3.6`](https://github.com/minhqng/ride-hailing-dispatch-platform/releases/tag/v1.3.6)
> · [Ghi chú phát hành](docs/release-notes-1.3.6.md)
> · [Kịch bản demo](docs/demo-runbook.md)

## Mục lục

1. [Thông tin đề tài và nhóm thực hiện](#1-thông-tin-đề-tài-và-nhóm-thực-hiện)
2. [Giới thiệu nhanh](#2-giới-thiệu-nhanh)
3. [Tính năng](#3-tính-năng)
4. [Demo](#4-demo)
5. [Kiến trúc hệ thống](#5-kiến-trúc-hệ-thống)
6. [Luồng nghiệp vụ chính](#6-luồng-nghiệp-vụ-chính)
7. [Dữ liệu, nhất quán và độ tin cậy](#7-dữ-liệu-nhất-quán-và-độ-tin-cậy)
8. [Bảo mật](#8-bảo-mật)
9. [Công nghệ sử dụng](#9-công-nghệ-sử-dụng)
10. [Cấu trúc mã nguồn](#10-cấu-trúc-mã-nguồn)
11. [Cài đặt và chạy](#11-cài-đặt-và-chạy)
12. [Kiểm thử và chất lượng](#12-kiểm-thử-và-chất-lượng)
13. [Triển khai](#13-triển-khai)
14. [Phạm vi và giới hạn](#14-phạm-vi-và-giới-hạn)
15. [Tài liệu chi tiết](#15-tài-liệu-chi-tiết)

## 1. Thông tin đề tài và nhóm thực hiện

| | |
|---|---|
| **Trường** | Học viện Công nghệ Bưu chính Viễn thông — Khoa Công nghệ thông tin I |
| **Học phần** | Phát triển ứng dụng cho các thiết bị di động |
| **Đề tài** | Thiết kế và xây dựng ứng dụng đặt và điều phối chuyến xe công nghệ trên nền tảng Android |
| **Nhóm** | 03 — Lớp INT1449_CLC-20261-07 |
| **Giảng viên hướng dẫn** | TS. Đào Ngọc Phong |

### Thành viên và phân công

| TT | Họ và tên | Mã sinh viên | Vai trò | Phần việc chung | Phần việc cá nhân | Đóng góp |
|:-:|---|:-:|---|---|---|:-:|
| 1 | Nguyễn Quang Minh | B23DCVT280 | Trưởng nhóm — Đặt xe và hành trình của khách | Phân tích yêu cầu, định hướng kiến trúc, điều phối phát triển và thống nhất quy trình chuyến đi; điều phối tích hợp, rà soát báo cáo, chuẩn bị kịch bản trình diễn hai thiết bị | Giao diện hành khách, tìm địa điểm, thêm điểm dừng, tính cước theo tuyến; báo giá, ưu đãi, đặt ngay và hẹn giờ; xử lý gửi lại khi mất kết nối; theo dõi xe, nhắn tin, huỷ chuyến, đánh giá tài xế | 25% |
| 2 | Nguyễn Hoàng Khánh | B23DCVT228 | Điều phối tài xế và dữ liệu vị trí | Thiết kế cơ sở dữ liệu và quy ước trao đổi giữa các dịch vụ; kịch bản nhiều hành khách cùng đặt xe, dữ liệu mô phỏng và phân tích kết quả | Chỉ mục địa lý Redis GEO, kiểm tra độ mới toạ độ và trạng thái nhận chuyến; xếp hạng tài xế, mở rộng bán kính tìm kiếm, lưu tiến độ từng vòng ghép; kiểm soát tranh chấp giữ chỗ bằng PostgreSQL và đối chiếu yêu cầu chưa rõ kết quả | 25% |
| 3 | Nguyễn Gia Bách | B23DCVT042 | Ứng dụng tài xế và dẫn đường | Tổ chức các mô-đun Android, thống nhất điều hướng và thành phần giao diện; kiểm tra khả năng tiếp cận, phục hồi trạng thái và bản cài đặt tối ưu R8 trên thiết bị thật | Bật nhận chuyến, chia sẻ vị trí bằng foreground service, nhận/từ chối đề nghị; xác minh PIN, chỉ dẫn giọng nói, ước tính quãng đường còn lại; màn kết thúc chuyến, xác nhận thu tiền mặt, tra cứu thu nhập | 25% |
| 4 | Lê Anh Việt | B23DCVT453 | Thanh toán, thông báo và độ tin cậy giao dịch | Kế hoạch kiểm thử tích hợp, tiêu chí đánh giá và tổng hợp kết quả; kiểm tra xác thực, phân quyền và truyền thông điệp giữa các dịch vụ | Phiên thanh toán mô phỏng, xác thực thông báo kết quả, chặn ghi nhận trùng giữa hai phương thức; đối chiếu biên lai, thuế, hoa hồng, thu nhập; xử lý thông điệp lặp qua RabbitMQ, tích hợp FCM, kiểm thử giao dịch bị gián đoạn | 25% |

## 2. Giới thiệu nhanh

| Câu hỏi | Trả lời ngắn |
|---|---|
| Sản phẩm là gì? | Ứng dụng gọi xe máy và ô tô hai phía (khách và tài xế) cho Hà Nội, kèm backend điều phối |
| Người dùng | Khách đặt chuyến; tài xế nhận và thực hiện chuyến; quản trị viên duyệt tài khoản qua API |
| Ứng dụng | Một APK Android (Kotlin, Jetpack Compose), kiến trúc Clean + UDF, bốn module |
| Backend | 7 thành phần .NET 10 triển khai độc lập, 6 cơ sở dữ liệu PostgreSQL tách biệt |
| Điểm kỹ thuật trọng tâm | Ghép tài xế theo bán kính mở rộng dần, chống phân công và thanh toán trùng, PIN đón khách theo từng lần phân công, cứu chuyến khi tài xế không đón được khách, khôi phục hành trình sau khi app bị đóng |
| Bản đồ và tuyến | MapLibre + OpenFreeMap, tìm địa chỉ bằng Nominatim, tính tuyến và chỉ đường bằng Valhalla với dữ liệu OSM Việt Nam |
| Thanh toán | Tiền mặt (tài xế xác nhận đã thu) và thanh toán online qua cổng sandbox nội bộ, không dùng tiền thật |
| Kiểm thử | Hơn 1.600 unit test Android, hơn 2.100 test backend, 234 kịch bản UI test trên thiết bị thật |

## 3. Tính năng

### Khách hàng (Rider)

- **Tài khoản:** đăng ký, đăng nhập bằng email hoặc số điện thoại, tự làm mới
  phiên, đăng xuất; hồ sơ cá nhân và hạng thành viên Bronze → Silver → Gold →
  Platinum (giảm 3/5/8%).
- **Bản đồ và địa điểm:** bản đồ OpenStreetMap với GPS thật, tìm điểm đến tiếng
  Việt qua Nominatim, danh sách điểm đến gần đây.
- **Báo giá:** ba hạng xe (xe máy, ô tô, ô tô lớn), giá tính ở server theo tuyến
  Valhalla và khoá trong 5 phút; phụ phí cao điểm, VAT 8%, mã ưu đãi `TOI20`,
  `XEMAY15`; bảng giá chi tiết từng dòng.
- **Đặt chuyến:** thêm điểm dừng trung gian, đặt ngay hoặc hẹn 15/30/60 phút
  (worker server tự điều phối khi đến giờ, kể cả khi app đã đóng); bấm lại hoặc
  mất mạng không tạo chuyến thứ hai.
- **Trong chuyến:** vị trí tài xế và thời gian đến trực tiếp (SSE + polling),
  thẻ thông tin tài xế và xe, PIN 6 số để xác nhận đón, chat hai chiều, gọi tổng
  đài, huỷ trước khi bắt đầu.
- **Sau chuyến:** thanh toán tiền mặt hoặc online sandbox, hoá đơn chi tiết,
  đánh giá 1–5 sao kèm tip, lịch sử chuyến và đặt lại.

### Tài xế (Driver)

- **Duyệt tài khoản:** tài xế đăng ký ở trạng thái chờ, quản trị viên duyệt mới
  dùng được luồng tài xế; hồ sơ xe và biển số.
- **Nhận chuyến:** bật/tắt nhận chuyến, foreground service gửi vị trí mới mỗi 15
  giây; server loại vị trí cũ hơn 60 giây khỏi danh sách ứng viên.
- **Đề nghị chuyến:** tự hiện kèm đếm ngược 30 giây, có thông báo "Chuyến mới"
  khi app ở nền; nhận hoặc từ chối; mở lại app thì tự quay về chuyến đang giữ.
- **Thực hiện chuyến:** chỉ đường tới điểm đón và điểm trả với hướng dẫn giọng
  nói tiếng Việt, tự tính lại tuyến; xác minh PIN, bắt đầu, hoàn thành, xác nhận
  đã thu tiền mặt; báo không đón được khách để hệ thống tìm tài xế thay thế.
- **Thu nhập:** tổng hợp theo ngày và theo chuyến (cước → hoa hồng → thuế →
  thực nhận), điểm đánh giá, lịch sử chuyến.

### Hệ thống

- Ghép tài xế theo ba vòng bán kính 3 km → 10 km → 25 km trên Redis GEO; giữ chỗ
  chính thức do Driver service quyết trên PostgreSQL.
- **Ride Rescue:** khi tài xế không đón được khách, chuyến giữ nguyên mã và giá đã
  khoá, PIN cũ bị thu hồi và hệ thống tìm tài xế thay thế một lần.
- Projection Redis tự dựng lại từ PostgreSQL khi Redis khởi động lại hoặc mất dữ liệu.
- Outbox/inbox qua RabbitMQ, lệnh idempotent, thông báo đẩy FCM, quan sát hệ
  thống bằng OpenTelemetry (Jaeger, Prometheus, Grafana).

Danh sách đầy đủ và quy tắc nghiệp vụ: [docs/features.md](docs/features.md).

## 4. Demo

### Tải và cài APK

Tải `TOI-1.3.6.apk` tại trang
[Release v1.3.6](https://github.com/minhqng/ride-hailing-dispatch-platform/releases/tag/v1.3.6).
APK kết nối tới backend qua cáp USB (`http://127.0.0.1:8090/` qua `adb reverse`):

```powershell
adb -s <serial> reverse tcp:8090 tcp:8090
adb -s <serial> install TOI-1.3.6.apk
```

### Tài khoản demo

| Vai trò | Đăng nhập | Mật khẩu |
|---|---|---|
| Khách hàng | `rider-demo@toi.local` | `RiderDemo123!` |
| Tài xế | `driver-demo@toi.local` | `DriverDemo123!` (đã duyệt) |

Tài khoản chỉ tồn tại trên backend chạy cục bộ; cách tạo và seed dữ liệu ở
[docs/operations.md](docs/operations.md#35-tài-khoản-và-dữ-liệu-demo).

### Kịch bản trình diễn (6–8 phút, hai thiết bị)

1. **Khách** đăng nhập, cấp quyền vị trí, tìm điểm đến (ví dụ "Hồ Tây"), chọn
   hạng xe, thêm điểm dừng, nhập mã `TOI20` rồi đặt xe.
2. **Tài xế** đang bật nhận chuyến thấy đề nghị tự hiện (hoặc thông báo nếu app ở
   nền), bấm nhận và được chỉ đường bằng giọng nói tới điểm đón.
3. **Khách** theo dõi xe và thời gian đến, thử chat và nút gọi tổng đài.
4. **Tài xế** bấm "Đã đến", nhập PIN khách đọc, bắt đầu rồi hoàn thành chuyến.
5. **Tài xế** xác nhận đã thu tiền mặt; hoặc **khách** thanh toán online qua
   trang sandbox nội bộ.
6. **Khách** đánh giá, tip, xem hoá đơn và hạng thành viên; **tài xế** xem thu nhập.

Chỉ có một thiết bị thì dùng `scripts/demo/driver_bot.py` thay vai tài xế. Kịch
bản đầy đủ, danh sách kiểm tra trước giờ demo và xử lý sự cố:
[docs/demo-runbook.md](docs/demo-runbook.md).

## 5. Kiến trúc hệ thống

### Nguyên tắc nền

1. **Server sở hữu sự thật nghiệp vụ:** trạng thái chuyến (FSM), giá đã khoá,
   phân công, giữ chỗ, thanh toán và PIN.
2. **Tín hiệu không phải sự thật:** SSE, FCM, bản đồ và đồng hồ đếm ngược chỉ báo
   cho app đọc lại trạng thái chuẩn từ server.
3. **Lệnh có danh tính ổn định:** idempotency key, operation id, `expectedVersion`;
   timeout được coi là `UNKNOWN` và phải đối soát, không coi là thất bại.
4. **Fail closed:** thiếu cấu hình hoặc thông tin xác thực thì từ chối, không tạo
   danh tính hay token giả.
5. **Mỗi dịch vụ một cơ sở dữ liệu và một role:** không join, không khoá ngoại
   xuyên dịch vụ.

### Sơ đồ thành phần

```mermaid
flowchart TB
  subgraph Client["Thiết bị Android"]
    APP["APK TỚI<br/>Rider + Driver"]
  end

  subgraph External["Dịch vụ bên ngoài"]
    OSM["Nominatim / OpenFreeMap"]
    FCM["Firebase Cloud Messaging"]
  end

  subgraph Edge["Biên"]
    CADDY["Caddy (production)<br/>TLS"]
    GW["Gateway<br/>xác thực, proxy REST/SSE"]
  end

  subgraph Services["Dịch vụ nghiệp vụ (.NET 10)"]
    ID["Identity"]
    TRIP["Trip<br/>FSM, giá, PIN, chat"]
    DRV["Driver<br/>vị trí, giữ chỗ"]
    MATCH["Matching<br/>ghép theo vòng"]
    PAY["Payment<br/>mô phỏng ledger"]
    NOTI["Notification worker"]
  end

  subgraph Infra["Hạ tầng"]
    PG[("PostgreSQL<br/>6 DB / 6 role")]
    RD[("Redis<br/>GEO projection")]
    MQ[("RabbitMQ")]
    VH["Valhalla<br/>OSM Việt Nam"]
  end

  APP -->|HTTPS + JWT, SSE| CADDY --> GW
  APP -.->|bản đồ, địa chỉ| OSM
  GW --> ID & TRIP & DRV & MATCH & NOTI
  GW -->|/routing| VH
  TRIP -->|tính giá| VH
  TRIP -->|phân công, phiên tài xế| DRV
  MATCH -->|giữ chỗ| DRV
  MATCH -->|bắt đầu ứng viên| TRIP
  ID & TRIP & DRV & MATCH & PAY & NOTI --> PG
  DRV & MATCH --> RD
  TRIP & DRV & MATCH & PAY & NOTI <--> MQ
  NOTI --> FCM -.->|tín hiệu| APP
```

| Thành phần | Trách nhiệm | Dữ liệu |
|---|---|---|
| **Gateway** | Biên mỏng: xác thực bearer, allowlist đường dẫn, proxy REST/SSE, proxy `/routing/*` tới Valhalla có cache | Không có DB |
| **Identity** | Tài khoản, đăng nhập/làm mới/đăng xuất, phiên, duyệt tài xế, khoá đăng nhập | `identity_db` |
| **Trip** | FSM chuyến, báo giá và khoá giá, ưu đãi, hạng thành viên, chuyến hẹn giờ, điểm dừng, PIN, chat, hoá đơn, đánh giá, thu nhập, tiền mặt, sandbox thanh toán, saga và outbox | `trip_db` |
| **Driver** | Trạng thái sẵn sàng, vị trí, giữ chỗ, nhận đề nghị, phiên tài xế, hồ sơ xe, tự sửa projection Redis | `driver_db` + Redis |
| **Matching** | Ghép theo vòng bán kính trên Redis GEO, gọi Driver để giữ chỗ, mật độ tài xế ẩn danh | `matching_db` |
| **Payment** | Bộ mô phỏng authorize/capture/void có sổ cái | `payment_db` |
| **Notification** | Đăng ký thiết bị, inbox chống trùng, hàng đợi gửi, FCM HTTP v1 | `notification_db` |

### Ứng dụng Android

```mermaid
flowchart LR
  APPM[":app<br/>composition root, NavHost,<br/>foreground service, FCM"]
  PRES[":presentation<br/>Compose, ViewModel,<br/>UI state, design system"]
  DATA[":data<br/>Retrofit/OkHttp, DTO,<br/>repository, DataStore"]
  DOM[":domain<br/>Kotlin thuần: model,<br/>use case, port"]
  APPM --> PRES & DATA & DOM
  PRES --> DOM
  DATA --> DOM
```

- **UDF:** ViewModel giữ `StateFlow<UiState>` bất biến, màn hình collect theo
  vòng đời; snapshot cũ bị loại theo `statusVersion` khi SSE và polling chạy song song.
- **DI thủ công** qua `AppContainer`; một `AuthSessionManager` duy nhất làm mới
  token, tuần tự hoá bằng `Mutex`, token lưu trong DataStore riêng của app.
- **Điều hướng:** Navigation Compose type-safe; vai trò từ server chọn nhánh
  Auth, Rider (5 tab) hoặc Driver (5 tab).
- **Vị trí:** `LocationForegroundService` loại `location`, một collector duy nhất,
  mỗi mẫu mang session/sequence; không bịa toạ độ khi thiếu quyền hoặc mất GPS.
- **Khôi phục:** khi mở lại, app đọc phiên và chuyến đang mở từ server rồi đưa
  người dùng về đúng màn hình.

Chi tiết: [docs/architecture.md](docs/architecture.md).

## 6. Luồng nghiệp vụ chính

### Đặt chuyến đến khi hoàn thành

```mermaid
sequenceDiagram
  autonumber
  actor R as Khách (app)
  participant T as Trip
  participant M as Matching
  participant D as Driver
  actor X as Tài xế (app)
  participant P as Payment

  R->>T: POST /quotes (tuyến Valhalla)
  T-->>R: Báo giá, khoá 5 phút
  R->>T: POST /rides (quoteId, Idempotency-Key)
  T-->>R: Chuyến MATCHING
  T-)M: RideRequested (outbox → RabbitMQ)
  M->>M: GEOSEARCH Redis theo vòng 3 / 10 / 25 km
  M->>D: Giữ chỗ ứng viên (PostgreSQL)
  D--)T: DriverReserved → DRIVER_RESERVED
  X->>D: Nhận đề nghị (accept)
  D--)T: DriverAccepted → DRIVER_ACCEPTED
  T-)P: Lệnh authorize (saga)
  P--)T: Đã authorize → READY_TO_START
  X->>T: Đã đến điểm đón, xác minh PIN 6 số
  X->>T: Bắt đầu → IN_PROGRESS
  X->>T: Hoàn thành → COMPLETED
  X->>T: Đã thu tiền mặt (hoặc khách trả online sandbox)
  T--)R: SSE snapshot / FCM → app đọc lại trạng thái
```

### Vòng đời chuyến (FSM do Trip sở hữu)

```mermaid
stateDiagram-v2
  [*] --> MATCHING
  MATCHING --> DRIVER_RESERVED: giữ chỗ tài xế
  DRIVER_RESERVED --> MATCHING: từ chối / hết hạn đề nghị
  DRIVER_RESERVED --> DRIVER_ACCEPTED: tài xế nhận
  DRIVER_ACCEPTED --> DRIVER_ARRIVED: đã đến
  DRIVER_ACCEPTED --> READY_TO_START: thanh toán authorize
  DRIVER_ARRIVED --> READY_TO_START: thanh toán authorize
  READY_TO_START --> DRIVER_ARRIVED: đã đến
  DRIVER_ARRIVED --> IN_PROGRESS: PIN đúng + đã authorize
  READY_TO_START --> IN_PROGRESS: PIN đúng
  IN_PROGRESS --> COMPLETED: hoàn thành
  DRIVER_ACCEPTED --> RECOVERING: không đón được khách
  DRIVER_ARRIVED --> RECOVERING: không đón được khách
  READY_TO_START --> RECOVERING: không đón được khách
  RECOVERING --> MATCHING: nhả giữ chỗ cũ, vòng ghép mới
  MATCHING --> MATCH_FAILED: hết vòng ghép
  MATCHING --> CANCELLED: khách huỷ / không có tài xế thay thế
  DRIVER_RESERVED --> CANCELLED: khách huỷ
  DRIVER_ACCEPTED --> CANCELLED: khách huỷ
  DRIVER_ARRIVED --> CANCELLED: khách huỷ
  READY_TO_START --> CANCELLED: khách huỷ
  RECOVERING --> CANCELLED: khách huỷ / thanh toán lỗi
  COMPLETED --> [*]
  CANCELLED --> [*]
  MATCH_FAILED --> [*]
```

`COMPLETED`, `CANCELLED` và `MATCH_FAILED` là trạng thái kết thúc; thông điệp
đến muộn không thể đưa chuyến quay lại trạng thái hoạt động. Chat mở từ
`DRIVER_RESERVED` tới `IN_PROGRESS`.

### Ghép tài xế và Ride Rescue

| Vòng | Bán kính | Ứng viên tối đa |
|---|---:|---:|
| S0 | 3 km | 5 |
| S1 | 10 km | 10 |
| S2 | 25 km | 20 |

Ứng viên phải ở trạng thái `AVAILABLE`, có vị trí mới trong 60 giây và đúng hạng
xe. Chỉ chuyển vòng khi mọi lượt thử của vòng hiện tại đã có kết luận; hết S2 thì
chuyến `MATCH_FAILED`. Khi tài xế báo không đón được khách, chuyến chuyển
`RECOVERING`, thu hồi PIN cũ, nhả đúng giữ chỗ cũ rồi ghép lại với cùng mã chuyến
và giá đã khoá; mỗi chuyến được cứu tối đa một lần.

## 7. Dữ liệu, nhất quán và độ tin cậy

- **PostgreSQL theo dịch vụ:** sáu cặp `<service>_db` / `<service>_app`. Trip dùng
  OCC theo `version` và unique index bảo đảm mỗi khách chỉ có một chuyến đang hoạt động.
- **Idempotency:** `ride_create_keys` chặn tạo chuyến trùng (cùng khoá khác nội
  dung trả `IDEMPOTENCY_CONFLICT`); xác nhận tiền mặt, IPN sandbox và đánh giá đều
  idempotent; một chuyến không thể vừa thu tiền mặt vừa trả online.
- **Outbox/inbox:** sự kiện ghi cùng transaction nghiệp vụ, phát qua exchange
  `ride.events.v1` / `ride.commands.v1`; consumer ghi inbox rồi mới ACK, có hàng
  đợi `.retry` / `.dead`. Giao ít nhất một lần, không dùng 2PC.
- **Redis chỉ là projection:** mất Redis không mất giữ chỗ;
  `DriverProjectionRepairService` đối chiếu PostgreSQL mỗi 60 giây để dựng lại.
- **Mô hình nhất quán:** mạnh trong một transaction của một dịch vụ, cuối cùng
  giữa các dịch vụ; OCC và unique index là trọng tài cuối cùng.

## 8. Bảo mật

- JWT HS256: access token 15 phút, refresh token 30 ngày xoay vòng dùng một lần,
  thu hồi khi đăng xuất; khoá sau 5 lần đăng nhập sai trong 15 phút.
- Phiên tài xế gắn epoch/session do server cấp; thao tác sai phân công trả
  `403 DRIVER_SESSION_INVALID`.
- PIN đón khách sinh bằng CSPRNG, mã hoá bằng Data Protection, hạn 30 phút, sai 5
  lần thì khoá 15 phút; không xuất hiện trong snapshot, SSE hay log.
- Payload FCM chỉ chứa loại sự kiện và mã tham chiếu; thông báo hiển thị nội dung
  chung, không lộ mã định danh hay kết quả thanh toán.
- IPN sandbox ký HMAC-SHA256; production chỉ Caddy mở cổng 80/443, các dịch vụ
  nói chuyện nội bộ qua TLS.

## 9. Công nghệ sử dụng

| Lớp | Công nghệ |
|---|---|
| Android | Kotlin 2.4, Jetpack Compose (BOM 2026.09), Navigation Compose, Retrofit 3, OkHttp 4, DataStore, MapLibre Compose, Firebase Messaging, `compileSdk 37`, `targetSdk 36`, `minSdk 26` |
| Backend | .NET 10 / ASP.NET Core, EF Core 10, Npgsql, RabbitMQ.Client 7, StackExchange.Redis, OpenTelemetry |
| Dữ liệu và hạ tầng | PostgreSQL 18, Redis 8, RabbitMQ 4, Valhalla, Caddy 2, Docker Compose |
| Bản đồ | OpenStreetMap, OpenFreeMap (vector tile), Nominatim (tìm địa chỉ), Valhalla (tuyến, chỉ đường) |
| Quan sát | OpenTelemetry Collector, Jaeger, Prometheus, Grafana |
| Kiểm thử | JUnit, Compose UI Test, Accessibility Test Framework, xUnit, Testcontainers, Python E2E |

Phiên bản chi tiết: [docs/architecture.md](docs/architecture.md#công-nghệ),
`android/gradle/libs.versions.toml`, `backend/Directory.Packages.props`.

## 10. Cấu trúc mã nguồn

```text
.
├── android/                 Ứng dụng Android
│   ├── app/                 Composition root, NavHost, foreground service, FCM
│   ├── presentation/        Màn hình Compose, ViewModel, design system
│   ├── data/                Retrofit, repository, DataStore, uploader vị trí
│   └── domain/              Model, use case, port (Kotlin thuần)
├── backend/
│   ├── src/Gateway/         Reverse proxy và xác thực ở biên
│   ├── src/Services/        Identity, Driver, Trip, Matching, Payment (+ mã relay dùng chung)
│   ├── src/Workers/         Notification worker (FCM)
│   ├── src/BuildingBlocks/  Messaging, Security, Observability dùng chung
│   └── tests/               Test theo dịch vụ và test tích hợp Driver–Matching
├── deploy/prod/             Compose production một máy chủ và Caddyfile
├── infra/                   Khởi tạo PostgreSQL, OTel/Prometheus/Grafana, Valhalla
├── scripts/                 Stack demo, seed dữ liệu, driver bot, E2E API, backup/restore production
├── docs/                    Tài liệu kiến trúc, tính năng, vận hành, demo
└── compose*.yaml            Stack local: tích hợp, demo, notification
```

## 11. Cài đặt và chạy

**Yêu cầu:** Docker Engine + Compose v2, Python 3.9+, PowerShell 7 cho script
demo, Android Studio (hoặc JDK 17 + Android SDK `platforms;android-36` và
`platforms;android-37.0`), .NET 10 SDK nếu chạy test backend ngoài container.

**1. Backend**

```powershell
Copy-Item .env.example .env   # điền giá trị local; đặt GATEWAY_PORT=8090 cho APK demo
docker compose -p ride-hailing-mobile-integration `
  -f compose.yaml -f compose.integration.yaml up -d --build
curl.exe -fsS http://127.0.0.1:8090/health/ready
```

Stack tích hợp cần khoá ký và service token cục bộ (tạo bằng
`scripts/local-integration/mint-token.py`) và tile Valhalla cho Việt Nam; xem
[docs/operations.md](docs/operations.md#3-local-integration-stack).

**2. Ứng dụng Android**

Dùng APK phát hành (mục [Demo](#4-demo)) hoặc tự build biến thể `qaRelease`:

```powershell
cd android
.\gradlew.bat :app:assembleQaRelease `
  -PqaGatewayBaseUrl=http://127.0.0.1:8090/ `
  -PqaIdentityBaseUrl=http://127.0.0.1:8090/ `
  -PqaAllowLoopbackCleartext=true
```

`qaRelease` có package riêng `dev.ridehailing.mobile.qa` và được ký bằng khoá
test. Biến thể `release` để phân phối bắt buộc hai URL HTTPS thật
(`-PgatewayBaseUrl`, `-PidentityBaseUrl`) và `android/keystore.properties`.

**Một lệnh cho buổi demo** (dựng stack → build → ký → cài lên máy):

```powershell
pwsh -NoProfile -File scripts/demo/start-demo.ps1 -Serial <serial>
```

## 12. Kiểm thử và chất lượng

```powershell
cd android; .\gradlew.bat test                         # unit test JVM
cd android; .\gradlew.bat connectedDebugAndroidTest   # UI test trên máy thật/emulator
cd backend; dotnet test                                # cần Docker cho Testcontainers
python scripts/e2e/toi_pilot_e2e.py                    # E2E API, cấu hình biến E2E_*
```

Kết quả kiểm thử của bản 1.3.6:

| Nhóm | Kết quả |
|---|---|
| Unit test Android | 1.606 test đạt (domain 69, data 463, presentation 1.043, app 31) |
| Test backend | 2.125 test đạt trên 11 project (Trip 732, Matching 425, Driver 403, DriverMatching.Integration 182, Payment 114, Messaging 71, Gateway 68, Notification 50, Identity 43, Security 29, Observability 8) |
| UI test trên thiết bị | 234/234 kịch bản đạt trên hai Samsung SM-X110 chạy Android 15 và Android 16 |
| E2E thanh toán qua API | 45/45 ca đạt, gồm IPN gửi lặp và chặn thu tiền mặt sau khi đã trả online (HTTP 409) |
| Khả năng tiếp cận | Accessibility Test Framework trên 43 trạng thái giao diện; kiểm tra bố cục ở ba kích thước cửa sổ và cỡ chữ 2,0 |

## 13. Triển khai

| Môi trường | Tệp cấu hình | Ghi chú |
|---|---|---|
| Tích hợp cục bộ | `compose.yaml` + `compose.integration.yaml` | Bật messaging, matching, Ride Rescue, chuyến hẹn giờ, sandbox thanh toán |
| Identity demo (debug) | thêm `compose.demo.yaml` | Phiên demo cho bản debug, chỉ ở Development |
| Notification + FCM | thêm `compose.notification.yaml` | Mount service account Firebase chỉ đọc |
| Production một máy chủ | `deploy/prod/compose.yaml` | 12 dịch vụ, chỉ Caddy mở 80/443, TLS nội bộ; backup/restore bằng `scripts/deploy/` |

```mermaid
flowchart LR
  U["Điện thoại"] -->|HTTPS 443| C["Caddy<br/>Let's Encrypt"]
  C -->|TLS nội bộ| G["Gateway"]
  G --> S["Identity · Trip · Driver<br/>Matching · Notification"]
  S --> DB[("PostgreSQL")]
  S --> R[("Redis")]
  S --> Q[("RabbitMQ")]
  G --> V["Valhalla"]
  B["scripts/deploy<br/>backup.sh / restore.sh"] -.-> DB
```

Hướng dẫn cài đặt, DNS/TLS, cập nhật và rollback:
[docs/operations.md](docs/operations.md#6-production-một-host) và
[deploy/prod/README.md](deploy/prod/README.md).

## 14. Phạm vi và giới hạn

- Thanh toán là mô phỏng: tiền mặt được ghi nhận bằng xác nhận của tài xế; cổng
  online là sandbox nội bộ, không có tiền thật, không có đối soát hay hoàn tiền.
- APK phát hành kết nối backend qua cáp USB (HTTP loopback chỉ bật cho
  `qaRelease`); phân phối thật cần tên miền HTTPS ổn định nhúng vào APK lúc build.
- Chưa có KYC tài xế, chi trả thu nhập, gọi điện che số (chỉ có hotline), giao
  diện quản trị (quản trị viên dùng API).
- FCM cần `google-services.json` và service account Firebase riêng, không lưu
  trong repo.
- Production chạy trên một máy chủ, không có HA; phạm vi thử nghiệm là khu vực Hà Nội.

## 15. Tài liệu chi tiết

| Tài liệu | Nội dung |
|---|---|
| [docs/architecture.md](docs/architecture.md) | Kiến trúc: dịch vụ, Android, dữ liệu, messaging, realtime, bảo mật, triển khai, quyết định kiến trúc |
| [docs/features.md](docs/features.md) | Luồng Rider/Driver, bảng giá, ưu đãi, hạng thành viên, matching, Ride Rescue, thanh toán |
| [docs/operations.md](docs/operations.md) | Chạy stack cục bộ, kiểm thử, build APK, triển khai production, xử lý sự cố |
| [docs/demo-runbook.md](docs/demo-runbook.md) | Kịch bản demo trên hai thiết bị Android |
| [docs/release-notes-1.3.6.md](docs/release-notes-1.3.6.md) | Ghi chú phát hành bản 1.3.6 |
| [CONTRIBUTING.md](CONTRIBUTING.md) | Toolchain và quy trình đóng góp |

Tài liệu theo module nằm cạnh mã nguồn: `android/*/README.md`,
`backend/src/**/README.md`, `deploy/prod/README.md`, `infra/**/README.md`,
`scripts/e2e/README.md`.
