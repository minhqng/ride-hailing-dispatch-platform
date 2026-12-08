# 12 - Demo runbook (môn Mobile)

> **Mục tiêu:** chạy demo TỚI end-to-end trên emulator hoặc 2 điện thoại, không adb
> nếu dùng APK. Thời lượng kịch bản: 6-8 phút.
>
> **Trạng thái:** đã chạy thật trên emulator API 36 với APK `1.3.0-qa-local`
> (qaRelease, R8) trỏ Cloudflare quick tunnel. Ảnh chụp trong
> `C:\Users\leanh\toi-demo\screen-*.png`.

## 1. Tài khoản demo

| Vai | Đăng nhập | Mật khẩu | Ghi chú |
|---|---|---|---|
| Rider | `rider-demo@toi.local` | `RiderDemo123!` | Đã đăng ký, không cần duyệt |
| Driver | `driver-demo@toi.local` | `DriverDemo123!` | Đã duyệt; cần có row trong `driver_db` |

Nếu stack mới tinh, tạo tài khoản:

```powershell
# Register + approve driver qua API (admin key trong .env)
$g="http://127.0.0.1:8090"
# POST /auth/register {"accountIdentifier":"driver-demo@toi.local","password":"DriverDemo123!","displayName":"Driver Demo","role":"Driver"}
# POST /auth/accounts/driver-demo%40toi.local/approve  header X-Identity-Admin-Key
```

Seed row tài xế (bắt buộc, nếu không app báo "Chưa tải được quyền tài xế"):

```powershell
$env:DOCKER_HOST="tcp://<wsl-ip>:2375"
pwsh -NoProfile -File scripts/demo/seed-demo.ps1 -DriverId 'driver-demo@toi.local' -PostgresContainer <pg-id> -WslDistro ""
```

> Lưu ý: `driver_id` phải đúng **subject trong JWT**, tức email đầy đủ
> `driver-demo@toi.local`, không phải `driver-demo`.

## 2. Dựng stack

```powershell
# Docker Engine trong WSL Ubuntu-24.04
wsl -d Ubuntu-24.04 -u root -e systemctl start docker docker-tcp
$ip = (wsl -d Ubuntu-24.04 -e hostname -I).Trim().Split(' ')[0]
$env:DOCKER_HOST="tcp://${ip}:2375"
$env:DOCKER_CONFIG="$env:TEMP\docker-config-wsl"

# Stack (images đã build sẵn)
wsl -d Ubuntu-24.04 -u root -e bash -lc "cd /mnt/c/Users/leanh/AppData/Local/Temp/opencode/toi-demo && docker compose -p ride-hailing-mobile-integration -f compose.yaml -f compose.integration.yaml up -d"

# Health
(Invoke-WebRequest "http://127.0.0.1:8090/health/ready").StatusCode   # 200
```

Service token chỉ sống **15 phút**; nếu Matching trả 401 trong log:
mint lại 3 token rồi `up -d trip matching driver gateway`.

## 3. Tunnel + APK

```powershell
# Tunnel (quick tunnel đổi URL mỗi lần chạy)
C:\Users\leanh\toi-demo-tools\cloudflared.exe tunnel --url http://127.0.0.1:8090 --no-autoupdate

# Build qaRelease với URL mới
cd android
.\gradlew.bat :app:assembleQaRelease `
  -PqaGatewayBaseUrl=https://<tunnel>/ `
  -PqaIdentityBaseUrl=https://<tunnel>/
```

APK qaRelease build ra **unsigned** (keystore.properties hiện chỉ cấu hình
`qaTest` với đường dẫn ngoài repo). Ký tay:

```powershell
$bt="C:\Users\leanh\Android\Sdk\build-tools\37.0.0"
& "$bt\zipalign.exe" -f -p 4 app-qaRelease-unsigned.apk app-qaRelease-aligned.apk
& "$bt\apksigner.bat" sign --ks C:\Users\leanh\toi-demo-keystore.jks `
  --ks-pass pass:toi-demo-pass --key-pass pass:toi-demo-pass `
  --ks-key-alias toi-demo --out TOI-1.3.0-demo.apk app-qaRelease-aligned.apk
```

Cài: `adb install -r TOI-1.3.0-demo.apk` (package `dev.ridehailing.mobile.qa`).

## 4. Kịch bản demo (6-8 phút)

| Bước | Ai | Thao tác | Điểm nhấn |
|---|---|---|---|
| 1 | Rider | Đăng nhập `rider-demo` | Splash/login UI sand-coral |
| 2 | Rider | Cấp quyền vị trí | Bản đồ OpenFreeMap, GPS thật |
| 3 | Rider | Nhập điểm đến (vd "Ho Tay") | Nominatim + gợi ý |
| 4 | Rider | Chọn xe máy/ô tô, xem giá | Quote Valhalla, giá khoá 5 phút |
| 5 | Rider | Đặt xe | Trạng thái "Đang tìm tài xế" |
| 6 | Driver | Đăng nhập `driver-demo`, bấm Tìm khách | Online, chia sẻ vị trí |
| 7 | Driver | **Offer tự hiện** (banner + màn hình chuyến mới, đếm ngược 30s) | Offer discovery, không cần bấm |
| 8 | Driver | Nhận chuyến → Đã đến → nhập PIN | PIN do rider cung cấp |
| 9 | Driver | Bắt đầu → Hoàn thành | Map route, trạng thái realtime |
| 10 | Driver | Màn hình kết thúc | **"Thanh toán: Chờ thu tiền mặt"** (không phải "Đã thu") |
| 11 | Rider | Tab Chuyến đi | Lịch sử + receipt |
| 12 | Rider | Tab Ưu đãi / Tài khoản | Promo, hạng thành viên |

**Mẹo:** nếu chỉ có 1 máy, dùng driver bot thay cho app tài xế:

```powershell
python scripts/demo/driver_bot.py
```

## 5. Fallback

| Sự cố | Xử lý |
|---|---|
| Tunnel chết | Chạy cloudflared mới, build lại APK (URL nằm trong BuildConfig) |
| App báo "Chưa tải được quyền tài xế" | Seed `driver_db` đúng `driver_id` = email; restart app |
| Matching không ra offer | Kiểm tra token 15 phút, `docker logs ...matching-1` |
| GPS emulator đứng | `adb emu geo fix 105.8524 21.0287` |
| Quá tải RAM | Đóng bớt app; emulator cần ~2.5 GB commit |

## 6. Giới hạn cần nói khi bảo vệ

- Payment là **simulator**, demo dùng **tiền mặt**; receipt hiện "Chờ thu tiền mặt"
  vì chưa có bước xác nhận thu tiền.
- Không có KYC/giấy phép, không phải sản phẩm thương mại.
- Chưa test 2 điện thoại thật; đã test 1 emulator + API driver bot.
- Chưa có CI; unit test JVM pass, chưa có connected test trong CI.

## 7. Cập nhật 1.3.1 (multi-stop, đặt lịch, offer nền)

- **Multi-stop**: trong màn đặt xe bấm "+ Thêm điểm dừng", chọn 1 điểm; giá tính lại theo toàn tuyến.
- **Đặt lịch**: chọn Bây giờ / 15 / 30 / 60 phút; chuyến PENDING hiện ở Home kèm nút huỷ; worker server tự tạo chuyến khi đến giờ (kể cả app đóng).
- **Offer khi app nền**: driver online rồi bấm Home; khi rider đặt chuyến sẽ có notification "Chuyến mới", bấm mở đúng màn nhận chuyến.
- **Mã ưu đãi**: nhập TOI20 hoặc XEMAY15 trong màn xác nhận; dòng giảm giá lấy từ server.
- **Gọi tổng đài**: nút trong chuyến mở dialer tới hotline cấu hình.
- **Điểm đến gần đây**: 5 điểm gần nhất hiện khi ô tìm kiếm trống.

> Bản 1.3.1 dùng package `dev.ridehailing.mobile.qa`; gỡ bản 1.3.0 trước khi cài nếu đổi máy.
> Tunnel mới phải build lại APK: `-PqaGatewayBaseUrl=... -PqaIdentityBaseUrl=...`.


## 8. Demo trên điện thoại thật

```powershell
# 1. Bật USB debugging trên điện thoại, cắm cáp, kiểm tra
adb devices

# 2. Một lệnh: stack + tunnel + build + ký + cài + cấp quyền
pwsh -NoProfile -File scripts/demo/start-demo.ps1 -Serial <serial>
```

Script sẽ in ra gateway URL, tài khoản và đường dẫn APK. Nếu Cloudflare trả 429, chờ 30-60 phút hoặc truyền `-GatewayUrl https://...` bằng tunnel có sẵn.

Checklist trên máy:
- [ ] Cấp vị trí "While using the app", bật GPS độ chính xác cao.
- [ ] Cấp quyền thông báo (Android 13+).
- [ ] Tắt tối ưu pin cho TỚI (driver chạy nền).
- [ ] Đăng nhập driver, bấm Online, thử tắt màn hình rồi tạo chuyến từ máy rider.
- [ ] Xác nhận notification "Chuyến mới" mở đúng màn nhận chuyến.
- [ ] Thử multi-stop và đặt lịch 15 phút.

> Package demo là `dev.ridehailing.mobile.qa`. Bản release chính thức (`.mobile`) cần domain HTTPS thật, không dùng quick tunnel.


> Script `start-demo.ps1` tự mint lại 3 service token với TTL **720 phút** trước khi `compose up`. Mặc định của `mint-token.py` chỉ 15 phút — nếu mint tay, matching sẽ chết giữa demo với lỗi 401 `PERMISSION_UNCONFIRMED`.


### 8.1 Tablet Wi-Fi không có GPS

Galaxy Tab A9 Wi-Fi (SM-X110) không có GNSS. Trên mỗi máy chạy:

```powershell
$adb = "C:\Users\leanh\Android\Sdk\platform-tools\adb.exe"
$id  = "<serial>"
& $adb -s $id shell appops set 2000 android:mock_location allow
& $adb -s $id shell cmd location providers add-test-provider gps --requiresSatellite
& $adb -s $id shell cmd location providers set-test-provider-enabled gps true
& $adb -s $id shell cmd location providers set-test-provider-location gps --location 20.978225,105.775525 --accuracy 5
```

Gửi lại lệnh `set-test-provider-location` mỗi ~30 giây (hoặc trước khi đặt chuyến) vì matching bỏ qua vị trí cũ hơn 60 giây.

### 8.2 Bằng chứng E2E 2 máy (2026-12-08)

- Rider: đặt Hồ Tây, mã chuyến `53489547-...`, cước **127.654đ**.
- Driver: offer hiện trên máy 2, nhận chuyến, PIN `269 969`, hoàn thành.
- Rider history: **Đã hoàn thành**, 127.654đ, tiền mặt.
- Driver home: **94.558đ net**, 1 chuyến.
- Ảnh: `e2e-driver-2/3`, `e2e-rider-3/4`, `e2e-driver-5` trong `C:\Users\leanh\toi-demo`.

> Bán kính matching đã mở 3/10/25 km cho demo 2 quận; production nên trả về 1/3/6 km.


## 9. Cập nhật 1.3.2 (chờ tài xế, chỉ đường, ETA)

- **Màn chờ tài xế**: hiện mm:ss từ `createdAt` server, gợi ý mở rộng bán kính, nút huỷ; chỉ báo lỗi khi server trả `MATCH_FAILED`.
- **Chỉ đường tài xế**: trước khi đón = vị trí tài xế → điểm đón; sau khi bắt đầu = vị trí tài xế → điểm trả; tự tính lại mỗi 300 m.
- **Giọng nói**: TTS tiếng Việt đọc maneuver ("Sau 180 m, rẽ phải"), có nút tắt tiếng; chỉ đọc khi có route thật.
- **ETA động**: "Còn 2,3 km · 7 phút" theo vị trí hiện tại và duration của route; fallback 20 km/h.
- **Heartbeat vị trí 20 giây**: tài xế đứng yên vẫn còn trong matching (trước đây quá 60 giây là bị loại, khiến rider tìm không ra).

> Nếu tài xế ở ngoài bán kính 25 km thì vẫn không match; màn chờ sẽ hiện thay vì im lặng.


## 10. Cập nhật 1.3.2 (profile, thu tiền mặt, ETA rider)

- Header tài xế hiển thị **tên + biển số** từ `GET /driver/profile` (fallback "Tài xế" nếu lỗi).
- Chuyến CASH hoàn thành có nút **Đã thu tiền mặt**; receipt rider chỉ đổi "Đã thu tiền mặt" sau khi xác nhận (`POST /rides/{id}/cash-collected`).
- Rider active trip hiện **"Tài xế còn ~N phút"** (ẩn nếu vị trí cũ >2 phút).
- Nếu app mở lại mà chưa chia sẻ vị trí: sheet hiện **"Chưa chia sẻ vị trí"** + **Khôi phục phiên** / **Đăng nhập lại**.

- **Giữ WSL sống**: WSL2 tự tắt VM khi không có phiên `wsl.exe` → container chết, tunnel trả 502. `start-demo.ps1` đã pin một phiên `sleep 100000`; nếu nghi ngờ, kiểm tra `wsl -l --running` và chạy lại script.
> Sau khi cài lại/clear app, tài xế phải đăng nhập lại để có grant chia sẻ vị trí; heartbeat 20s giữ vị trí tươi.


## 11. Cập nhật 1.3.3 (tự phục hồi GEO, điều hướng chuyến, địa chỉ offer)

- **Driver service tự rebuild Redis GEO** sau khi Redis restart/flush: `DriverProjectionRepairService` chạy 5 giây sau khởi động và mỗi 60 giây, đối chiếu PostgreSQL (trạng thái, version, session epoch, vị trí <=5 phút) rồi dựng lại `driver:candidates`. Log: `Driver projection repair rebuilt N of M projection(s)`.
  - Đã kiểm chứng: xoá `driver:projection:*` + `driver:candidates`, không chạy app, restart driver container → GEO có lại sau ~14 giây.
- **Tự vào chuyến đang giữ**: driver Home tự điều hướng sang màn chuyến khi trạng thái server là RESERVED/ON_TRIP có `currentTripId` (khắc phục trường hợp accept bị mất phản hồi, tài xế kẹt ở Home với "Đang giữ chuyến").
- **Offer hiện địa chỉ thật**: màn offer reverse-geocode toạ độ điểm đón/trả (Nominatim) và hiển thị địa chỉ 2 dòng; không có thì "Đang cập nhật địa chỉ".
- **Hết hạn ưu đãi** hiển thị giờ máy `HH:mm`; PIN rider hiển thị `HH:mm · dd/MM/yyyy`.

### Lưu ý vận hành
- Nếu đã **force-stop / clear app tài xế** giữa buổi demo: mở lại app rồi bấm **Tạm dừng nhận chuyến → Bật nhận chuyến** để cấp lại phiên chia sẻ vị trí (location cũ sẽ bị server trả 409 `STALE_COMMAND` cho tới khi làm vậy). Đừng kill app tài xế sát giờ demo.
- Trước khi demo nên kiểm tra: `docker exec <redis> redis-cli TYPE driver:candidates` phải là `zset` và có `driver-demo@toi.local`.


## 12. Cổng thanh toán giả lập (Sandbox nội bộ)

Mục đích: demo luồng **thanh toán online** (tạo link → mở cổng → webhook → hoá đơn) mà không cần merchant account bên thứ ba. Toàn bộ nằm trong Trip service, mặc định **tắt**.

### Cấu hình
- `Payment__Sandbox__Enabled=true` (chỉ bật trong `compose.integration.yaml`).
- `Payment__Sandbox__Secret=<chuỗi ngẫu nhiên>` — khoá HMAC-SHA256 cho IPN.
- `Payment__Sandbox__PublicBaseUrl` — để **trống** để link checkout lấy theo Host của request (gateway đã forward Host gốc), nhờ vậy đổi tunnel không cần sửa `.env` hay restart Trip.
- Gateway mở route công khai `/sandbox/*` → Trip (trang checkout mở bằng trình duyệt, không Bearer token).

### Luồng
1. Rider bấm **Thanh toán online (Sandbox)** trên màn chuyến đang đi/đã xong.
2. App gọi `POST /rides/{tripId}/sandbox-payment` → nhận `checkoutUrl`, mở bằng trình duyệt.
3. Trang checkout ghi rõ “Sandbox nội bộ, không phải giao dịch thật”, có **Thanh toán thử** / **Huỷ**.
4. Form POST `/sandbox/ipn` kèm chữ ký HMAC; Trip xác thực, đánh dấu session PAID và ghi `online_paid_at` (idempotent, giữ mốc đầu tiên).
5. App poll `GET /rides/{tripId}/sandbox-payment` mỗi 2 giây → hoá đơn hiện **Đã thanh toán online**, tài xế không còn nút “Đã thu tiền mặt”.
6. Trang thành công có link `toi://payment/return?tripId=...` để quay lại app.

### Lưu ý
- Không có tiền thật; mọi chỗ hiển thị đều ghi Sandbox.
- Không dùng cho production: nằm trong Trip service, không có đối soát/hoàn tiền.

