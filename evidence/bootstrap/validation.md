# Bootstrap validation record — 2026-09-28

Toolchain: Studio Quail 2026.1.4 P1 · AGP 9.4.1 · Gradle 9.6.0 · JDK 17
toolchain · Kotlin 2.4.20 · Compose BOM 2026.09.00 · compileSdk 37¹ · targetSdk
36 · minSdk 26 · .NET 10.0.401 (SDK container) · postgres:18.6 ·
rabbitmq:4.3.6-management · redis:8.10.2.

¹ compileSdk 37 (not 36): required by Compose 1.12.1 AAR metadata via BOM
2026.09.00. targetSdk stays 36 = canonical API-36 runtime baseline.

## Android — all PASS

- A1 `./gradlew projects`: 4 modules discovered.
- A2 `:domain:test`: FoundationTest 1/1 green.
- A3: zero `import android` in `:domain`; `org.jetbrains.kotlin.android` absent
  (AGP built-in Kotlin).
- A4 `test`: `:domain` executes; `:data/:presentation/:app` NO-SOURCE
  (wiring proven, no fake assertions).
- A5 `lint`: zero errors. A6 `:app:assembleDebug`: `app-debug.apk`.
- A7 emulator (Pixel_8, API 35 image): install + launch + uiautomator dump
  contains "Ride-Hailing Mobile" and "repository foundation".
- A8: kotlin-stdlib resolves uniformly to 2.4.20; no mixed toolchain.

## Backend — all PASS

- B1 restore / B2 build Release: 0 warnings, 0 errors, 14 projects.
- B3 `dotnet test`: 13/13 (6× HealthTests live+ready, 1× worker host boot).
- No service→service ProjectReference (CI-grepped clean).
- B4: all 6 services live=200 ready=200 with correct `/info`;
  notification worker running with no ports; Redis PONG; RabbitMQ mgmt 200.
- B5 `docker compose config`: valid.
- B6: 6 roles × own-DB connect OK (`identity|driver|trip|matching|payment|notification`
  `_app` → `*_db`); cross-DB CONNECT denied in both directions (incl.
  `notification_app → trip_db` and `trip_app → notification_db`); no superuser
  material in app services. Proven from a clean volume via the committed
  `infra/postgres/init/01-roles.sh` (no business schemas/tables).
  Notification owns `notification_db` for delivery-attempt status + consumer
  dedup record (docs/02 §11–12, docs/05C W4/W9).

## Repository — all PASS

- R1: 8 canonical docs byte-identical to pre-bootstrap SHA-256 baseline
  (`docs/README.md` is the sole allowed addition).
- R2: no key material/keystores/`google-services.json` (hits are policy
  mentions in `.gitignore`/`CONTRIBUTING.md` only); `.env` gitignored.
- R3: README states "repository foundation / architecture scaffold" and
  claims no product behavior.

No business implementation exists anywhere (health/marker/screens only).
Tree left uncommitted for leader review.
