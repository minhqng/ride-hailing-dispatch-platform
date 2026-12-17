# Vận hành, kiểm thử và phát hành

Lệnh và quy trình để chạy TỚI ở local, kiểm thử, build APK và triển khai một
host. Kịch bản demo ở [demo-runbook.md](demo-runbook.md); kiến trúc ở
[architecture.md](architecture.md).

Placeholder dùng trong tài liệu: `<repo>`, `<domain>`, `<tunnel-host>`,
`<serial>`, `<keystore.jks>`, `<store-password>`. Không dán giá trị thật vào tài
liệu, ticket hay log.

## 1. Môi trường

| | Local integration | Demo (USB hoặc tunnel) | Production một host |
|---|---|---|---|
| Compose project | `ride-hailing-mobile-integration` | như local | `toi-prod` |
| File | `compose.yaml` + `compose.integration.yaml` | như local | `deploy/prod/compose.yaml` |
| Edge | loopback `127.0.0.1` | `adb reverse` hoặc Cloudflare Tunnel | Caddy 80/443 + Let's Encrypt |
| APK | debug | `qaRelease` (`dev.ridehailing.mobile.qa`) | `release` (`dev.ridehailing.mobile`) |
| Mục đích | phát triển, E2E API | demo trên máy thật | chạy thử một host |

## 2. Công cụ

- **Android:** Gradle wrapper (`android/gradlew`), JDK 17 (toolchain tự tải hoặc
  JBR của Android Studio), Android SDK có `platforms;android-37.0`,
  `platforms;android-36`, `build-tools;36.0.0` (CI) và `build-tools;37.0.0`
  (zipalign/apksigner dùng trong các lệnh ký bên dưới và `start-demo.ps1`).
- **Backend:** .NET 10 SDK (`backend/global.json`) hoặc container
  `mcr.microsoft.com/dotnet/sdk:10.0`.
- **Stack:** Docker Engine + Compose v2. Trên Windows, các script demo gọi Docker
  trong WSL distro `Ubuntu-24.04` (đổi bằng `-WslDistro`).
- **Script:** Python 3.9+ (chỉ thư viện chuẩn), PowerShell 7 cho `scripts/demo/*.ps1`.

## 3. Local integration stack

### 3.1 Chuẩn bị `.env`

```bash
cp .env.example .env
sed -i "s|^INTEGRATION_AUTH_SIGNING_KEY=.*|INTEGRATION_AUTH_SIGNING_KEY=$(python3 -c 'import secrets; print(secrets.token_urlsafe(48))')|" .env
```

Điền mật khẩu PostgreSQL/RabbitMQ chỉ dùng local. Các biến cần thêm khi chạy
overlay integration:

| Biến | Ý nghĩa |
|---|---|
| `INTEGRATION_AUTH_ISSUER/AUDIENCE/SIGNING_KEY` | Khoá HS256 local mà Gateway, Trip, Driver, Matching dùng để xác thực |
| `INTEGRATION_{TRIP,DRIVER,MATCHING}_SERVICE_TOKEN` | Service token mint bằng `mint-token.py` (mục 3.2) |
| `GATEWAY_PORT` | `8080` mặc định; đặt `8090` cho APK demo |
| `PAYMENT_SANDBOX_SECRET` | Khoá HMAC của sandbox thanh toán; overlay bật sandbox nên Trip không khởi động nếu thiếu |
| `PAYMENT_SANDBOX_PUBLIC_BASE_URL` | Để trống: link checkout lấy theo `Host` của request |
| `IDENTITY_PRODUCTION_ENABLED=true`, `IDENTITY_DB_MIGRATE_ON_STARTUP=true` | Bật tài khoản thật (đăng ký/đăng nhập) cho app |
| `IDENTITY_AUTH_ISSUER/AUDIENCE/SIGNING_KEY` | Phải trùng giá trị `INTEGRATION_AUTH_*` để token Identity được các service chấp nhận |
| `IDENTITY_ADMIN_KEY`, `IDENTITY_MFA_ENCRYPTION_KEY` | ≥ 16 ký tự; base64 đúng 32 byte (`openssl rand -base64 32`) |

`.env` không bao giờ được commit.

### 3.2 Service token

```bash
set -a; . ./.env; set +a
mint() { python3 scripts/local-integration/mint-token.py --role "$1" --subject "$2" --minutes 720; }
export INTEGRATION_TRIP_SERVICE_TOKEN="$(mint TripService trip-service)"
export INTEGRATION_DRIVER_SERVICE_TOKEN="$(mint DriverService driver-service)"
export INTEGRATION_MATCHING_SERVICE_TOKEN="$(mint MatchingService matching-service)"
```

Mặc định token sống 15 phút (tối đa 10080 phút); demo nên dùng 720 phút.
Token chỉ đọc lúc khởi động, nên sau khi mint lại phải recreate `trip driver
matching`. `scripts/demo/start-demo.ps1` tự mint token 720 phút và ghi vào `.env`.

### 3.3 Khởi động, kiểm tra, dừng

```bash
docker compose -p ride-hailing-mobile-integration \
  -f compose.yaml -f compose.integration.yaml up -d --build
INTEGRATION_STRICT_ACCEPTANCE=1 bash scripts/local-integration/verify-runtime.sh
bash scripts/local-integration/teardown.sh             # giữ volume
bash scripts/local-integration/teardown.sh --volumes   # xoá volume integration
```

- Luôn truyền `-p ride-hailing-mobile-integration`, không đặt
  `COMPOSE_PROJECT_NAME`; script kiểm tra và từ chối project khác.
- Overlay bật: Trip messaging/cleanup/recovery, chuyến hẹn giờ, sandbox thanh
  toán, Driver fact relay, Matching intake + rescue replacement, service identity
  và route Gateway. Chi tiết ở [infra/integration/README.md](../infra/integration/README.md).
- Thêm `compose.demo.yaml` nếu cần Identity demo cho bản **debug** (mật khẩu
  `ride-demo-local`, chỉ Development).
- Profile quan sát: `docker compose --profile obs up -d` (OpenTelemetry collector,
  Jaeger 16686, Prometheus 9090, Grafana 3000).

### 3.4 Valhalla

Valhalla không nằm trong compose chính. Dữ liệu và cách build tile ở
[infra/routing/valhalla/README.md](../infra/routing/valhalla/README.md). Trên Windows:

```powershell
pwsh -NoProfile -File scripts/demo/start-valhalla.ps1          # chạy/tái dùng container
pwsh -NoProfile -File scripts/demo/start-valhalla.ps1 -Status  # chỉ đọc
pwsh -NoProfile -File scripts/demo/start-valhalla.ps1 -Stop
```

Script gắn container vào network integration với alias `valhalla`, nên Gateway và
Trip dùng `http://valhalla:8002` (đổi bằng `VALHALLA_BASE_URL`).

### 3.5 Tài khoản và dữ liệu demo

```powershell
$g = "http://127.0.0.1:8090"
# Rider: đăng ký công khai
Invoke-RestMethod -Method Post "$g/auth/register" -ContentType 'application/json' `
  -Body '{"accountIdentifier":"rider-demo@toi.local","password":"RiderDemo123!","displayName":"Rider Demo","role":"Rider"}'
# Driver: đăng ký rồi duyệt bằng admin key
Invoke-RestMethod -Method Post "$g/auth/register" -ContentType 'application/json' `
  -Body '{"accountIdentifier":"driver-demo@toi.local","password":"DriverDemo123!","displayName":"Driver Demo","role":"Driver"}'
Invoke-RestMethod -Method Post "$g/auth/accounts/driver-demo%40toi.local/approve" `
  -Headers @{ 'X-Identity-Admin-Key' = '<IDENTITY_ADMIN_KEY trong .env>' }
```

Driver còn cần một row trong `driver_db` có `driver_id` đúng subject JWT (email đầy đủ):

```powershell
pwsh -NoProfile -File scripts/demo/seed-demo.ps1 -DriverId 'driver-demo@toi.local' -WhatIf
pwsh -NoProfile -File scripts/demo/seed-demo.ps1 -DriverId 'driver-demo@toi.local'
pwsh -NoProfile -File scripts/demo/seed-driver-profile.ps1 -DriverId 'driver-demo@toi.local' `
  -DisplayName "<tên>" -VehicleModel "<xe>" -VehicleColor "<màu>" -VehiclePlate "<biển số>"
pwsh -NoProfile -File scripts/demo/reset-demo.ps1 -DriverId 'driver-demo@toi.local' -WhatIf
pwsh -NoProfile -File scripts/demo/reset-demo.ps1 -DriverId 'driver-demo@toi.local' -Force
```

- `seed-demo.ps1` idempotent, từ chối khi Driver đang `RESERVED`/`ON_TRIP`.
- `reset-demo.ps1` chỉ đụng tới subject demo; không đổi schema, không xoá chuyến đã kết thúc.
- Các script gọi Docker qua WSL; truyền `-WslDistro ""` và `-PostgresContainer <id>`
  để dùng Docker CLI trên host.

### 3.6 Notification và FCM (tuỳ chọn)

`compose.notification.yaml` bật API đăng ký thiết bị và gửi FCM. Overlay cần
`AUTH_ISSUER`, `AUTH_AUDIENCE`, `AUTH_SIGNING_KEY` (đặt bằng giá trị
`INTEGRATION_AUTH_*`), `FCM_PROJECT_ID` và `FCM_SECRET_DIRECTORY` (thư mục ngoài
repo chứa service-account JSON, mount read-only); publish loopback 8086. Không có
overlay này thì Notification vẫn chạy nhưng API đăng ký bị tắt, app chỉ dựa vào
polling/SSE. Kiểm tra end-to-end:

```powershell
pwsh -NoProfile -File scripts/demo/fcm-backend-smoke.ps1 -WhatIf
pwsh -NoProfile -File scripts/demo/fcm-backend-smoke.ps1 -GatewayBaseUrl http://127.0.0.1:8090 `
  -DeviceToken $env:FCM_DEVICE_TOKEN -RequireDelivery
```

Chỉ coi là giao thành công khi job đạt `Delivered` với token của thiết bị thật.

## 4. Kiểm thử

### 4.1 Unit/integration test

```bash
cd android && ./gradlew :domain:test test lint            # JVM test + lint
cd android && ./gradlew :app:connectedDebugAndroidTest :presentation:connectedDebugAndroidTest   # cần thiết bị
cd backend && dotnet test -c Release
```

CI (`.github/workflows/`): `android.yml` chạy test, lint, build debug và build
release R8 với URL sentinel `https://ci.invalid/`; `backend.yml` build/test hai
lượt, kiểm tra cô lập service và quét secret (`scripts/security/scan-secrets.sh`);
`platform.yml` kiểm tra compose và smoke stack với profile `obs`.

### 4.2 API E2E

```powershell
python -m py_compile scripts/e2e/toi_pilot_e2e.py
python scripts/e2e/toi_pilot_e2e.py
pwsh -NoProfile -File scripts/demo/toi-api-e2e.ps1 -DryRun
pwsh -NoProfile -File scripts/demo/toi-api-e2e.ps1 -GatewayBaseUrl http://127.0.0.1:8090
```

- `toi_pilot_e2e.py` chỉ dùng HTTP: login/refresh/logout, duyệt Driver, quote +
  promo, đặt chuyến → offer → nhận → đến → PIN → bắt đầu, chat, hoàn thành →
  hoá đơn → thu nhập → membership, các ca âm, dọn dẹp. Biến môi trường ở
  [scripts/e2e/README.md](../scripts/e2e/README.md).
- `toi-api-e2e.ps1` chạy luồng chuẩn trên stack local, tự mint token từ `.env`.
- Payment: `python scripts/test/payment-smoke.py` (kill/restart Payment giữa các
  thao tác) và `python scripts/test/payment-messaging-smoke.py` (RabbitMQ →
  Payment → PostgreSQL) chỉ chạy trên Compose project dùng một lần.

### 4.3 Driver bot

`scripts/demo/driver_bot.py` đóng vai tài xế qua API thật khi chỉ có một máy (xem
[README-driver-bot.md](../scripts/demo/README-driver-bot.md)):

```powershell
$env:DEMO_BASE_URL = 'http://127.0.0.1:8090'
$env:DEMO_DRIVER_IDENTIFIER = 'driver-demo@toi.local'
$env:DEMO_DRIVER_PASSWORD = '<mật khẩu driver>'
$env:DEMO_RIDER_IDENTIFIER = 'rider-demo@toi.local'
$env:DEMO_RIDER_PASSWORD = '<mật khẩu rider>'
python scripts/demo/driver_bot.py --dry-run
python scripts/demo/driver_bot.py            # thêm --rescue cho luồng Ride Rescue
```

Không chạy bot và app tài xế cùng một tài khoản: mỗi lần bot khôi phục phiên sẽ
vô hiệu phiên cũ.

## 5. Build APK

| Biến thể | Package | Endpoint | Ký |
|---|---|---|---|
| `debug` | `dev.ridehailing.mobile` | `-PgatewayBaseUrl`/`-PidentityBaseUrl`, mặc định `http://10.0.2.2:8080/` và `:8081/` | debug key |
| `qaRelease` | `dev.ridehailing.mobile.qa`, version `1.3.6-qa-local` | `-PqaGatewayBaseUrl`/`-PqaIdentityBaseUrl` | `-PqaStoreFile/-PqaStorePassword/-PqaKeyAlias/-PqaKeyPassword`, hoặc ký tay |
| `release` | `dev.ridehailing.mobile`, version `1.3.6` (code 7) | `-PgatewayBaseUrl`/`-PidentityBaseUrl` bắt buộc | `android/keystore.properties` |

`qaRelease` và `release` đều bật R8. Task kiểm tra endpoint chạy trước khi
build: `release` chỉ nhận URL HTTPS production (từ chối loopback, emulator, quick
tunnel, placeholder); `qaRelease` chấp nhận host local nhưng vẫn cần HTTPS, trừ
khi thêm `-PqaAllowLoopbackCleartext=true` (cho phép `http://127.0.0.1` qua `adb reverse`).

### 5.1 qaRelease cho demo

```powershell
cd android
.\gradlew.bat :app:assembleQaRelease `
  -PqaGatewayBaseUrl=http://127.0.0.1:8090/ `
  -PqaIdentityBaseUrl=http://127.0.0.1:8090/ `
  -PqaAllowLoopbackCleartext=true
```

Không truyền khoá ký thì output là `app-qaRelease-unsigned.apk`; ký tay:

```powershell
$bt = "$env:ANDROID_HOME\build-tools\37.0.0"
& "$bt\zipalign.exe" -f -p 4 app-qaRelease-unsigned.apk app-qaRelease-aligned.apk
& "$bt\apksigner.bat" sign --ks <keystore.jks> --ks-key-alias <alias> `
  --out TOI-demo.apk app-qaRelease-aligned.apk     # apksigner hỏi mật khẩu
& "$bt\apksigner.bat" verify --print-certs TOI-demo.apk
```

Khi dùng tunnel, thay URL bằng `https://<tunnel-host>/` và bỏ
`-PqaAllowLoopbackCleartext`. URL được nhúng vào APK: đổi tunnel phải build lại.

### 5.2 Release

Tạo keystore PKCS12 **ngoài repo**:

```powershell
keytool -genkeypair -keystore <keystore.jks> -storetype PKCS12 -alias toi-release `
  -keyalg RSA -keysize 4096 -validity 10000
Copy-Item android\keystore.properties.example android\keystore.properties
```

Điền `storeFile` (dùng dấu `/`), `storePassword`, `keyAlias`, `keyPassword`.
`keystore.properties`, `*.jks`, `*.keystore` đã nằm trong `.gitignore`. Mất khoá
là không cập nhật được bản đã cài; giữ ít nhất hai bản sao mã hoá.

```powershell
.\gradlew.bat :app:assembleRelease -PgatewayBaseUrl=https://<domain>/ -PidentityBaseUrl=https://<domain>/
& "$env:ANDROID_HOME\build-tools\37.0.0\apksigner.bat" verify --print-certs `
  app\build\outputs\apk\release\app-release.apk
```

### 5.3 Checklist phát hành

- [ ] `versionCode` tăng, `versionName` khớp release notes; ghi SHA-256 APK.
- [ ] `apksigner verify` đạt; endpoint trỏ đúng môi trường.
- [ ] Manifest chỉ có `INTERNET`, vị trí fine/coarse, foreground service location,
      notifications; release không có cleartext.
- [ ] Cài mới và cài đè trên Android 15/16; phiên sống qua kill/relaunch.
- [ ] `git status` không có secret (mục 8).

## 6. Production một host

### 6.1 Tổng quan

`deploy/prod/compose.yaml` (project `toi-prod`) gồm 12 service: PostgreSQL,
Redis, RabbitMQ, Gateway, Trip, Driver, Matching, Payment, Identity,
Notification, Valhalla, Caddy. Chỉ Caddy publish 80/443; network `app`/`data` là
`internal`; Caddy kết thúc TLS nội bộ 8443–8450 bằng CA riêng
(`SSL_CERT_FILE=/run/toi/trust/ca-bundle.crt`). Chạy một host, không HA/SLA.
Danh sách file và cổng ở [deploy/prod/README.md](../deploy/prod/README.md).

Nền tảng: Oracle Cloud Always Free (Ampere A1 2 OCPU/12 GB, Ubuntu 24.04, boot
100 GB, mở 80/443, SSH 22 giới hạn IP) với DuckDNS + Let's Encrypt; hoặc PC tại
nhà sau Cloudflare Tunnel (không mở cổng vào).

### 6.2 Cài đặt

```bash
cd <repo>
sudo TOI_DOMAIN=<domain> ACME_EMAIL=<email> DUCKDNS_TOKEN=<duckdns-token> \
  bash scripts/deploy/install-oracle-free.sh
curl -fsS https://<domain>/health/ready
sudo bash scripts/deploy/healthcheck.sh
```

Installer idempotent: cài Docker/Compose, swap 4 GB, tạo
`/opt/toi/{certs,pki,valhalla,backups,secrets}`, sinh `.env.prod` (0600) với secret
mới và service token 90 ngày, tạo CA + cert nội bộ, tải OSM Việt Nam và build tile
Valhalla (~1,1 GB), build image, bật systemd `toi-prod`, cài cron backup 03:15 và
healthcheck mỗi 5 phút.

Cài tay: copy `deploy/prod/.env.prod.example` → `.env.prod`, điền mọi giá trị
`CHANGE_ME`, tạo TLS nội bộ, mint token, rồi:

```bash
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml config --quiet
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml build
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml up -d --wait
```

| Nhóm | Biến chính |
|---|---|
| Edge | `TOI_DOMAIN`, `ACME_EMAIL`, `TOI_HTTP_BIND`, `TOI_HTTP_PORT`, `TOI_HTTPS_PORT`, `TOI_IMAGE_TAG` |
| Đường dẫn | `TOI_TLS_DIR`, `VALHALLA_DATA_DIR`, `BACKUP_DIR` |
| PostgreSQL / RabbitMQ | `POSTGRES_SUPERUSER_PASSWORD`, `*_DB_PASSWORD`, `RABBITMQ_USER`, `RABBITMQ_PASSWORD` |
| Identity | `IDENTITY_AUTH_ISSUER` (= `https://<domain>`), `IDENTITY_AUTH_AUDIENCE`, `IDENTITY_AUTH_SIGNING_KEY`, `IDENTITY_ADMIN_KEY`, `IDENTITY_MFA_ENCRYPTION_KEY` |
| Service token | `TRIP_SERVICE_TOKEN`, `DRIVER_SERVICE_TOKEN`, `MATCHING_SERVICE_TOKEN` |
| Tinh chỉnh | `DRIVER_OFFER_TTL_SECONDS` (mặc định 120, cùng giá trị cho Trip/Driver), `MATCHING_RADIUS_METERS` |
| FCM | `FCM_PROJECT_ID`, `FCM_SECRET_DIRECTORY`, `FCM_SERVICE_ACCOUNT_FILE`, `NOTIFICATION_MESSAGING_ENABLED` |

### 6.3 Schema Payment/Notification

Trip, Driver, Matching, Identity migrate khi khởi động. Payment và Notification
chỉ tự tạo schema ở Development/Testing, nên Production phải áp một lần:

```bash
P="docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml"
$P exec -T postgres psql -U payment_app -d payment_db -v ON_ERROR_STOP=1 \
  < backend/src/Services/Payment/Persistence/payment-schema.sql
$P exec -T postgres psql -U notification_app -d notification_db -v ON_ERROR_STOP=1 \
  < backend/src/Workers/Notification/notification-schema.sql
```

Nếu gặp `permission denied for schema public`, cấp
`GRANT CREATE ON SCHEMA public TO payment_app;` (tương tự `notification_app`)
bằng superuser rồi chạy lại.

### 6.4 Tài khoản đầu tiên

```bash
curl -fsS -X POST https://<domain>/auth/accounts \
  -H "X-Identity-Admin-Key: <IDENTITY_ADMIN_KEY>" -H 'Content-Type: application/json' \
  -d '{"accountIdentifier":"driver@example.com","password":"<12+ ký tự>","role":"Driver","displayName":"Driver"}'
```

Rider tự đăng ký qua `/auth/register`; Driver tự đăng ký thì duyệt bằng
`POST /auth/accounts/<identifier-url-encoded>/approve`.

### 6.5 FCM

```bash
sudo install -d -m 0700 /opt/toi/secrets/fcm
sudo install -m 0600 <service-account.json> /opt/toi/secrets/fcm/service-account.json
# .env.prod: FCM_PROJECT_ID, FCM_SECRET_DIRECTORY=/opt/toi/secrets/fcm,
#            FCM_SERVICE_ACCOUNT_FILE=/run/secrets/fcm/service-account.json,
#            NOTIFICATION_MESSAGING_ENABLED=true
sudo systemctl restart toi-prod
```

Không có credential thì đặt `NOTIFICATION_MESSAGING_ENABLED=false` để Notification
vẫn khởi động.

### 6.6 DNS, TLS và tunnel

- Installer cài cron cập nhật DuckDNS mỗi 5 phút. Caddy tự xin Let's Encrypt; giữ
  80 (redirect/HTTP-01) và 443. Kiểm tra cấu hình:
  `caddy validate --config deploy/prod/Caddyfile --adapter caddyfile`.
- Caddyfile có HSTS, CSP deny-by-default, `X-Frame-Options`, giới hạn body 2 MB,
  flush ngay cho SSE.
- PC/CGNAT: đặt `TOI_HTTP_BIND=127.0.0.1`, dùng khối HTTP-only cuối Caddyfile rồi
  chạy named tunnel:
  ```bash
  cloudflared tunnel login
  cloudflared tunnel create toi
  cloudflared tunnel route dns toi <domain>
  cloudflared tunnel run --url http://localhost:80 toi
  ```
  Quick tunnel (`cloudflared tunnel --url …`) đổi URL mỗi lần chạy và bị giới hạn
  tần suất; chỉ dùng để thử.

### 6.7 Backup, restore, healthcheck

```bash
sudo bash scripts/deploy/backup.sh
sudo bash scripts/deploy/restore.sh --backup /opt/toi/backups/daily/toi-<UTC>.tar.gz   # drill
sudo bash scripts/deploy/restore.sh --backup /opt/toi/backups/daily/toi-<UTC>.tar.gz \
  --in-place --confirm-production [--with-caddy]
sudo bash scripts/deploy/healthcheck.sh [--quiet]
```

- Backup gồm dump 6 DB, globals PostgreSQL, Caddy state, RabbitMQ definitions,
  compose/Caddyfile/`.env.prod` và manifest SHA256; giữ 14 bản ngày + 8 bản tuần.
  Archive chứa PII và secret: offsite phải mã hoá (`BACKUP_GPG_RECIPIENT`).
- Restore mặc định là drill trong container dùng một lần; in-place dừng app, tạo
  lại 6 DB, restore rồi khởi động.
- Healthcheck kiểm container, PostgreSQL/Redis/RabbitMQ, `/health/ready` các
  service, HTTPS public, hạn cert, đĩa, tuổi backup; exit 0 khi không có lỗi cứng.

### 6.8 Cập nhật, rollback, rotation

```bash
sudo bash scripts/deploy/backup.sh
# đổi TOI_IMAGE_TAG trong .env.prod
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml build
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml up -d --no-build --wait
# rollback: TOI_IMAGE_TAG=<tag-cũ> ... up -d --no-build --wait
sudo bash scripts/deploy/mint-service-tokens.sh --days 90 --write
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml \
  up -d --no-deps --force-recreate trip driver matching
```

Migration chỉ đi tới; rollback binary cũ trên schema mới không được bảo đảm, nên
luôn backup trước khi cập nhật. Đổi `IDENTITY_AUTH_SIGNING_KEY` làm mất hiệu lực
mọi access/refresh/service token: làm trong khung bảo trì và recreate toàn bộ service.

## 7. Xử lý sự cố

| Triệu chứng | Nguyên nhân | Xử lý |
|---|---|---|
| `bind: address already in use` | Project khác giữ cổng | Dừng project kia hoặc đổi `*_PORT`; không đổi project name |
| Trip không khởi động, log "Payment:Sandbox:Enabled requires Payment:Sandbox:Secret" | Thiếu `PAYMENT_SANDBOX_SECRET` | Thêm vào `.env`, `up -d trip` |
| Matching log 401, không có offer | Service token hết hạn | Mint lại (mục 3.2), recreate `trip driver matching` |
| App báo "Chưa tải được quyền tài xế" | Thiếu row trong `driver_db` | `seed-demo.ps1 -DriverId '<email>'`, mở lại app |
| Driver online nhưng không nhận offer | Vị trí quá 60 s, ngoài bán kính, hoặc Redis mất GEO | Kiểm tra GPS; chờ job tự sửa projection (≤ 60 s) hoặc tắt/bật nhận chuyến |
| `DRIVER_SESSION_INVALID` | Phiên Driver đã bị xoay (bot/app khác cùng tài khoản) | Chỉ một client mỗi tài khoản; đăng nhập lại |
| App không vẽ được route, Gateway trả `503 ROUTING_UNAVAILABLE` / `ROUTING_NOT_CONFIGURED`; Production quote trả `503 ROUTE_UNAVAILABLE` | Valhalla không chạy hoặc sai URL (stack integration chạy Trip ở Development nên quote tạm dùng khoảng cách đường chim bay) | `start-valhalla.ps1 -Status`; kiểm tra `VALHALLA_BASE_URL` |
| Tunnel trả 502 | Docker/WSL đã dừng | Chạy lại `start-demo.ps1` (script giữ phiên WSL) |
| Caddy lỗi `server-chain.crt` | Thiếu TLS nội bộ | Chạy installer hoặc tạo `${TOI_TLS_DIR}/caddy/*` và `trust/ca-bundle.crt` |
| Payment `/health/ready` 503 ở Production | Chưa áp schema | Mục 6.3 |
| Identity 404 toàn bộ `/auth` | Chưa bật Identity production hoặc thiếu biến | Kiểm tra `IDENTITY_*` |
| Let's Encrypt lỗi | DNS sai, 80/443 bị chặn, rate limit | Kiểm tra DNS/Security List; xem log Caddy |

Kiểm tra Redis GEO: `docker exec <redis> redis-cli TYPE driver:candidates` phải là
`zset` và chứa tài xế đang online. Không xoá volume `pgdata` để "sửa lỗi"; dùng
restore drill trước.

## 8. Bảo mật vận hành

- `.gitignore` loại `.env`, `.env.*` (trừ example), `*.jks`, `*.keystore`,
  `keystore.properties`, `google-services.json`, `service-account*.json`, `*.pem`,
  `*.key`, `*.p12`, `*.pfx`. Trước khi commit chạy
  `bash scripts/security/scan-secrets.sh` và kiểm tra `git status`.
- Lộ secret thì rotate ngay (mật khẩu DB, signing key, service token, FCM key);
  xoá file khỏi commit là không đủ.
- Mỗi service một role DB, không dùng superuser. Chỉ Caddy publish cổng; không
  publish PostgreSQL/Redis/RabbitMQ/Valhalla để debug.
- Không log token, mật khẩu, PIN, FCM token; che PII (email, số điện thoại, toạ độ)
  khi chia sẻ log.
- Rotate: service token Trip/Driver/Matching mỗi 90 ngày (mint lại, recreate 3
  service); `IDENTITY_AUTH_SIGNING_KEY`, admin key, MFA key, mật khẩu DB/RabbitMQ
  và FCM service account khi nghi lộ; khoá ký APK không rotate tuỳ tiện.
