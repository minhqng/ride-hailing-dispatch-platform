# 08 - Vận hành, kiểm thử và phát hành

> **Vị trí:** lớp thi hành sau `05D`. Hợp đồng `00`–`05D` vẫn sở hữu ngữ nghĩa
> nghiệp vụ; tài liệu này chỉ chứa môi trường, lệnh, tiêu chí kiểm tra và quy tắc
> vận hành. Xung đột phải ghi `DECISION-LOG.md`, không tự hòa giải.
>
> **Trạng thái bằng chứng (2026-11-27):** bundle `deploy/prod/**` đã được kiểm
> tra cấu hình bằng `docker compose config --quiet` và `caddy validate`; chưa có
> biên bản first boot production trong worktree này. E2E hai thiết bị thật vẫn là
> `NOT_PROVEN` theo `README.md`. §2 và §5 là runbook, không phải tuyên bố PASS.
>
> **Placeholder:** `<repo>`, `<domain>`, `<tunnel-host>`, `<gateway-port>`,
> `<abs-path-outside-repo>`, `<STORE_PASSWORD>`, `<duckdns-token>`,
> `<project-id>`. Không dán giá trị thật vào tài liệu, ticket, chat hoặc log.

---

## 1. Ba môi trường

| Tiêu chí | Local integration | Demo tunnel | Zero-cost production |
| --- | --- | --- | --- |
| Compose project | `ride-hailing-mobile-integration` | cùng project local | `toi-prod` |
| Compose file | `compose.yaml` + `compose.integration.yaml` (thêm `compose.demo.yaml` nếu dùng Identity demo) | như local | `deploy/prod/compose.yaml` |
| Edge | loopback `127.0.0.1` | Cloudflare Tunnel | Caddy 80/443 + Let's Encrypt |
| Danh tính | Dev JWT mint tay / Identity demo | Dev JWT / Identity demo | Identity production `/auth/*` |
| Mục đích | phát triển, E2E API | demo máy thật, không adb | pilot một host |
| Không dùng cho | production | release dài hạn | HA/SLA/thương mại |

### 1.1 Local integration

Port loopback: Gateway `8080` (`GATEWAY_PORT`), Identity `8081`, Driver `8082`,
Trip `8083`, Matching `8084`, Payment `8085`; PostgreSQL/Redis/RabbitMQ
`5432`/`6379`/`5672` + `15672`. Notification `8086` chỉ khi bật
`compose.notification.yaml`; Gateway local không route `/notifications`.

```bash
cd <repo>
docker compose -p ride-hailing-mobile-integration \
  -f compose.yaml -f compose.integration.yaml \
  up -d --build postgres redis rabbitmq trip payment driver matching gateway
```

Thêm Identity demo (chỉ Development):

```bash
docker compose -p ride-hailing-mobile-integration \
  -f compose.yaml -f compose.integration.yaml -f compose.demo.yaml \
  up -d --build postgres redis rabbitmq identity gateway trip driver matching
```

Luôn truyền `-p ride-hailing-mobile-integration`; không đặt
`COMPOSE_PROJECT_NAME` cho profile này. Project local thường là
`ride-hailing-mobile`; hai project không dùng chung container/volume. Không mở
5432/6379/5672/15672/8002 ra Internet.

### 1.2 Demo tunnel

Local stack chạy sau tunnel; tunnel chỉ chuyển tiếp HTTP tới Gateway.

```powershell
cloudflared tunnel login
cloudflared tunnel create toi-demo
cloudflared tunnel route dns toi-demo <tunnel-host>
cloudflared tunnel run --url http://127.0.0.1:<gateway-port> toi-demo
curl.exe -fsS https://<tunnel-host>/health/live
```

Quick Tunnel (`cloudflared tunnel --url http://127.0.0.1:<gateway-port>`) chỉ để
smoke: URL đổi mỗi lần chạy, không phù hợp APK phát hành ổn định. Named tunnel
cần domain do Cloudflare quản lý (gói free đủ). Tunnel là outbound; không cần mở
80/443 trên máy local.

Build APK trỏ tunnel:

```powershell
cd android
.\gradlew.bat :app:assembleRelease `
  -PgatewayBaseUrl=https://<tunnel-host>/ `
  -PidentityBaseUrl=https://<tunnel-host>/
```

`/health/live` 200 chỉ chứng minh edge sống; phải chạy §4 trước khi coi là đạt.

### 1.3 Zero-cost production

`toi-prod` gồm 12 service: PostgreSQL 18.6, Redis 8.10.2, RabbitMQ 4.3.6,
Gateway, Trip, Driver, Matching, Payment, Identity, Notification, Valhalla,
Caddy 2.10.2.

- Compute: Oracle Always Free Ampere A1 **2 OCPU / 12 GB**, hoặc PC tại nhà.
- Chỉ Caddy publish `80`/`443`; PostgreSQL/Redis/RabbitMQ/Valhalla/backend không
  có host port.
- `app`/`data` network `internal: true`; `edge` chỉ cho ACME và FCM egress.
- Caddy kết thúc TLS nội bộ `:8443`–`:8450`; cert nội bộ `SAN DNS:tls`; service
  tin CA qua `SSL_CERT_FILE=/run/toi/trust/ca-bundle.crt`.
- Pilot một host, không HA, không SLA. Không tuyên bố carrier-grade.

---

## 2. First boot

### 2.1 Điều kiện tiên quyết

Trên Oracle Cloud:

1. Tạo tài khoản Always Free; card thật để xác minh (hold tạm, không phải phí).
   Chọn home region gần Việt Nam (Singapore/Nhật); không đổi sau này.
2. Tạo VCN + public subnet.
3. Tạo `VM.Standard.A1.Flex`, **2 OCPU / 12 GB**, Ubuntu 24.04 (aarch64), boot
   **100 GB**, public IPv4, SSH key. "Out of host capacity" thì thử AD khác/chờ.
4. Security List: ingress TCP `80`/`443` từ `0.0.0.0/0`; SSH `22` chỉ từ IP bạn.
   Không mở 5432/6379/5672/15672/8002/8080–8089.
5. Trỏ DuckDNS `<domain>` về public IPv4; giữ token cập nhật.
6. Clone repo lên VM. Không chạy installer Oracle trên Windows/WSL dev.

PC fallback: Ubuntu/Debian + Docker Engine + Compose; domain trên Cloudflare cho
named tunnel; không mở port vào.

### 2.2 Compose và biến môi trường

```bash
cd <repo>
cp deploy/prod/.env.prod.example deploy/prod/.env.prod
chmod 600 deploy/prod/.env.prod

openssl rand -hex 32        # DB/RabbitMQ password
openssl rand -hex 48        # IDENTITY_AUTH_SIGNING_KEY (>= 32 byte)
openssl rand -hex 24        # IDENTITY_ADMIN_KEY (>= 16 ký tự)
openssl rand -base64 32     # IDENTITY_MFA_ENCRYPTION_KEY (đúng 32 byte)
```

| Nhóm | Biến chính | Ghi chú |
| --- | --- | --- |
| Edge | `TOI_DOMAIN`, `ACME_EMAIL`, `TOI_HTTP_BIND`, `TOI_HTTP_PORT`, `TOI_HTTPS_PORT`, `TOI_IMAGE_TAG` | VM: bind `0.0.0.0`; tunnel: `127.0.0.1` |
| TLS/Valhalla | `TOI_TLS_DIR`, `VALHALLA_DATA_DIR` | thư mục ngoài repo |
| PostgreSQL | `POSTGRES_SUPERUSER_PASSWORD`, `*_DB_PASSWORD`, `POSTGRES_DB_*` | 6 database/role riêng |
| RabbitMQ | `RABBITMQ_USER`, `RABBITMQ_PASSWORD` | management UI không publish |
| Identity | `IDENTITY_AUTH_ISSUER`, `IDENTITY_AUTH_AUDIENCE`, `IDENTITY_AUTH_SIGNING_KEY`, `IDENTITY_ADMIN_KEY`, `IDENTITY_MFA_ENCRYPTION_KEY` | issuer = `https://<domain>`, khớp APK |
| Service token | `TRIP_SERVICE_TOKEN`, `DRIVER_SERVICE_TOKEN`, `MATCHING_SERVICE_TOKEN` | HS256, xem §2.4 |
| Tuning | `DRIVER_OFFER_TTL_SECONDS`, `MATCHING_RADIUS_METERS` | Trip/Driver cùng TTL 1–300 s |
| FCM | `FCM_PROJECT_ID`, `FCM_SECRET_DIRECTORY`, `FCM_SERVICE_ACCOUNT_FILE`, `NOTIFICATION_MESSAGING_ENABLED` | không credential thì `false` |
| Backup | `BACKUP_DIR`, `BACKUP_RETENTION_DAYS`, `BACKUP_WEEKLY_KEEP` | 14 ngày/8 tuần |

```bash
docker compose --env-file deploy/prod/.env.prod \
  -f deploy/prod/compose.yaml config --quiet
```

Stack từ chối khởi động nếu thiếu TLS nội bộ:

```text
${TOI_TLS_DIR}/caddy/server-chain.crt
${TOI_TLS_DIR}/caddy/server.key
${TOI_TLS_DIR}/trust/ca-bundle.crt
```

### 2.3 Migration và schema

Production compose bật migration on-startup cho Trip, Driver, Matching
(`DatabaseMigrate__OnStartup=true`) và Identity
(`Identity__Database__MigrateOnStartup=true`). Thứ tự: PostgreSQL healthy →
migration → worker/consumer → Gateway ready. Migration **forward-only trong thực
tế**; rollback binary cũ trên schema mới không được bảo đảm. Trước update phải
backup (§5.6).

**Cổng chặn first boot:** `PaymentDatabaseInitializer` và
`NotificationDatabaseInitializer` chỉ chạy ở `Development`/`Testing`. Ở
`Production`, áp schema thủ công trước chuyến đầu; nếu không, Payment
`/health/ready` trả `503` (thiếu `payment_operations`) và `healthcheck.sh` fail.

```bash
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml \
  exec -T postgres psql -U payment_app -d payment_db -v ON_ERROR_STOP=1 \
  < backend/src/Services/Payment/Persistence/payment-schema.sql

docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml \
  exec -T postgres psql -U notification_app -d notification_db -v ON_ERROR_STOP=1 \
  < backend/src/Workers/Notification/notification-schema.sql
```

Xác nhận (kết quả phải khác rỗng, không phải `NULL`):

```bash
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml \
  exec -T postgres psql -U payment_app -d payment_db -tAc \
  "SELECT to_regclass('public.payment_operations');"
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml \
  exec -T postgres psql -U notification_app -d notification_db -tAc \
  "SELECT to_regclass('public.device_registrations');"
```

Nếu `permission denied for schema public`, cấp một lần bằng superuser:
`GRANT CREATE ON SCHEMA public TO payment_app;` (tương tự `notification_app`),
rồi chạy lại. Không cấp superuser cho app.

### 2.4 Service token: 24 giờ và 90 ngày

| Token | Nơi mint | Mặc định | Dùng cho |
| --- | --- | --- | --- |
| Service JWT production | `scripts/deploy/mint-service-tokens.sh` | **90 ngày** (`--days 90`) | `toi-prod`, đọc lúc startup |
| Service JWT demo 24 h | cùng script, `--days 1` | **24 giờ** | demo/siết ngắn hạn |
| Service JWT local | `scripts/local-integration/mint-token.py` | **15 phút** | local; tối đa 7 ngày |
| Local demo 24 h | cùng script, `--minutes 1440` | **24 giờ** | ngày diễn ra |
| Access token | Identity production | **15 phút** | API mobile |
| Refresh token | Identity production | **30 ngày** | refresh flow |

Không có refresh endpoint cho service token; token được đọc lúc startup. Sau khi
mint/rotate phải recreate đúng ba service:

```bash
# Bản 90 ngày (mặc định)
sudo bash scripts/deploy/mint-service-tokens.sh --days 90 --write
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml \
  up -d --no-deps --force-recreate trip driver matching

# Bản 24 giờ (nếu chọn): mint rồi recreate lại
sudo bash scripts/deploy/mint-service-tokens.sh --days 1 --write
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml \
  up -d --no-deps --force-recreate trip driver matching
```

`--days` chỉ nhận 1–365. `IDENTITY_AUTH_SIGNING_KEY` là khóa HS256 dùng chung
cho Identity, Gateway, Trip, Driver, Matching, Notification; rotate khóa này vô
hiệu hóa **mọi** access/refresh/service token. Làm trong maintenance window rồi
recreate toàn bộ service. Script từ chối khóa còn dấu hiệu placeholder.

### 2.5 Trình tự first boot

```bash
cd <repo>
sudo TOI_DOMAIN=<domain> \
     ACME_EMAIL=<ops-email> \
     DUCKDNS_TOKEN=<duckdns-token> \
     bash scripts/deploy/install-oracle-free.sh

curl -fsS https://<domain>/health/ready
sudo bash scripts/deploy/healthcheck.sh
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml ps
```

Installer (idempotent) cài Docker/Compose, swap 4 GB, tạo `/opt/toi/{certs,pki,
valhalla,backups,secrets}`, sinh `.env.prod` mode 0600, tạo CA + cert nội bộ, tải
OSM Việt Nam và build tile Valhalla (~1,1 GB), build 7 image .NET tuần tự, bật
systemd `toi-prod`, cài cron backup 03:15 và health mỗi 5 phút.

`healthcheck.sh` kiểm tra container/Docker health, PostgreSQL `pg_isready` +
`SELECT 1`, Redis `PONG`, RabbitMQ diagnostics, `/health/ready` của
gateway/trip/driver/matching/payment/identity, `/health/live` của notification,
TCP 8002 của Valhalla, public HTTPS, hạn cert, đĩa, tuổi backup. Exit `0` chỉ khi
không có hard failure.

Tạo tài khoản đầu tiên:

```bash
curl -fsS -X POST https://<domain>/auth/register \
  -H 'Content-Type: application/json' \
  -d '{"accountIdentifier":"rider@example.com","password":"<12+ chars>","role":"Rider","displayName":"Pilot Rider"}'

curl -fsS -X POST https://<domain>/auth/accounts \
  -H "X-Identity-Admin-Key: <IDENTITY_ADMIN_KEY>" \
  -H 'Content-Type: application/json' \
  -d '{"accountIdentifier":"driver@example.com","password":"<12+ chars>","role":"Driver","displayName":"Pilot Driver"}'

curl -fsS -X POST https://<domain>/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"accountIdentifier":"rider@example.com","password":"<password>"}'
```

Driver tự đăng ký thì duyệt bằng
`POST /auth/accounts/<url-encoded-identifier>/approve` + `X-Identity-Admin-Key`.
Access token 15 phút, refresh 30 ngày. Không dán token vào ticket/log/screenshot.
APK release phải dùng `https://<domain>/`, không dùng loopback.

FCM (tùy chọn):

```bash
sudo install -d -m 0700 /opt/toi/secrets/fcm
sudo install -m 0600 <service-account.json> /opt/toi/secrets/fcm/service-account.json
# .env.prod:
#   FCM_PROJECT_ID=<project-id>
#   FCM_SECRET_DIRECTORY=/opt/toi/secrets/fcm
#   FCM_SERVICE_ACCOUNT_FILE=/run/secrets/fcm/service-account.json
#   NOTIFICATION_MESSAGING_ENABLED=true
sudo systemctl restart toi-prod
```

Không có credential thì installer đặt `NOTIFICATION_MESSAGING_ENABLED=false` để
Notification vẫn boot. Service-account JSON là bí mật; không commit/copy vào
worktree.

---

## 3. Release build

### 3.1 Keystore ngoài repo

Tạo PKCS12 **ngoài repository**, ví dụ `%TEMP%`. Dùng mật khẩu thật từ password
manager.

```powershell
keytool -genkeypair `
  -keystore "$env:TEMP\toi-release.keystore" `
  -storetype PKCS12 -alias toi-release `
  -keyalg RSA -keysize 4096 -validity 10000 `
  -storepass "<STORE_PASSWORD>" -keypass "<STORE_PASSWORD>" `
  -dname "CN=TOI Sideload Pilot, OU=Engineering, O=TOI, L=Ho Chi Minh City, ST=Ho Chi Minh, C=VN"
```

`.gitignore` đã loại `*.jks`, `*.keystore`, `keystore.properties`. Mất khóa =
không thể cập nhật tại chỗ cho máy đã cài; giữ ít nhất hai bản mã hóa
(password manager + offline/offsite), để khóa và mật khẩu tách nhau.

### 3.2 `android/keystore.properties`

```powershell
Copy-Item android\keystore.properties.example android\keystore.properties
```

```properties
storeFile=<abs-path-outside-repo>/toi-release.keystore
storePassword=<STORE_PASSWORD>
keyAlias=toi-release
keyPassword=<STORE_PASSWORD>
```

Dùng **dấu `/`**; Java properties coi `\` là escape. `storeFile` có thể tuyệt
đối hoặc tương đối với `android/`. Thiếu file/khóa thì Gradle cảnh báo và tạo
APK **unsigned** (debug vẫn chạy). File này bị gitignore.

### 3.3 Build, verify, cài

```powershell
$env:ANDROID_HOME = "<ANDROID_SDK>"
cd android
.\gradlew.bat :app:assembleRelease `
  -PgatewayBaseUrl=https://<domain>/ `
  -PidentityBaseUrl=https://<domain>/
```

Tunnel demo thay `<domain>` bằng `<tunnel-host>`. Nếu có người dùng thật, override
mật khẩu demo: `-PidentityDemoPassword=<local-only-value>`.

Thông tin hiện tại: application ID `dev.ridehailing.mobile`, version `1.1.0`
(`versionCode 2`), `minSdk 26`, `targetSdk 36`, `compileSdk 37`. Output:
`android/app/build/outputs/apk/release/app-release.apk`. R8/minify và resource
shrinking **đang tắt có chủ đích** cho pilot: APK ~55 MiB, code không obfuscate.
Đây là rủi ro đã biết; bật lại và test trước khi nộp Play.

```powershell
& "$env:ANDROID_HOME\build-tools\37.0.0\apksigner.bat" verify `
  --print-certs --verbose android\app\build\outputs\apk\release\app-release.apk
Get-Content android\app\build\outputs\apk\release\output-metadata.json
adb install -r android\app\build\outputs\apk\release\app-release.apk
```

Kết quả tốt bắt đầu bằng `Verifies`, có `v2 scheme: true`, in DN chứng chỉ. Ghi
SHA-256 chứng chỉ (công khai) vào release notes. Chỉ phát hành APK **release**.

Phân phối:

- Sideload: tester bật "install unknown apps" cho file manager/browser.
- Firebase App Distribution (free tier):
  ```powershell
  firebase appdistribution:distribute android\app\build\outputs\apk\release\app-release.apk `
    --app "<FIREBASE_APP_ID>" --groups "pilot-testers" `
    --release-notes "TOI pilot 1.1.0 (2)"
  ```
  `google-services.json` là file local, không commit.
- Google Play: không zero-cost; phí một lần **25 USD**, review, privacy policy,
  data safety, AAB, Play App Signing. Ngoài phạm vi pilot 0đ.

### 3.4 Checklist no-adb

- [ ] APK build bằng `-PgatewayBaseUrl`/`-PidentityBaseUrl` trỏ tunnel/domain
      thật, không phải `10.0.2.2`.
- [ ] `apksigner` verify OK; `versionCode`/`versionName` đúng release notes.
- [ ] APK không chứa `10.0.2.2`, `127.0.0.1`, `localhost`, demo identity, hay
      launcher `ToiDemoActivity`.
- [ ] Cài trên cả hai máy khi còn USB; chạy `adb reverse --remove-all`.
- [ ] Rút USB; `adb devices` không còn thiết bị trong lúc test.
- [ ] Tắt USB debugging/revoke authorizations; kill app, mở lại từ launcher.
- [ ] Một máy chuyển sang 4G/hotspot (không dùng LAN của PC), lặp login + booking.
- [ ] Public `/health/live` 200; access log thấy traffic tunnel, không localhost.
- [ ] Fresh install + upgrade trên **API 35 và API 36**.
- [ ] Session/pending state sống qua kill/relaunch; back không vào lại màn hình
      đã logout.

### 3.5 Checklist phát hành

- [ ] `versionCode` tăng mọi bản; `versionName` khớp release notes.
- [ ] URL backend và mật khẩu demo đã override nếu có người dùng thật.
- [ ] Manifest chỉ có quyền cần: `INTERNET`, fine/coarse location,
      foreground-service location, notifications, promoted notifications.
- [ ] Debug activity/probe không có trong release; cleartext HTTP không bật
      trong main manifest.
- [ ] Privacy policy, location disclosure, data-safety text sẵn sàng;
      `apksigner` verify; SHA-256 APK đã ghi.
- [ ] `git status` sạch secret; R8 vẫn deferred (rủi ro pilot) và có kế hoạch
      bật lại trước Play.

---

## 4. E2E

### 4.1 Cổng chặn

- [ ] APK đã build/verify §3; không loopback/demo launcher.
- [ ] Gateway route đúng `/auth/*`, `/quotes`, `/rides`, `/membership`,
      `/notifications`.
- [ ] Postgres/Trip/Identity/Gateway/Driver/Matching/Notification healthy.
- [ ] Migration pricing/membership/identity approval/chat đã áp.
- [ ] Driver seed `AVAILABLE`; không còn active trip/RESERVED/ON_TRIP cũ.
- [ ] Promo `TOI20` active cho tier/fare dùng trong test.
- [ ] Tunnel/domain ổn định; `/health/live` 200.

### 4.2 API E2E bằng Python

`scripts/e2e/toi_pilot_e2e.py` chỉ dùng HTTP, không start/stop container, không
sửa source, không cần thiết bị. Nó bao phủ login/session/refresh/logout,
approval Driver, go-online + location, quote promo, create ride → offer → accept
→ arrive, PIN → verify → payment ready → start, chat, complete → receipt →
earnings → membership, wrong-rider 404, terminal chat 409, cancel path, cleanup.

| Biến | Ý nghĩa |
| --- | --- |
| `E2E_BASE_URL` | Gateway origin, không path/query; local hoặc `https://<tunnel-host>` |
| `E2E_RIDER_IDENTIFIER` / `E2E_RIDER_PASSWORD` | tài khoản Rider |
| `E2E_DRIVER_IDENTIFIER` / `E2E_DRIVER_PASSWORD` | Driver đã duyệt |
| `E2E_ADMIN_KEY` | `X-Identity-Admin-Key` để approve/tạo wrong-rider |
| `E2E_DRIVER_TOKEN` | Driver JWT **có** `driver_session_epoch` + `driver_session_id`, khớp `GET /driver/state` |

```powershell
$env:E2E_BASE_URL = 'https://<tunnel-host>'
$env:E2E_RIDER_IDENTIFIER = 'rider@example.com'
$env:E2E_RIDER_PASSWORD = '<from secret store>'
$env:E2E_DRIVER_IDENTIFIER = 'driver@example.com'
$env:E2E_DRIVER_PASSWORD = '<from secret store>'
$env:E2E_ADMIN_KEY = '<from secret store>'
$env:E2E_DRIVER_TOKEN = '<current Driver JWT with session claims>'
python scripts/e2e/toi_pilot_e2e.py
```

Token login bằng mật khẩu từ Identity **không** chứa
`driver_session_epoch`/`driver_session_id`, trong khi accept/arrive/start/complete
yêu cầu hai claim này. Bỏ `E2E_DRIVER_TOKEN` thì script vẫn kiểm tra
login/session Driver rồi fail tại `driver.ride-token` trước khi tạo ride — đây là
hợp đồng backend, không phải lỗi script.

Tùy chọn: `E2E_PROMO_CODE` (`TOI20`), `E2E_INVALID_PROMO` (`NO_SUCH_PROMO`),
`E2E_SERVICE_TIER` (`MOTORBIKE`/`CAR`/`LARGE_CAR`), `E2E_PAYMENT_METHOD`
(`CASH`), `E2E_OFFER_TIMEOUT_SECONDS` (90), `E2E_DRIVER_SETTLE_SECONDS` (3).

Script re-run safe: đầu run hủy trip active trước start hoặc hoàn tất trip
`IN_PROGRESS` bằng Driver token; khi fail cố cleanup; cuối run chờ release,
`go-offline`, xác nhận `OFFLINE`, logout hai session. Không release được trong
`E2E_CLEANUP_TIMEOUT_SECONDS` thì exit non-zero kèm hint thao tác tay.

### 4.3 Driver bot

`scripts/demo/driver_bot.py` là Driver API thật, không tạo/fake trip. Bot login,
recover session epoch/id, go-online, poll `/driver-offers/current`, accept,
arrive, đọc PIN qua Rider API, verify, start, post location theo route, complete,
in receipt, restore OFFLINE.

```powershell
$env:DEMO_BASE_URL = 'https://<tunnel-host>'
$env:DEMO_DRIVER_IDENTIFIER = 'driver-demo'
$env:DEMO_DRIVER_PASSWORD = '<driver password>'
$env:DEMO_RIDER_IDENTIFIER = 'rider-demo'
$env:DEMO_RIDER_PASSWORD = '<rider password>'
python scripts/demo/driver_bot.py

# Rescue (hai Driver row/account riêng, backend replacement transport bật)
$env:DEMO_REPLACEMENT_DRIVER_IDENTIFIER = 'driver-rescue'
$env:DEMO_REPLACEMENT_DRIVER_PASSWORD = '<replacement password>'
python scripts/demo/driver_bot.py --rescue

python scripts/demo/driver_bot.py --dry-run
python -m py_compile scripts/demo/driver_bot.py
```

Exit code: `0` OK; `1` step/transport failure; `2` blocker; `3` không thấy offer;
`130` Ctrl+C. Bot cleanup: complete trip `IN_PROGRESS`, cancel trip trước start
bằng Rider, restore OFFLINE. Rescue bị từ chối thì **không** mutate trip, chỉ báo
mã. Rescue cần Trip `ReplacementTransport__Enabled=true` và Matching
`Matching__ReplacementAuthority__Enabled=true`; thiếu worker thì rescue report
được nhận nhưng round mới không mở. Mỗi run recover session sẽ tăng epoch và vô
hiệu token/session cũ; không chạy hai bot đồng thời cho cùng Driver.

### 4.4 Reset, seed, cleanup

```powershell
pwsh -NoProfile -File scripts/demo/reset-demo.ps1 -WhatIf
pwsh -NoProfile -File scripts/demo/reset-demo.ps1 -Force

pwsh -NoProfile -File scripts/demo/seed-demo.ps1 -WhatIf
pwsh -NoProfile -File scripts/demo/seed-demo.ps1

pwsh -NoProfile -File scripts/demo/seed-driver-profile.ps1 -DriverId driver-demo `
  -DisplayName "<name>" -VehicleModel "<model>" -VehicleColor "<color>" -VehiclePlate "<plate>"

pwsh -NoProfile -File scripts/demo/start-valhalla.ps1 -Status
```

`reset-demo.ps1` chỉ tác động `rider-demo`/`driver-demo`, không đổi schema, không
xóa trip terminal. `seed-demo.ps1` idempotent, fail nếu Driver đang
`RESERVED`/`ON_TRIP`.

```bash
INTEGRATION_STRICT_ACCEPTANCE=1 bash scripts/local-integration/verify-runtime.sh
bash scripts/local-integration/teardown.sh
bash scripts/local-integration/teardown.sh --volumes   # chỉ volume integration
```

Không chạy `docker compose down -v` trên `toi-prod` khi chưa có backup đã verify;
không `docker system prune` toàn cục.

### 4.5 Mã lỗi thường gặp

| HTTP | Mã | Ý nghĩa / hành động |
| --- | --- | --- |
| 400 | `PROMO_INVALID` | promo sai/hết hạn; kiểm tra `TOI20`, tier/fare |
| 400 | `PICKUP_PIN_INVALID` | PIN sai; Rider đọc lại challenge, không đoán |
| 404 | `ACTIVE_TRIP_NOT_FOUND` | không có trip active; đúng cho cleanup |
| 404 | wrong-rider read | Rider không sở hữu trip; đúng cho negative test |
| 409 | `CHAT_CLOSED` | chat đã đóng sau terminal state; đúng cho negative test |
| 409 | `CANCEL_CONFLICT` / `STATE_CONFLICT` | state đã đổi; refresh/reconcile, không retry mù |
| 409 | `STALE_COMMAND` / `STALE_FIX` | version/session cũ; refresh, không tạo trip mới |
| 409 | `RESCUE_CONFLICT` / `RESCUE_LIMIT_REACHED` | rescue sai lineage/quá 1 chu kỳ; không fake |
| 401/403 | `DRIVER_SESSION_INVALID` | thiếu epoch/session hoặc đã rotate; mint lại |
| 404 | `DRIVER_UNKNOWN` | chưa có Driver authority row; seed trước |
| 412 | `PICKUP_VERIFICATION_REQUIRED` | chưa verify PIN; không start |
| 503 | `UNKNOWN_COMMIT` | commit không xác định; đối soát idempotency |

### 4.6 Bằng chứng

Lưu video Rider + Driver cho happy path; screenshot receipt, membership,
earnings, chat, promo breakdown; log backend trong cửa sổ test; URL tunnel;
phiên bản APK + SHA-256. Không lưu token, PIN, mật khẩu, FCM token,
service-account JSON. Exit criteria: không còn P0/P1; code freeze sau checklist;
fallback là API E2E + video đã ghi.

---

## 5. Deploy zero-cost

### 5.1 Chọn nền tảng

| | Oracle Always Free | PC tại nhà |
| --- | --- | --- |
| Compute | A1 2 OCPU/12 GB, Ubuntu 24.04, 100 GB boot | máy có sẵn |
| Inbound | mở 80/443 (Security List + host iptables) | không mở; Cloudflare Tunnel outbound |
| DNS/TLS | DuckDNS + Let's Encrypt qua Caddy | domain Cloudflare + tunnel |
| Chi phí | 0đ trong hạn mức; có thể bị thu hồi idle | 0đ + điện/Internet |
| Rủi ro | hết A1 capacity, free-tier đổi, single host | điện/ISP, PC ngủ, single host |

### 5.2 Oracle console

Làm theo §2.1 (account, VCN, A1 2 OCPU/12 GB, Ubuntu 24.04, 100 GB, public IPv4,
Security List 80/443, SSH 22 giới hạn IP). Installer thêm iptables ACCEPT 80/443
vì image Oracle Ubuntu kết thúc INPUT bằng REJECT.

### 5.3 Cài đặt

```bash
cd <repo>
sudo TOI_DOMAIN=<domain> \
     ACME_EMAIL=<ops-email> \
     DUCKDNS_TOKEN=<duckdns-token> \
     bash scripts/deploy/install-oracle-free.sh
```

Không dùng installer thì theo `deploy/prod/README.md`: copy `.env.prod.example`,
điền placeholder, tạo TLS/CA, mint token, rồi:

```bash
docker compose --env-file deploy/prod/.env.prod \
  -f deploy/prod/compose.yaml config --quiet
docker compose --env-file deploy/prod/.env.prod \
  -f deploy/prod/compose.yaml build
docker compose --env-file deploy/prod/.env.prod \
  -f deploy/prod/compose.yaml up -d --wait
```

### 5.4 DNS và TLS

```bash
curl "https://www.duckdns.org/update?domains=<subdomain>&token=<duckdns-token>&ip="
```

Installer cài cron cập nhật mỗi 5 phút, lưu token root-only tại
`/opt/toi/duckdns.token`. Caddy tự xin Let's Encrypt; giữ 80 (redirect/HTTP-01)
và 443 (TLS-ALPN-01 + API). State cert trong volume `toi-prod_caddydata`; backup
script có lưu.

Giới hạn Let's Encrypt: 50 cert/domain/7 ngày, 5 cert/tập identifier/7 ngày, 5
lỗi authorization/identifier/giờ. Debug bằng staging CA; đừng xóa volume Caddy
liên tục. Kiểm tra Caddyfile:

```bash
caddy validate --config deploy/prod/Caddyfile --adapter caddyfile
```

Caddyfile có HSTS, `X-Content-Type-Options`, `X-Frame-Options`,
`Referrer-Policy`, `Permissions-Policy`, CSP deny-by-default, `-Server`,
`request_body max_size 2MB`, header cap 16 KB; SSE `flush_interval -1`.

### 5.5 Cloudflare Tunnel cho PC/CGNAT

Trong `.env.prod`: `TOI_HTTP_BIND=127.0.0.1`, `TOI_HTTP_PORT=80`; không publish
443; dùng block Caddy HTTP-only ở cuối `deploy/prod/Caddyfile` (Cloudflare kết
thúc TLS công khai).

```bash
cloudflared tunnel login
cloudflared tunnel create toi-pilot
cloudflared tunnel route dns toi-pilot <domain>
cloudflared tunnel run --url http://localhost:80 toi-pilot
```

Không mở 80/443 khi dùng tunnel; kết nối chỉ outbound. Named tunnel cần domain
trên Cloudflare; Quick Tunnel ephemeral, không dùng cho build ổn định.

### 5.6 Backup và restore

```bash
sudo bash scripts/deploy/backup.sh
```

Archive `/opt/toi/backups/daily/toi-<UTC>.tar.gz`, mode 0600, gồm: `pg_dump -Fc`
cho 6 database; `pg_dumpall --globals-only`; Caddy data volume; RabbitMQ
definitions; `compose.yaml`, `Caddyfile`, `.env.prod` (secret), init script
Postgres; `compose ps`; phiên bản; manifest SHA256.

Retention mặc định: **14 daily**, **8 weekly** (copy Chủ nhật). Chỉnh bằng
`BACKUP_RETENTION_DAYS`/`BACKUP_WEEKLY_KEEP`. Archive chứa PII + secret; copy
offsite phải mã hóa (`BACKUP_GPG_RECIPIENT`) hoặc rclone tới Oracle Object
Storage. Không để backup trong git working tree.

Restore drill (mặc định, không chạm `toi-prod`):

```bash
sudo bash scripts/deploy/restore.sh \
  --backup /opt/toi/backups/daily/toi-<UTC>.tar.gz
```

Drill tạo `postgres:18.6` dùng một lần, restore từng database, kiểm tra có bảng,
rồi xóa container/volume. Chạy sau backup đầu và định kỳ hằng tháng.

In-place restore (phá hủy, xác nhận kép; backup mới trước khi chạy):

```bash
sudo bash scripts/deploy/restore.sh \
  --backup /opt/toi/backups/daily/toi-<UTC>.tar.gz \
  --in-place --confirm-production
```

Lệnh dừng app, drop/recreate 6 database, restore, `up -d --wait`. Caddy state chỉ
restore khi thêm `--with-caddy`; không thêm thì Caddy xin lại cert (tôn trọng
giới hạn 5/tuần).

### 5.7 Healthcheck, update, rollback, rotation

```bash
sudo bash scripts/deploy/healthcheck.sh          # exit 0 = không hard failure
sudo bash scripts/deploy/healthcheck.sh --quiet  # cron-friendly
```

Cron cài sẵn: health mỗi 5 phút; backup 03:15; logrotate 14 ngày. Docker
`json-file` giới hạn 10 MB × 5/container. Giám sát tối thiểu: Uptime Kuma HTTP(s)
`https://<domain>/health/ready` mỗi 60 s; alert healthcheck fail, TLS < 14 ngày,
disk > 85%, backup > 30 h, restart count, `pg_isready`, queue depth. Không chạy
full Prometheus/Grafana trên cùng VM 12 GB nếu chưa đo headroom.

Update/rollback:

```bash
sudo bash scripts/deploy/backup.sh

# Đổi TOI_IMAGE_TAG trong .env.prod
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml build
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml \
  up -d --no-build --wait

# Rollback binary
TOI_IMAGE_TAG=<previous-tag> \
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml \
  up -d --no-build --wait
```

Migration forward-only; rollback binary cũ trên schema mới không được bảo đảm.
Nếu release có migration phá hủy, restore backup trước update thay vì rollback.
Test update trên staging copy (project/volume riêng) trước khi chạm pilot.

Caddyfile-only:

```bash
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml \
  exec caddy caddy reload --config /etc/caddy/Caddyfile
```

Rotate service token 90 ngày:

```bash
sudo bash scripts/deploy/mint-service-tokens.sh --write
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml \
  up -d --no-deps --force-recreate trip driver matching
```

Rotate Identity signing key: maintenance window → đổi key → recreate toàn bộ
service; mọi access/refresh/service token cũ mất hiệu lực.

### 5.8 Giới hạn phải nói rõ

- Một host, một điểm lỗi; không HA cho PostgreSQL/Redis/RabbitMQ/service.
- Oracle có thể thu hồi instance idle (7 ngày CPU 95th < 20%, network < 20%,
  memory < 20% với A1). Giữ backup offsite, sẵn sàng dựng lại.
- Free tier có thể đổi; theo dõi console/budget alert. Không nâng Pay As You Go
  nếu chưa hiểu overage.
- Không SLA/support từ Oracle, DuckDNS, Let's Encrypt, Cloudflare, FCM.

---

## 6. Troubleshooting

### 6.1 Bảng chẩn đoán nhanh

| Triệu chứng | Nguyên nhân | Xử lý |
| --- | --- | --- |
| `bind: address already in use` | project khác giữ port | `docker compose ... ps`; stop project kia hoặc đổi `GATEWAY_PORT`/`*_PORT`; không đổi project name để lách |
| `COMPOSE_PROJECT_NAME ... conflicts` | biến trỏ project khác | `unset COMPOSE_PROJECT_NAME`; script integration fail-closed |
| `toi-prod` fail `config --quiet` | thiếu biến | chạy `config` không `--quiet`, đọc lỗi đầu |
| Caddy exit `open /run/toi/tls/server-chain.crt` | thiếu TLS nội bộ | installer hoặc tạo `${TOI_TLS_DIR}/caddy/*` + `trust/ca-bundle.crt` |
| `503 ROUTING_NOT_CONFIGURED` | `Routing__ValhallaBaseUrl` sai/Valhalla chết | Production dùng `https://tls:8450`; kiểm tra Valhalla |
| `503 DEPENDENCY_UNAVAILABLE` trên `/rides` | Caddy internal TLS hoặc Trip/Driver/Matching lỗi | `logs caddy trip driver matching` |
| `Authority transport requires HTTPS` | authority URL bị đổi thành `http://` | chỉ dùng `https://tls:844x` ở Production |
| Notification crash-loop FCM | thiếu service-account JSON | `NOTIFICATION_MESSAGING_ENABLED=false` hoặc mount JSON 0600 |
| Let's Encrypt fail | DNS sai, 80/443 bị chặn, rate limit | kiểm DNS/Security List/iptables; xem log Caddy |
| DuckDNS không resolve | token/subdomain sai, cron lỗi | chạy lại URL update; kiểm `/opt/toi/duckdns.token` |
| `no public tables` khi drill | dump sai DB/hỏng archive | kiểm `SHA256SUMS`; không restore mù |
| Build OOM | thiếu swap/build song song | `swapon --show`; build tuần tự/off-host |

### 6.2 Port và lock

```bash
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml ps
docker compose -p ride-hailing-mobile-integration \
  -f compose.yaml -f compose.integration.yaml ps
```

```powershell
Get-NetTCPConnection -LocalPort <port> -ErrorAction SilentlyContinue |
  Select-Object LocalAddress,LocalPort,OwningProcess
```

Linux: `ss -ltnp | grep ':<port>'`. Chỉ một trong hai project giữ cùng port
loopback. Integration overlay không được đổi `COMPOSE_PROJECT_NAME`; muốn chạy
song song thì override `GATEWAY_PORT`/`IDENTITY_PORT`/... cho một project.

### 6.3 PostgreSQL recovery

```bash
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml \
  exec -T postgres pg_isready -U postgres -d postgres
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml \
  exec -T postgres psql -U postgres -d postgres -tAc 'SELECT 1'
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml \
  logs --tail=200 postgres
```

Không xóa volume `pgdata` để "sửa lỗi". `01-roles.sh` chỉ chạy trên volume rỗng;
xóa volume trên pilot = mất dữ liệu. Nếu PostgreSQL hỏng: dừng app, chạy restore
drill trước, xác minh backup, rồi in-place restore §5.6. Nếu chỉ một service lỗi
schema, ưu tiên restore đúng database thay vì drop toàn bộ.

### 6.4 Service token hết hạn

Triệu chứng: service nội bộ `401`/`403`, authority reject, readiness degraded
sau khi token cũ hết hạn. Mint lại và recreate:

```bash
sudo bash scripts/deploy/mint-service-tokens.sh --days 90 --write
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml \
  up -d --no-deps --force-recreate trip driver matching
```

Local integration:

```bash
set -a; . ./.env; set +a
export INTEGRATION_TRIP_SERVICE_TOKEN="$(python3 scripts/local-integration/mint-token.py \
  --role TripService --subject "${INTEGRATION_TRIP_SERVICE_SUBJECT:-trip-service}" --minutes 15)"
# tương tự DriverService/MatchingService, rồi recreate matching (và service liên quan)
```

Token chỉ đọc lúc startup; sửa `.env` mà không recreate service thì không có tác
dụng.

### 6.5 Driver location/GEO cũ

Matching dùng projection GEO + thời gian. Driver `AVAILABLE` nhưng location cũ
hoặc ngoài bán kính sẽ không nhận offer.

```bash
curl -fsS https://<domain>/driver/state \
  -H "Authorization: Bearer <driver-jwt>"
```

- Cho Driver `go-online` lại với location mới gần điểm đón.
- Tăng `E2E_DRIVER_SETTLE_SECONDS` nếu Matching chậm.
- `MATCHING_RADIUS_METERS` đủ lớn (mặc định 20.000 m demo);
  `DRIVER_OFFER_TTL_SECONDS` giống nhau trên Trip/Driver.
- State kẹt `RESERVED`/`ON_TRIP`: kết thúc/hủy trip hiện tại hoặc
  `reset-demo.ps1` (chỉ subject demo), rồi seed lại.

### 6.6 Session Driver bị rotate

Mỗi lần recover session, server tăng `session_epoch` và phát `session_id` mới;
token cũ trả `DRIVER_SESSION_INVALID`. Đây là hành vi đúng.

- Không chạy hai bot/script cho cùng Driver.
- Mint lại token với `--driver-session-epoch <epoch>` và
  `--driver-session-id <session-id>` từ `POST /driver/session-recoveries` hoặc
  `GET /driver/state`.
- Bootstrap demo: chạy lại `toi-backend-bootstrap.ps1` hoặc `seed-demo.ps1` +
  recover.

### 6.7 Matching fail

`MATCH_FAILED` nghĩa là round không tìm được Driver trong thời gian/bán kính.
Kiểm tra:

1. Có Driver `AVAILABLE` với location mới trong bán kính? (`/driver/state`,
   Redis GEO projection)
2. Trip/Driver có cùng `DRIVER_OFFER_TTL_SECONDS` (1–300) không?
3. Matching worker còn consume `matching.intake.v1`? `verify-runtime.sh` kiểm
   consumer count.
4. Trip có đang ở trạng thái cho phép matching? Không có active trip cũ.
5. Promo/quote hết hạn có làm create ride fail trước matching không?

Không retry bằng cách tạo trip mới liên tục; đối soát idempotency và state.

### 6.8 Tunnel URL đổi

Quick Tunnel đổi hostname mỗi lần chạy. APK build với URL cũ sẽ không kết nối
được hoặc gặp 502.

```powershell
curl.exe -fsS https://<new-tunnel-host>/health/live
cd android
.\gradlew.bat :app:assembleRelease `
  -PgatewayBaseUrl=https://<new-tunnel-host>/ `
  -PidentityBaseUrl=https://<new-tunnel-host>/
```

Cập nhật `E2E_BASE_URL`/`DEMO_BASE_URL` nếu chạy script. Dùng named tunnel +
hostname cố định cho demo chính thức; không dùng Quick Tunnel cho bản phát hành
dài ngày.

### 6.9 Lỗi first boot khác

- **Payment unhealthy `payment_operations` không tồn tại:** áp schema §2.3.
- **Notification registration 500:** áp `notification-schema.sql` §2.3.
- **Identity 404 toàn bộ `/auth`:** `Identity__Production__Enabled=true` và đủ
  `IDENTITY_AUTH_*`, `IDENTITY_ADMIN_KEY`, `IDENTITY_MFA_ENCRYPTION_KEY`; thiếu
  cấu hình thì Identity dừng ngay thay vì phát token không verify được.
- **FCM 401/403:** service-account sai/thiếu quyền; kiểm
  `FCM_SERVICE_ACCOUNT_FILE`, mount read-only, role ít quyền
  (`cloudmessaging.messages.create`).
- **FCM synthetic token:** `INVALID_ARGUMENT` là đúng; chỉ coi delivered khi
  `notification_jobs.state=Delivered` với token thiết bị thật.

---

## 7. Security và ops guardrails

### 7.1 Không có secret trong git

`.gitignore` gốc loại `.env`, `.env.*` (trừ example), `*.jks`, `*.keystore`,
`keystore.properties`, `google-services.json`, `service-account*.json`,
`access-token*`, `*.pfx`, `*.pem`, `*.key`, `*.p12`. `deploy/prod/.gitignore`
loại `.env.prod`, cert/key/dump/sql/gz.

```bash
git check-ignore -v deploy/prod/.env.prod android/keystore.properties \
  android/app/google-services.json
git status --ignored --short
git ls-files | grep -Ei '\.(jks|keystore|p12|pfx)$|(^|/)\.env($|\.)|service-account.*\.json|google-services\.json'
```

Nếu lộ secret: thu hồi/rotate ngay (DB password, signing key, service token, FCM
key), không chỉ xóa file khỏi commit; lịch sử git vẫn còn.

### 7.2 Least privilege

- Sáu database/role riêng: `identity_app`, `driver_app`, `trip_app`,
  `matching_app`, `payment_app`, `notification_app`; app không dùng superuser.
- Chỉ Caddy publish 80/443; không thêm `ports:` cho service khác.
- `app`/`data` network `internal: true`; Valhalla chỉ qua Caddy `:8450`.
- RabbitMQ management không publish; Redis không AUTH trong code, chỉ được bảo
  vệ bằng network isolation + host access.
- SSH key-only, tắt password login, giới hạn 22 theo IP. Docker socket là
  root-equivalent: ai trong group `docker` coi như root host.
- `.env.prod` 0600; thư mục FCM 0700, file JSON 0600, mount read-only.
- Service token đặt trong env/secret store; hạn chế truyền qua command line vì
  có thể bị `ps`/history ghi lại.

### 7.3 Rate limit và edge

- Gateway hiện **không** implement rate limiting; Caddy **không** có WAF/plugin
  rate-limit. Đây là prerequisite production riêng, không được tuyên bố là đã có.
- Auth/JWT là cổng chính. Nếu cần giảm abuse, đặt Cloudflare proxy phía trước
  (orange cloud) hoặc thêm rate limit ở edge; cả hai thêm dependency no-SLA.
- Không publish trực tiếp Valhalla/PostgreSQL/RabbitMQ để "dễ debug" trên
  production.
- `request_body max_size 2MB`, header cap 16 KB, SSE flush đúng; không nới
  timeout toàn cục để che lỗi client.

### 7.4 Log và dữ liệu nhạy cảm

- Docker `json-file` 10 MB × 5/container; logrotate `/opt/toi/logs/*.log` 14
  ngày. Không có audit log shipping mặc định.
- Không log token, mật khẩu, PIN, FCM token, service-account JSON, `.env.prod`.
  Không bật `set -x` quanh lệnh có secret.
- Khi gửi log để debug: lọc/che PII (email, số điện thoại, tọa độ chính xác,
  token). Log có thể chứa dữ liệu chuyến đi.
- Script runbook đã redacted JWT/PIN; vẫn kiểm tra output trước khi dán ra ngoài.

### 7.5 Backup retention

- 14 daily + 8 weekly; archive 0600, chứa PII + `.env.prod`.
- Một bản offsite đã mã hóa; kiểm tra restore ít nhất mỗi tháng.
- Không để backup trong repo, ổ chia sẻ công khai hay thư mục sync không mã hóa.
- Trước update/restore in-place: backup mới + ghi lại `TOI_IMAGE_TAG` cũ.

### 7.6 Lịch rotation

| Đối tượng | Chu kỳ | Việc phải làm |
| --- | --- | --- |
| Service token Trip/Driver/Matching | 90 ngày (hoặc 24 h nếu siết) | mint lại, recreate 3 service |
| `IDENTITY_AUTH_SIGNING_KEY` | khi nghi ngờ/lộ hoặc theo chính sách | maintenance window, recreate toàn bộ |
| Identity admin key/MFA key | khi nghi ngờ/lộ | đổi env, restart Identity, kiểm TOTP |
| DB/RabbitMQ password | khi nghi ngờ/lộ | đổi role password + env, recreate service |
| FCM service account | khi nghi ngờ/lộ | thay JSON read-only; provider đọc lại |
| APK signing key | không rotate tùy tiện | mất khóa = mất update identity |

### 7.7 Caveat bảo mật của pilot

- Một host, một điểm lỗi; không HA.
- HS256 signing key dùng chung, không `kid`/JWKS/auto-rotation. Lộ key = mint
  được mọi token.
- Service token dài hạn, không refresh endpoint.
- Redis không AUTH; RabbitMQ AMQP plaintext trong Docker; Valhalla không
  auth/TLS; Caddy không WAF.
- Internal CA key trên đĩa (`/opt/toi/pki/ca.key`, root-only, không mount vào
  service). Lộ host = phải rotate CA/cert.
- Backup và FCM JSON chứa bí mật; không commit, không gửi chat.
- Không có email verification/password reset trong bundle; dùng mật khẩu mạnh,
  TOTP cho operator, bảo vệ admin key.

---

## 8. Command appendix

### 8.0 Chuẩn bị shell

Windows + WSL2 `CodexDocker` (nếu chưa có Docker Desktop):

```powershell
. .\scripts\test\start-docker-wsl.ps1
dotnet test backend\tests\Trip.Tests\Trip.Tests.csproj -c Release --nologo
```

Nếu Docker CLI Windows gặp `docker-credential-desktop`:

```powershell
$env:DOCKER_CONFIG = "$env:TEMP\docker-config-wsl"
docker --config $env:DOCKER_CONFIG run --rm hello-world
```

### 8.1 Local stack + token

```bash
cd <repo>
docker compose -p ride-hailing-mobile-integration \
  -f compose.yaml -f compose.integration.yaml \
  up -d --build postgres redis rabbitmq trip payment driver matching gateway

set -a; . ./.env; set +a
export INTEGRATION_TRIP_SERVICE_TOKEN="$(python3 scripts/local-integration/mint-token.py \
  --role TripService --subject "${INTEGRATION_TRIP_SERVICE_SUBJECT:-trip-service}" --minutes 15)"
export INTEGRATION_DRIVER_SERVICE_TOKEN="$(python3 scripts/local-integration/mint-token.py \
  --role DriverService --subject "${INTEGRATION_DRIVER_SERVICE_SUBJECT:-driver-service}" --minutes 15)"
export INTEGRATION_MATCHING_SERVICE_TOKEN="$(python3 scripts/local-integration/mint-token.py \
  --role MatchingService --subject "${INTEGRATION_MATCHING_SERVICE_SUBJECT:-matching-service}" --minutes 15)"
```

Demo 24 h: đổi `--minutes 15` thành `--minutes 1440`.

### 8.2 Bootstrap, seed, reset, teardown

```powershell
pwsh -NoProfile -File scripts/demo/toi-backend-bootstrap.ps1 -WhatIf
pwsh -NoProfile -File scripts/demo/toi-backend-bootstrap.ps1 -TokenMinutes 1440
pwsh -NoProfile -File scripts/demo/toi-backend-bootstrap.ps1 -Role Rider
pwsh -NoProfile -File scripts/demo/toi-backend-bootstrap.ps1 -SkipBuild

pwsh -NoProfile -File scripts/demo/seed-demo.ps1 -WhatIf
pwsh -NoProfile -File scripts/demo/seed-demo.ps1
pwsh -NoProfile -File scripts/demo/reset-demo.ps1 -WhatIf
pwsh -NoProfile -File scripts/demo/reset-demo.ps1 -Force
pwsh -NoProfile -File scripts/demo/start-valhalla.ps1 -Status
```

```bash
bash scripts/local-integration/verify-runtime.sh
INTEGRATION_STRICT_ACCEPTANCE=1 bash scripts/local-integration/verify-runtime.sh
bash scripts/local-integration/teardown.sh
bash scripts/local-integration/teardown.sh --volumes
```

### 8.3 E2E

```powershell
python -m py_compile scripts/e2e/toi_pilot_e2e.py
python scripts/e2e/toi_pilot_e2e.py

python -m py_compile scripts/demo/driver_bot.py
python scripts/demo/driver_bot.py --dry-run
python scripts/demo/driver_bot.py
python scripts/demo/driver_bot.py --rescue

pwsh -NoProfile -File scripts/demo/toi-api-e2e.ps1 -DryRun
pwsh -NoProfile -File scripts/demo/toi-api-e2e.ps1 `
  -GatewayBaseUrl http://127.0.0.1:<gateway-port>
```

### 8.4 Release build

Chi tiết keystore/properties ở §3.1–§3.2. Lệnh build/verify/cài:

```powershell
$env:ANDROID_HOME = "<ANDROID_SDK>"
cd android
.\gradlew.bat :app:assembleRelease `
  -PgatewayBaseUrl=https://<domain>/ `
  -PidentityBaseUrl=https://<domain>/

& "$env:ANDROID_HOME\build-tools\37.0.0\apksigner.bat" verify `
  --print-certs --verbose android\app\build\outputs\apk\release\app-release.apk
adb install -r android\app\build\outputs\apk\release\app-release.apk
adb reverse --remove-all
adb devices
```

### 8.5 Production first boot + health

Installer và tạo account ở §2.5. Kiểm tra nhanh:

```bash
docker compose --env-file deploy/prod/.env.prod \
  -f deploy/prod/compose.yaml config --quiet
caddy validate --config deploy/prod/Caddyfile --adapter caddyfile
curl -fsS https://<domain>/health/ready
sudo bash scripts/deploy/healthcheck.sh
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml ps
```

### 8.6 Backup, restore, rotation

```bash
sudo bash scripts/deploy/backup.sh
sudo bash scripts/deploy/restore.sh --backup /opt/toi/backups/daily/toi-<UTC>.tar.gz
sudo bash scripts/deploy/restore.sh --backup /opt/toi/backups/daily/toi-<UTC>.tar.gz \
  --in-place --confirm-production
sudo bash scripts/deploy/restore.sh --backup /opt/toi/backups/daily/toi-<UTC>.tar.gz \
  --in-place --confirm-production --with-caddy

sudo bash scripts/deploy/mint-service-tokens.sh --days 90 --write
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml \
  up -d --no-deps --force-recreate trip driver matching
```

### 8.7 Tunnel

```bash
cloudflared tunnel login
cloudflared tunnel create toi-demo
cloudflared tunnel route dns toi-demo <tunnel-host>
cloudflared tunnel run --url http://127.0.0.1:<gateway-port> toi-demo
curl -fsS https://<tunnel-host>/health/live
```

### 8.8 Kiểm tra secret trước commit

```bash
git status --short
git status --ignored --short
git check-ignore -v deploy/prod/.env.prod android/keystore.properties \
  android/app/google-services.json
git ls-files | grep -Ei '\.(jks|keystore|p12|pfx)$|(^|/)\.env($|\.)|service-account.*\.json|google-services\.json' || true
```

Nếu lệnh cuối in ra file: dừng commit, gỡ khỏi index, rotate secret, rồi mới
tiếp tục.

---

*Hợp nhất từ `DEPLOY-ZERO-COST.md`, `RELEASE-BUILD.md`, `E2E-PILOT-CHECKLIST.md`,
`TOI-BACKEND-MODE.md`, `local-docker-wsl.md`, `identity-demo.md`,
`fcm-client-plan.md`, `deploy/prod/**`, `scripts/deploy/**`,
`scripts/local-integration/**`, `scripts/demo/**`, `scripts/e2e/**`.*
