# Demo runbook

Kịch bản chạy demo TỚI 1.3.6 end-to-end trên hai điện thoại/tablet Android (một
máy Rider, một máy Driver), thời lượng 6–8 phút. Lệnh chi tiết hơn ở
[operations.md](operations.md).

## 1. Chuẩn bị

| Thành phần | Yêu cầu |
|---|---|
| Máy chủ demo | Windows + WSL `Ubuntu-24.04` có Docker (systemd unit `docker` và `docker-tcp` mở Docker API ở cổng 2375 trong WSL), Python 3, PowerShell 7, Android Studio (script dùng JBR của Android Studio làm `JAVA_HOME`), Android SDK (`ANDROID_HOME` hoặc `%USERPROFILE%\Android\Sdk`, có `build-tools\37.0.0`) |
| Repo | `.env` đã điền theo [operations.md](operations.md) mục 3.1, **`GATEWAY_PORT=8090`**, có `PAYMENT_SANDBOX_SECRET` và Identity production |
| Valhalla | Tile OSM Việt Nam đã build (xem [infra/routing/valhalla/README.md](../infra/routing/valhalla/README.md)) |
| Thiết bị | Bật "USB debugging", đã chấp nhận dialog RSA của máy chủ |
| APK | `qaRelease` 1.3.6 (`dev.ridehailing.mobile.qa`), base URL `http://127.0.0.1:8090/` |

### Tài khoản demo

| Vai | Đăng nhập | Mật khẩu |
|---|---|---|
| Rider | `rider-demo@toi.local` | `RiderDemo123!` |
| Driver | `driver-demo@toi.local` | `DriverDemo123!` (đã duyệt) |

Stack mới tinh thì tạo tài khoản và seed row tài xế theo
[operations.md](operations.md) mục 3.5. `driver_id` trong `driver_db` phải là
email đầy đủ `driver-demo@toi.local` (đúng subject JWT).

## 2. Dựng backend

```powershell
pwsh -NoProfile -File scripts/demo/start-valhalla.ps1
pwsh -NoProfile -File scripts/demo/start-demo.ps1 -SkipBuild -GatewayUrl http://127.0.0.1:8090
```

`start-demo.ps1` khởi động Docker trong WSL và giữ một phiên WSL nền để VM không
tự tắt giữa demo, mint lại 3 service token 720 phút vào `.env`, chạy
`compose.yaml` + `compose.integration.yaml`, seed `driver-demo@toi.local` nếu thiếu
rồi chờ Gateway `:8090` sẵn sàng. Kiểm tra:

```powershell
(Invoke-WebRequest "http://127.0.0.1:8090/health/ready").StatusCode   # 200
pwsh -NoProfile -File scripts/demo/start-valhalla.ps1 -Status
```

## 3. Cài APK

### Cách A: cáp USB (mặc định của bản 1.3.6)

Dùng APK phát hành `TOI-1.3.6.apk` (trang Release `v1.3.6`), hoặc tự build bản loopback rồi ký tay
theo [operations.md](operations.md) mục 5.1:

```powershell
cd android
.\gradlew.bat :app:assembleQaRelease -PqaGatewayBaseUrl=http://127.0.0.1:8090/ `
  -PqaIdentityBaseUrl=http://127.0.0.1:8090/ -PqaAllowLoopbackCleartext=true
```

Trên **mỗi** máy:

```powershell
adb devices
adb -s <serial> reverse tcp:8090 tcp:8090
adb -s <serial> install -r <TOI-demo.apk>
```

`adb reverse` mất khi rút cáp hoặc khởi động lại adb; chạy lại lệnh trước khi demo.

### Cách B: Cloudflare quick tunnel

```powershell
pwsh -NoProfile -File scripts/demo/start-demo.ps1 -Serial <serial>
```

Script mở quick tunnel, build `qaRelease` với URL tunnel, ký bằng keystore demo
(`-KeystorePath`, mặc định `%USERPROFILE%\toi-demo-keystore.jks`; truyền
`-KeystorePass` và `-KeystoreAlias` cho keystore của bạn), ghi APK ra `-OutApk`
(mặc định `%USERPROFILE%\toi-demo\TOI-demo.apk`), cài lên máy, cấp quyền vị
trí/thông báo và in ra URL + đường dẫn APK. Cần `cloudflared` (`-CloudflaredPath`, mặc định
`%USERPROFILE%\toi-demo-tools\cloudflared.exe`). URL tunnel nằm trong APK: tunnel
mới phải build và cài lại. Cloudflare trả 429 thì chờ 30–60 phút hoặc dùng cách A.

## 4. Thiết lập trên máy

- [ ] Quyền vị trí "Trong khi dùng ứng dụng", GPS độ chính xác cao.
- [ ] Quyền thông báo (Android 13+).
- [ ] Tắt tối ưu pin cho TỚI trên máy Driver (offer nền, foreground service).
- [ ] Driver đăng nhập, bấm **Bắt đầu nhận chuyến**, header hiện tên + biển số.
- [ ] Thử tắt màn hình máy Driver, đặt chuyến từ máy Rider: thông báo "Chuyến mới"
      mở đúng màn nhận chuyến.

**Máy không có GPS** (tablet Wi-Fi): bật test provider và gửi lại vị trí mỗi
~30 s hoặc ngay trước khi đặt chuyến (Matching chỉ nhận vị trí mới trong 60 s):

```powershell
adb -s <serial> shell appops set 2000 android:mock_location allow
adb -s <serial> shell cmd location providers add-test-provider gps --requiresSatellite
adb -s <serial> shell cmd location providers set-test-provider-enabled gps true
adb -s <serial> shell cmd location providers set-test-provider-location gps --location 21.0287,105.8524 --accuracy 5
```

Emulator: `adb emu geo fix 105.8524 21.0287`.

## 5. Kịch bản (6–8 phút)

| Bước | Ai | Thao tác | Điểm nhấn |
|---|---|---|---|
| 1 | Rider | Đăng nhập `rider-demo@toi.local`, cấp quyền vị trí | Bản đồ OpenFreeMap, điểm đón từ GPS thật |
| 2 | Rider | Tìm điểm đến (vd. "Hồ Tây"); để ô trống để thấy điểm đến gần đây | Nominatim, gợi ý tiếng Việt |
| 3 | Rider | Chọn hạng xe, **+ Thêm điểm dừng**, nhập `TOI20` | Quote Valhalla, breakdown, giá khoá 5 phút, dòng giảm giá từ server |
| 4 | Rider | (Tuỳ chọn) chọn **15 phút** để giới thiệu đặt lịch, rồi huỷ trên Trang chủ | Chuyến hẹn giờ do worker server điều phối |
| 5 | Rider | Đặt xe **Bây giờ** | Màn chờ đồng hồ mm:ss, nút huỷ luôn hiện |
| 6 | Driver | Offer tự hiện (hoặc thông báo nếu app ở nền) | Địa chỉ đón/trả thật, đếm ngược |
| 7 | Driver | **Nhận chuyến** → chỉ đường tới điểm đón | Giọng nói tiếng Việt, "Còn x km · y phút" |
| 8 | Rider | Thấy thẻ tài xế, "Tài xế còn ~N phút"; thử chat và nút gọi tổng đài | Vị trí tài xế trực tiếp, chat hai chiều |
| 9 | Driver | **Đã đến** → nhập PIN Rider đọc → **Bắt đầu** | PIN 6 số, khoá sau 5 lần sai |
| 10 | Driver | Chạy chuyến → **Hoàn thành** | Route tới điểm trả, trạng thái realtime |
| 11 | Driver | **Đã thu tiền mặt** | Hoá đơn Rider đổi sang "Đã thu tiền mặt" |
| 12 | Rider | Đánh giá sao + tip ở màn hoàn tất; mở hoá đơn trong tab Chuyến đi | Breakdown cước, promo, thành viên, thuế |
| 13 | Rider | Tab Tài khoản: membership; tab Ưu đãi | Hạng, tiến độ lên hạng |
| 14 | Driver | Tab Thu nhập/Chuyến | Net sau hoa hồng và thuế, điểm đánh giá |

**Biến thể thanh toán online:** ở bước 10–11, Rider bấm **Thanh toán online
(Sandbox)** → trình duyệt mở trang checkout nội bộ ("không phải giao dịch thật")
→ **Thanh toán thử** → quay lại app; hoá đơn hiện "Đã thanh toán online" và tài xế
không còn nút "Đã thu tiền mặt".

**Chỉ có một máy:** dùng driver bot thay app tài xế (không đăng nhập
`driver-demo` trên máy cùng lúc):

```powershell
$env:DEMO_BASE_URL = 'http://127.0.0.1:8090'
$env:DEMO_DRIVER_IDENTIFIER = 'driver-demo@toi.local'; $env:DEMO_DRIVER_PASSWORD = 'DriverDemo123!'
$env:DEMO_RIDER_IDENTIFIER = 'rider-demo@toi.local';   $env:DEMO_RIDER_PASSWORD = 'RiderDemo123!'
python scripts/demo/driver_bot.py
```

## 6. Kiểm tra trước giờ demo

- [ ] `/health/ready` trả 200; `start-valhalla.ps1 -Status` báo route OK.
- [ ] `docker exec <redis> redis-cli TYPE driver:candidates` là `zset` và có
      `driver-demo@toi.local` khi tài xế đang online.
- [ ] Không còn chuyến active cũ: `reset-demo.ps1 -DriverId 'driver-demo@toi.local' -Force`.
- [ ] `adb reverse` còn hiệu lực trên cả hai máy (cách A).
- [ ] Không force-stop/clear app tài xế sát giờ demo. Nếu đã làm, mở lại app và
      đăng nhập lại; app tự khôi phục phiên chia sẻ vị trí.

## 7. Sự cố thường gặp

| Sự cố | Xử lý |
|---|---|
| App báo "Chưa tải được quyền tài xế" | Seed `driver_db` với `driver_id` = email, mở lại app |
| Rider chờ mãi không có offer | Tài xế chưa online hoặc vị trí cũ hơn 60 s / ngoài 25 km; gửi lại vị trí test provider |
| Matching log 401 | Service token hết hạn: chạy lại `start-demo.ps1` |
| Tài xế hiện "Đang cập nhật vị trí" lâu | Kiểm tra GPS/mạng; máy không GPS thì gửi lại `set-test-provider-location` |
| App không kết nối (cách A) | Chạy lại `adb -s <serial> reverse tcp:8090 tcp:8090` |
| Tunnel 502 / chết (cách B) | Chạy lại `start-demo.ps1`, cài lại APK mới |
| Trang checkout sandbox không mở | Kiểm tra `PAYMENT_SANDBOX_SECRET` và Trip đang chạy |
| Máy chủ thiếu RAM | Đóng ứng dụng khác; emulator cần khoảng 2,5 GB |

## 8. Giới hạn cần nói khi trình bày

- Thanh toán là mô phỏng: tiền mặt ghi nhận bằng xác nhận của tài xế; cổng online
  là sandbox nội bộ, không có tiền thật.
- Không có KYC, payout, hoá đơn điện tử; không phải sản phẩm thương mại.
- Gọi điện là hotline qua trình quay số, không phải cuộc gọi che số.
- Bản USB loopback chỉ dành cho demo; bản `release` bắt buộc HTTPS production.
- Bán kính matching mặc định 3/10/25 km để ghép được hai máy ở hai quận.
