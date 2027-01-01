# Operations, testing and release

Commands and procedures for running TỚI locally, testing it, building the APK and
deploying a single host. The demo script is in
[demo-runbook.md](demo-runbook.md); the architecture is in
[architecture.md](architecture.md).

Placeholders used in this document: `<repo>`, `<domain>`, `<tunnel-host>`,
`<serial>`, `<keystore.jks>`, `<store-password>`. Never paste real values into
documentation, tickets or logs.

## 1. Environments

| | Local integration | Demo (USB or tunnel) | Single-host production |
|---|---|---|---|
| Compose project | `ride-hailing-mobile-integration` | same as local | `toi-prod` |
| Files | `compose.yaml` + `compose.integration.yaml` | same as local | `deploy/prod/compose.yaml` |
| Edge | loopback `127.0.0.1` | `adb reverse` or Cloudflare Tunnel | Caddy 80/443 + Let's Encrypt |
| APK | debug | `qaRelease` (`dev.ridehailing.mobile.qa`) | `release` (`dev.ridehailing.mobile`) |
| Purpose | development, API E2E | demo on real devices | single-host trial |

## 2. Tools

- **Android:** Gradle wrapper (`android/gradlew`), JDK 17 (the toolchain downloads
  itself, or use Android Studio's JBR), Android SDK with `platforms;android-37.0`,
  `platforms;android-36`, `build-tools;36.0.0` (CI) and `build-tools;37.0.0`
  (zipalign/apksigner, used by the signing commands below and by
  `start-demo.ps1`).
- **Backend:** .NET 10 SDK (`backend/global.json`) or the
  `mcr.microsoft.com/dotnet/sdk:10.0` container.
- **Stack:** Docker Engine + Compose v2. On Windows, the demo scripts call Docker
  inside the WSL distro `Ubuntu-24.04` (change it with `-WslDistro`).
- **Scripts:** Python 3.9+ (standard library only), PowerShell 7 for
  `scripts/demo/*.ps1`.

## 3. Local integration stack

### 3.1 Prepare `.env`

```bash
cp .env.example .env
sed -i "s|^INTEGRATION_AUTH_SIGNING_KEY=.*|INTEGRATION_AUTH_SIGNING_KEY=$(python3 -c 'import secrets; print(secrets.token_urlsafe(48))')|" .env
```

Fill in PostgreSQL/RabbitMQ passwords for local use only. The integration overlay
needs these additional variables:

| Variable | Meaning |
|---|---|
| `INTEGRATION_AUTH_ISSUER/AUDIENCE/SIGNING_KEY` | Local HS256 key that Gateway, Trip, Driver and Matching use for authentication |
| `INTEGRATION_{TRIP,DRIVER,MATCHING}_SERVICE_TOKEN` | Service tokens minted with `mint-token.py` (section 3.2) |
| `GATEWAY_PORT` | `8080` by default; set `8090` for the demo APK |
| `PAYMENT_SANDBOX_SECRET` | HMAC key of the payment sandbox; the overlay enables the sandbox, so Trip does not start without it |
| `PAYMENT_SANDBOX_PUBLIC_BASE_URL` | Leave empty: the checkout link uses the `Host` of the request |
| `IDENTITY_PRODUCTION_ENABLED=true`, `IDENTITY_DB_MIGRATE_ON_STARTUP=true` | Enable real accounts (registration/login) for the app |
| `IDENTITY_AUTH_ISSUER/AUDIENCE/SIGNING_KEY` | Must equal the `INTEGRATION_AUTH_*` values so that the services accept Identity tokens |
| `IDENTITY_ADMIN_KEY`, `IDENTITY_MFA_ENCRYPTION_KEY` | ≥ 16 characters; base64 of exactly 32 bytes (`openssl rand -base64 32`) |

Never commit `.env`.

### 3.2 Service tokens

```bash
set -a; . ./.env; set +a
mint() { python3 scripts/local-integration/mint-token.py --role "$1" --subject "$2" --minutes 720; }
export INTEGRATION_TRIP_SERVICE_TOKEN="$(mint TripService trip-service)"
export INTEGRATION_DRIVER_SERVICE_TOKEN="$(mint DriverService driver-service)"
export INTEGRATION_MATCHING_SERVICE_TOKEN="$(mint MatchingService matching-service)"
```

A token lives for 15 minutes by default (at most 10080 minutes); use 720 minutes
for a demo. Services read their token only at startup, so recreate
`trip driver matching` after minting new ones. `scripts/demo/start-demo.ps1` mints
720-minute tokens and writes them to `.env` by itself.

### 3.3 Start, check, stop

```bash
docker compose -p ride-hailing-mobile-integration \
  -f compose.yaml -f compose.integration.yaml up -d --build
INTEGRATION_STRICT_ACCEPTANCE=1 bash scripts/local-integration/verify-runtime.sh
bash scripts/local-integration/teardown.sh             # keep the volumes
bash scripts/local-integration/teardown.sh --volumes   # delete the integration volumes
```

- Always pass `-p ride-hailing-mobile-integration` and do not set
  `COMPOSE_PROJECT_NAME`; the scripts check the project and refuse any other one.
- The overlay enables Trip messaging/cleanup/recovery, scheduled trips, the payment
  sandbox, the Driver fact relay, Matching intake + rescue replacement, service
  identity and the Gateway routes. Details are in
  [infra/integration/README.md](../infra/integration/README.md).
- Add `compose.demo.yaml` if the **debug** build needs the Identity demo (password
  `ride-demo-local`, Development only).
- Observability profile: `docker compose --profile obs up -d` (OpenTelemetry
  collector, Jaeger 16686, Prometheus 9090, Grafana 3000).

### 3.4 Valhalla

Valhalla is not part of the main Compose files. The data and the tile build are
described in
[infra/routing/valhalla/README.md](../infra/routing/valhalla/README.md). On
Windows:

```powershell
pwsh -NoProfile -File scripts/demo/start-valhalla.ps1          # start or reuse the container
pwsh -NoProfile -File scripts/demo/start-valhalla.ps1 -Status  # read-only
pwsh -NoProfile -File scripts/demo/start-valhalla.ps1 -Stop
```

The script attaches the container to the integration network with the alias
`valhalla`, so Gateway and Trip use `http://valhalla:8002` (change it with
`VALHALLA_BASE_URL`).

### 3.5 Demo accounts and data

```powershell
$g = "http://127.0.0.1:8090"
# Rider: public registration
Invoke-RestMethod -Method Post "$g/auth/register" -ContentType 'application/json' `
  -Body '{"accountIdentifier":"rider-demo@toi.local","password":"RiderDemo123!","displayName":"Rider Demo","role":"Rider"}'
# Driver: register, then approve with the admin key
Invoke-RestMethod -Method Post "$g/auth/register" -ContentType 'application/json' `
  -Body '{"accountIdentifier":"driver-demo@toi.local","password":"DriverDemo123!","displayName":"Driver Demo","role":"Driver"}'
Invoke-RestMethod -Method Post "$g/auth/accounts/driver-demo%40toi.local/approve" `
  -Headers @{ 'X-Identity-Admin-Key' = '<IDENTITY_ADMIN_KEY from .env>' }
```

The Driver also needs a row in `driver_db` whose `driver_id` equals the JWT
subject (the full email address):

```powershell
pwsh -NoProfile -File scripts/demo/seed-demo.ps1 -DriverId 'driver-demo@toi.local' -WhatIf
pwsh -NoProfile -File scripts/demo/seed-demo.ps1 -DriverId 'driver-demo@toi.local'
pwsh -NoProfile -File scripts/demo/seed-driver-profile.ps1 -DriverId 'driver-demo@toi.local' `
  -DisplayName "<name>" -VehicleModel "<vehicle>" -VehicleColor "<color>" -VehiclePlate "<plate>"
pwsh -NoProfile -File scripts/demo/reset-demo.ps1 -DriverId 'driver-demo@toi.local' -WhatIf
pwsh -NoProfile -File scripts/demo/reset-demo.ps1 -DriverId 'driver-demo@toi.local' -Force
```

- `seed-demo.ps1` is idempotent and refuses to run while the Driver is
  `RESERVED`/`ON_TRIP`.
- `reset-demo.ps1` touches only the demo subjects; it does not change the schema or
  delete finished trips.
- The scripts call Docker through WSL; pass `-WslDistro ""` and
  `-PostgresContainer <id>` to use the Docker CLI on the host.

### 3.6 Notification and FCM (optional)

`compose.notification.yaml` enables the device registration API and FCM delivery.
The overlay needs `AUTH_ISSUER`, `AUTH_AUDIENCE`, `AUTH_SIGNING_KEY` (set to the
`INTEGRATION_AUTH_*` values), `FCM_PROJECT_ID` and `FCM_SECRET_DIRECTORY` (a
directory outside the repository that holds the service-account JSON, mounted
read-only); it publishes loopback port 8086. Without this overlay Notification
still runs, but the registration API is off and the app relies on polling/SSE
only. End-to-end check:

```powershell
pwsh -NoProfile -File scripts/demo/fcm-backend-smoke.ps1 -WhatIf
pwsh -NoProfile -File scripts/demo/fcm-backend-smoke.ps1 -GatewayBaseUrl http://127.0.0.1:8090 `
  -DeviceToken $env:FCM_DEVICE_TOKEN -RequireDelivery
```

Delivery counts as successful only when the job reaches `Delivered` with the token
of a real device.

## 4. Testing

### 4.1 Unit and integration tests

```bash
cd android && ./gradlew :domain:test test lint            # JVM tests + lint
cd android && ./gradlew :app:connectedDebugAndroidTest :presentation:connectedDebugAndroidTest   # needs a device
cd backend && dotnet test -c Release
```

CI (`.github/workflows/`): `android.yml` runs tests, lint, the debug build and the
R8 release build with the sentinel URL `https://ci.invalid/`; `backend.yml`
builds/tests in two passes, checks service isolation and scans for secrets
(`scripts/security/scan-secrets.sh`); `platform.yml` validates Compose and smoke
tests the stack with the `obs` profile.

### 4.2 API E2E

```powershell
python -m py_compile scripts/e2e/toi_pilot_e2e.py
python scripts/e2e/toi_pilot_e2e.py
pwsh -NoProfile -File scripts/demo/toi-api-e2e.ps1 -DryRun
pwsh -NoProfile -File scripts/demo/toi-api-e2e.ps1 -GatewayBaseUrl http://127.0.0.1:8090
```

- `toi_pilot_e2e.py` uses HTTP only: login/refresh/logout, Driver approval, quote +
  promo, booking → offer → accept → arrive → PIN → start, chat, complete → receipt
  → income → membership, negative cases, cleanup. Environment variables are in
  [scripts/e2e/README.md](../scripts/e2e/README.md).
- `toi-api-e2e.ps1` runs the standard flow on the local stack and mints its tokens
  from `.env`.
- Payment: `python scripts/test/payment-smoke.py` (kills/restarts Payment between
  operations) and `python scripts/test/payment-messaging-smoke.py` (RabbitMQ →
  Payment → PostgreSQL) run only on a disposable Compose project.

### 4.3 Driver bot

`scripts/demo/driver_bot.py` plays the driver through the real API when only one
device is available (see
[README-driver-bot.md](../scripts/demo/README-driver-bot.md)):

```powershell
$env:DEMO_BASE_URL = 'http://127.0.0.1:8090'
$env:DEMO_DRIVER_IDENTIFIER = 'driver-demo@toi.local'
$env:DEMO_DRIVER_PASSWORD = '<driver password>'
$env:DEMO_RIDER_IDENTIFIER = 'rider-demo@toi.local'
$env:DEMO_RIDER_PASSWORD = '<rider password>'
python scripts/demo/driver_bot.py --dry-run
python scripts/demo/driver_bot.py            # add --rescue for the Ride Rescue flow
```

Do not run the bot and the driver app on the same account: every time the bot
recovers a session, it invalidates the previous one.

## 5. Build APK

| Variant | Package | Endpoint | Signing |
|---|---|---|---|
| `debug` | `dev.ridehailing.mobile` | `-PgatewayBaseUrl`/`-PidentityBaseUrl`, default `http://10.0.2.2:8080/` and `:8081/` | debug key |
| `qaRelease` | `dev.ridehailing.mobile.qa`, version `1.0.0-qa-local` | `-PqaGatewayBaseUrl`/`-PqaIdentityBaseUrl` | `-PqaStoreFile/-PqaStorePassword/-PqaKeyAlias/-PqaKeyPassword`, or sign by hand |
| `release` | `dev.ridehailing.mobile`, version `1.0.0` (code 1) | `-PgatewayBaseUrl`/`-PidentityBaseUrl` required | `android/keystore.properties` |

`qaRelease` and `release` both enable R8. An endpoint check runs before the build:
`release` accepts only production HTTPS URLs (it rejects loopback, emulator, quick
tunnel and placeholder URLs); `qaRelease` accepts local hosts but still needs HTTPS
unless you add `-PqaAllowLoopbackCleartext=true` (allows `http://127.0.0.1` through
`adb reverse`).

### 5.1 qaRelease for the demo

```powershell
cd android
.\gradlew.bat :app:assembleQaRelease `
  -PqaGatewayBaseUrl=http://127.0.0.1:8090/ `
  -PqaIdentityBaseUrl=http://127.0.0.1:8090/ `
  -PqaAllowLoopbackCleartext=true
```

Without a signing key the output is `app-qaRelease-unsigned.apk`; sign it by hand:

```powershell
$bt = "$env:ANDROID_HOME\build-tools\37.0.0"
& "$bt\zipalign.exe" -f -p 4 app-qaRelease-unsigned.apk app-qaRelease-aligned.apk
& "$bt\apksigner.bat" sign --ks <keystore.jks> --ks-key-alias <alias> `
  --out TOI-demo.apk app-qaRelease-aligned.apk     # apksigner asks for the password
& "$bt\apksigner.bat" verify --print-certs TOI-demo.apk
```

With a tunnel, replace the URLs with `https://<tunnel-host>/` and drop
`-PqaAllowLoopbackCleartext`. The URL is built into the APK, so a new tunnel needs a
new build.

### 5.2 Release

Create a PKCS12 keystore **outside the repository**:

```powershell
keytool -genkeypair -keystore <keystore.jks> -storetype PKCS12 -alias toi-release `
  -keyalg RSA -keysize 4096 -validity 10000
Copy-Item android\keystore.properties.example android\keystore.properties
```

Fill in `storeFile` (use `/` as the separator), `storePassword`, `keyAlias` and
`keyPassword`. `keystore.properties`, `*.jks` and `*.keystore` are already in
`.gitignore`. If the key is lost, installed apps can no longer be updated; keep at
least two encrypted copies.

```powershell
.\gradlew.bat :app:assembleRelease -PgatewayBaseUrl=https://<domain>/ -PidentityBaseUrl=https://<domain>/
& "$env:ANDROID_HOME\build-tools\37.0.0\apksigner.bat" verify --print-certs `
  app\build\outputs\apk\release\app-release.apk
```

### 5.3 Release checklist

- [ ] `versionCode` increased, `versionName` matches the release notes; APK SHA-256
      recorded.
- [ ] `apksigner verify` passes; the endpoints point to the right environment.
- [ ] The manifest has only `INTERNET`, fine/coarse location, foreground service
      location and notifications; the release build has no cleartext traffic.
- [ ] Fresh install and upgrade tested on Android 15/16; the session survives
      kill/relaunch.
- [ ] `git status` shows no secrets (section 8).

## 6. Single-host production

### 6.1 Overview

`deploy/prod/compose.yaml` (project `toi-prod`) has 12 services: PostgreSQL, Redis,
RabbitMQ, Gateway, Trip, Driver, Matching, Payment, Identity, Notification,
Valhalla and Caddy. Only Caddy publishes 80/443; the `app`/`data` networks are
`internal`; Caddy terminates internal TLS on 8443–8450 with a private CA
(`SSL_CERT_FILE=/run/toi/trust/ca-bundle.crt`). It runs on one host, without
HA/SLA. Files and ports are listed in
[deploy/prod/README.md](../deploy/prod/README.md).

Platform: Oracle Cloud Always Free (Ampere A1, 2 OCPU/12 GB, Ubuntu 24.04, 100 GB
boot volume, ports 80/443 open, SSH 22 restricted by IP) with DuckDNS + Let's
Encrypt; or a home PC behind Cloudflare Tunnel (no inbound ports).

### 6.2 Installation

```bash
cd <repo>
sudo TOI_DOMAIN=<domain> ACME_EMAIL=<email> DUCKDNS_TOKEN=<duckdns-token> \
  bash scripts/deploy/install-oracle-free.sh
curl -fsS https://<domain>/health/ready
sudo bash scripts/deploy/healthcheck.sh
```

The installer is idempotent. It installs Docker/Compose, adds 4 GB of swap, creates
`/opt/toi/{certs,pki,valhalla,backups,secrets}`, generates `.env.prod` (0600) with
new secrets and 90-day service tokens, creates the internal CA + certificate,
downloads OSM Vietnam and builds the Valhalla tiles (~1.1 GB), builds the images,
enables the systemd unit `toi-prod`, and installs cron jobs for a backup at 03:15
and a healthcheck every 5 minutes.

Manual installation: copy `deploy/prod/.env.prod.example` → `.env.prod`, fill in
every `CHANGE_ME` value, create the internal TLS files, mint the tokens, then:

```bash
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml config --quiet
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml build
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml up -d --wait
```

| Group | Main variables |
|---|---|
| Edge | `TOI_DOMAIN`, `ACME_EMAIL`, `TOI_HTTP_BIND`, `TOI_HTTP_PORT`, `TOI_HTTPS_PORT`, `TOI_IMAGE_TAG` |
| Paths | `TOI_TLS_DIR`, `VALHALLA_DATA_DIR`, `BACKUP_DIR` |
| PostgreSQL / RabbitMQ | `POSTGRES_SUPERUSER_PASSWORD`, `*_DB_PASSWORD`, `RABBITMQ_USER`, `RABBITMQ_PASSWORD` |
| Identity | `IDENTITY_AUTH_ISSUER` (= `https://<domain>`), `IDENTITY_AUTH_AUDIENCE`, `IDENTITY_AUTH_SIGNING_KEY`, `IDENTITY_ADMIN_KEY`, `IDENTITY_MFA_ENCRYPTION_KEY` |
| Service tokens | `TRIP_SERVICE_TOKEN`, `DRIVER_SERVICE_TOKEN`, `MATCHING_SERVICE_TOKEN` |
| Tuning | `DRIVER_OFFER_TTL_SECONDS` (default 120, same value for Trip/Driver), `MATCHING_RADIUS_METERS` |
| FCM | `FCM_PROJECT_ID`, `FCM_SECRET_DIRECTORY`, `FCM_SERVICE_ACCOUNT_FILE`, `NOTIFICATION_MESSAGING_ENABLED` |

### 6.3 Payment and Notification schemas

Trip, Driver, Matching and Identity migrate at startup. Payment and Notification
create their schemas automatically only in Development/Testing, so apply them once
in Production:

```bash
P="docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml"
$P exec -T postgres psql -U payment_app -d payment_db -v ON_ERROR_STOP=1 \
  < backend/src/Services/Payment/Persistence/payment-schema.sql
$P exec -T postgres psql -U notification_app -d notification_db -v ON_ERROR_STOP=1 \
  < backend/src/Workers/Notification/notification-schema.sql
```

If you see `permission denied for schema public`, run
`GRANT CREATE ON SCHEMA public TO payment_app;` (and the same for
`notification_app`) as the superuser, then try again.

### 6.4 First accounts

```bash
curl -fsS -X POST https://<domain>/auth/accounts \
  -H "X-Identity-Admin-Key: <IDENTITY_ADMIN_KEY>" -H 'Content-Type: application/json' \
  -d '{"accountIdentifier":"driver@example.com","password":"<12+ characters>","role":"Driver","displayName":"Driver"}'
```

Riders register themselves through `/auth/register`; approve a self-registered
Driver with `POST /auth/accounts/<url-encoded-identifier>/approve`.

### 6.5 FCM

```bash
sudo install -d -m 0700 /opt/toi/secrets/fcm
sudo install -m 0600 <service-account.json> /opt/toi/secrets/fcm/service-account.json
# .env.prod: FCM_PROJECT_ID, FCM_SECRET_DIRECTORY=/opt/toi/secrets/fcm,
#            FCM_SERVICE_ACCOUNT_FILE=/run/secrets/fcm/service-account.json,
#            NOTIFICATION_MESSAGING_ENABLED=true
sudo systemctl restart toi-prod
```

Without credentials, set `NOTIFICATION_MESSAGING_ENABLED=false` so that
Notification still starts.

### 6.6 DNS, TLS and tunnel

- The installer adds a cron job that updates DuckDNS every 5 minutes. Caddy obtains
  the Let's Encrypt certificate by itself; keep 80 (redirect/HTTP-01) and 443 open.
  Check the configuration with
  `caddy validate --config deploy/prod/Caddyfile --adapter caddyfile`.
- The Caddyfile sets HSTS, a deny-by-default CSP, `X-Frame-Options` and a 2 MB body
  limit, and flushes SSE immediately.
- PC/CGNAT: set `TOI_HTTP_BIND=127.0.0.1`, use the HTTP-only block at the end of the
  Caddyfile and run a named tunnel:
  ```bash
  cloudflared tunnel login
  cloudflared tunnel create toi
  cloudflared tunnel route dns toi <domain>
  cloudflared tunnel run --url http://localhost:80 toi
  ```
  A quick tunnel (`cloudflared tunnel --url …`) gets a new URL on every run and is
  rate limited; use it only for testing.

### 6.7 Backup, restore, healthcheck

```bash
sudo bash scripts/deploy/backup.sh
sudo bash scripts/deploy/restore.sh --backup /opt/toi/backups/daily/toi-<UTC>.tar.gz   # drill
sudo bash scripts/deploy/restore.sh --backup /opt/toi/backups/daily/toi-<UTC>.tar.gz \
  --in-place --confirm-production [--with-caddy]
sudo bash scripts/deploy/healthcheck.sh [--quiet]
```

- A backup contains dumps of the 6 databases, PostgreSQL globals, Caddy state,
  RabbitMQ definitions, compose/Caddyfile/`.env.prod` and a SHA256 manifest; 14
  daily + 8 weekly copies are kept. The archive contains PII and secrets: encrypt
  offsite copies (`BACKUP_GPG_RECIPIENT`).
- By default a restore is a drill in a disposable container; an in-place restore
  stops the app, recreates the 6 databases, restores them and starts again.
- The healthcheck covers containers, PostgreSQL/Redis/RabbitMQ, `/health/ready` of
  the services, public HTTPS, certificate expiry, disk and backup age; it exits 0
  when there is no hard failure.

### 6.8 Update, rollback, rotation

```bash
sudo bash scripts/deploy/backup.sh
# change TOI_IMAGE_TAG in .env.prod
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml build
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml up -d --no-build --wait
# rollback: TOI_IMAGE_TAG=<previous-tag> ... up -d --no-build --wait
sudo bash scripts/deploy/mint-service-tokens.sh --days 90 --write
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml \
  up -d --no-deps --force-recreate trip driver matching
```

Migrations only move forward; an older binary on a newer schema is not guaranteed to
work, so always back up before updating. Changing `IDENTITY_AUTH_SIGNING_KEY`
invalidates every access/refresh/service token: do it in a maintenance window and
recreate all services.

## 7. Troubleshooting

| Symptom | Cause | Fix |
|---|---|---|
| `bind: address already in use` | Another project holds the port | Stop that project or change `*_PORT`; do not change the project name |
| Trip does not start, log "Payment:Sandbox:Enabled requires Payment:Sandbox:Secret" | `PAYMENT_SANDBOX_SECRET` is missing | Add it to `.env`, `up -d trip` |
| Matching logs 401, no offers | Service tokens expired | Mint new ones (section 3.2), recreate `trip driver matching` |
| The app shows "Chưa tải được quyền tài xế" (Driver access could not be loaded) | The row in `driver_db` is missing | `seed-demo.ps1 -DriverId '<email>'`, reopen the app |
| The Driver is online but gets no offers | Location older than 60 s, outside the radius, or Redis lost its GEO data | Check GPS; wait for the projection repair (≤ 60 s) or go offline and online again |
| `DRIVER_SESSION_INVALID` | The Driver session was rotated (a bot/another app on the same account) | Use one client per account; sign in again |
| The app cannot draw the route and the Gateway returns `503 ROUTING_UNAVAILABLE` / `ROUTING_NOT_CONFIGURED`; in Production quotes return `503 ROUTE_UNAVAILABLE` | Valhalla is not running or its URL is wrong (the integration stack runs Trip in Development, so quotes fall back to straight-line distance) | `start-valhalla.ps1 -Status`; check `VALHALLA_BASE_URL` |
| The tunnel returns 502 | Docker/WSL stopped | Run `start-demo.ps1` again (the script keeps the WSL session alive) |
| Caddy fails on `server-chain.crt` | Internal TLS files are missing | Run the installer, or create `${TOI_TLS_DIR}/caddy/*` and `trust/ca-bundle.crt` |
| Payment `/health/ready` returns 503 in Production | The schema was not applied | Section 6.3 |
| Identity returns 404 for every `/auth` route | Identity production mode is off or a variable is missing | Check `IDENTITY_*` |
| Let's Encrypt fails | Wrong DNS, 80/443 blocked, rate limit | Check DNS/Security List; read the Caddy log |

To check Redis GEO, `docker exec <redis> redis-cli TYPE driver:candidates` must
return `zset`, and the set must contain the online driver. Do not delete the
`pgdata` volume to "fix" a problem; run a restore drill first.

## 8. Operational security

- `.gitignore` excludes `.env`, `.env.*` (except the examples), `*.jks`,
  `*.keystore`, `keystore.properties`, `google-services.json`,
  `service-account*.json`, `*.pem`, `*.key`, `*.p12` and `*.pfx`. Before committing,
  run `bash scripts/security/scan-secrets.sh` and check `git status`.
- Rotate a leaked secret immediately (database password, signing key, service token,
  FCM key); deleting the file from a commit is not enough.
- Each service uses its own database role, never the superuser. Only Caddy publishes
  ports; never publish PostgreSQL/Redis/RabbitMQ/Valhalla for debugging.
- Never log tokens, passwords, PINs or FCM tokens; mask PII (email, phone number,
  coordinates) before sharing logs.
- Rotation: Trip/Driver/Matching service tokens every 90 days (mint again, recreate
  the 3 services); `IDENTITY_AUTH_SIGNING_KEY`, admin key, MFA key,
  database/RabbitMQ passwords and the FCM service account when a leak is suspected;
  never rotate the APK signing key without a plan.
