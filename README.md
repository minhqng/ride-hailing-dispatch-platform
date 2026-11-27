# TỚI — Ride-Hailing & Dispatch Platform

TỚI is a two-sided ride-hailing pilot for Hà Nội: **one Android APK** for Rider
and Driver on a **.NET 10 multi-service backend** (Gateway, Identity, Driver,
Trip, Matching, Payment, Notification) with PostgreSQL, Redis, RabbitMQ and
self-hosted Valhalla. The server owns the trip FSM, fare lock, assignment,
payment authorization and pickup PIN; the app sends commands and renders
canonical state. Cash-first, targeting a zero-cost single host.

## Status

> **Pilot, not commercial production.** Current `main`; pilot release tag:
> `v1.2.1-pilot` —
> https://github.com/minhqng/ride-hailing-dispatch-platform/releases/tag/v1.2.1-pilot
>
> - **Verified:** API E2E **56/56 PASS** on the local integration stack;
>   driver-bot E2E **PASS** on multiple runs (offer → accept → arrive → PIN →
>   start → movement → complete → receipt).
> - **Not verified:** full two-device, no-adb E2E on the release APK is
>   **NOT_RUN**. Payment is a **simulator**. Rescue/replacement transport is
>   **disabled** (default deny).
>
> The demo gate is still **NO-GO** until the P0 items in
> [09 — Status, roadmap and decisions](docs/09-status-roadmap-and-decisions.md)
> close; do not turn these receipts into a production claim.

## What works

- **Auth:** register/login/refresh rotation (15 min access, 30 day refresh),
  logout/revocation, five-failure lockout, and the `driverApproved` 403 gate.
- **Pricing P1/P2:** `p1-v1` VND table, `quote-v2` five-minute lock with route
  hash, promos (`TOI20`, `XEMAY15`), surge, 8% VAT, 20% commission, breakdowns.
- **Membership:** BRONZE → SILVER → GOLD → PLATINUM on a rolling 30-day window,
  3/5/8% discounts, config-only GOLD override, rider card with progress.
- **Trip lifecycle and PIN:** idempotent create, progressive matching, offer
  accept/reject/expire, arrived, six-digit PIN with lockout, guarded start,
  complete, pre-start cancel, receipt/rating, SSE + polling.
- **Chat:** two-way trip chat with 2-second polling, idempotent
  `clientMessageId`, read receipts/unread counts, and closed chat at terminal.
- **Map, GPS and OSM:** MapLibre + OpenFreeMap, real device location, Nominatim
  search limited to Việt Nam, Valhalla routes, driver dot; no fabricated points.
- **Driver profile and earnings:** approval, vehicle profile, foreground
  location service, session recovery, gross/tip/total and daily aggregates.
- **Zero-cost deploy:** 12-service compose bundle with Caddy, DuckDNS/Cloudflare
  Tunnel and backup/restore; config-validated, no production first boot yet.

## Architecture

```text
ANDROID APP (one APK)                    BACKEND (.NET 10, independent services)
Rider graph / Driver graph               Gateway · Identity · Driver
Compose · UDF · StateFlow                Trip/Saga(+PIN) · Matching(+Redis GEO)
recovery IDs · no local authority        Payment(simulator) · Notification worker
        │ HTTPS                                 PostgreSQL (per-service DBs)
        └──────────── Gateway ────────────────  RabbitMQ · Redis · OTel
```

- Android modules: `:app` → `:presentation` + `:data` + `:domain` (`:domain` is
  pure Kotlin).
- Backend deployables: Gateway, Identity, Driver, Trip, Matching, Payment,
  Notification; PostgreSQL per service, Redis as the GEO projection, RabbitMQ
  outbox/inbox, Caddy at the production edge.
- Authority rule: Android sends commands and renders state; FCM/SSE/map/deeplink
  are hints followed by refetch. Timeout is `UNKNOWN`, not `FAILED`; missing
  configuration or credentials fail closed.

## Repository layout

- `android/` — single-APK Kotlin/Compose app (`:app`, `:presentation`, `:data`, `:domain`).
- `backend/` — .NET 10 services, workers, building blocks and tests.
- `deploy/` — zero-cost production compose, Caddy and install/backup/restore.
- `infra/` — PostgreSQL init, integration helpers, OTel/Grafana/Prometheus, Valhalla.
- `scripts/` — local stack, seeding, driver bot, API E2E and deploy utilities.
- `docs/` — contracts `00`–`05D`, pilot docs `06`–`10` (including the handoff).
- `evidence/` — receipts, artifacts and review checklists from earlier milestones.
- `ios/` — SwiftUI/Live Activity scaffold; not built or signed.
- `plans/` — delivery work plans and review journals.
- `.github/` — PR/issue templates and CI workflows (Actions is billing-blocked).

## Quick start

Prerequisites: Docker Engine + Compose, Python 3.9+ for the API E2E, and Android
Studio 2026.1.4+ (or JDK 17 + Android SDK `platforms;android-36`). Copy
`.env.example` to `.env` and fill local-only values; the integration overlay also
needs freshly minted service tokens (`docs/08` §2.4 and §6.4).

```bash
docker compose -p ride-hailing-mobile-integration \
  -f compose.yaml -f compose.integration.yaml up -d
```

Gateway: `http://127.0.0.1:8090` (`GATEWAY_PORT`). Identity `:8081`, Driver
`:8082`, Trip `:8083`, Matching `:8084`, Payment `:8085`. Health:
`/health/live` and `/health/ready`, e.g.
`curl -fsS http://127.0.0.1:8090/health/ready`.

Build the pilot APK with both endpoint properties (the emulator default is
`10.0.2.2`; physical devices need the real host):

```powershell
cd android
.\gradlew.bat :app:assembleRelease `
  -PgatewayBaseUrl=https://<gateway-host>/ `
  -PidentityBaseUrl=https://<identity-host>/
```

Output: `android/app/build/outputs/apk/release/app-release.apk`. Signing uses the
untracked `android/keystore.properties`; run `apksigner verify` before shipping.

Run the API E2E after setting the `E2E_*` variables, including a Driver JWT that
carries the Driver session claims:

```powershell
python scripts/e2e/toi_pilot_e2e.py
```

The full variable list is in
[docs/08 — Operations, testing and release](docs/08-operations-testing-and-release.md)
§4.2 and [scripts/e2e/README.md](scripts/e2e/README.md). Never commit credentials
or tunnel URLs. A healthy run ends **56/56 PASS** and restores the Driver to
OFFLINE.

## Verified vs not verified

| Area | Status | Evidence / note |
| --- | --- | --- |
| API E2E lifecycle | **PASS 56/56** | Local integration stack, 2026-11-27 |
| Driver bot, normal mode | **PASS, multiple runs** | Offer → accept → arrive → PIN → start → movement → complete → receipt |
| Release APK `v1.2.1-pilot` | **Published** | Pilot tag and release asset; no two-device rerun |
| Full two-device, no-adb E2E | **NOT_RUN** | No on-device receipt on the release APK |
| Rescue / replacement round | **Not enabled** | Default-deny; live replacement offer unproven |
| Payment | **Simulator only** | No real money, refund or chargeback |
| FCM backend-origin display | **Partial** | Client/token lifecycle exists; data-only delivery/display unproven |
| Zero-cost production first boot | **Not receipted** | Compose + Caddy config validated only |

## Known limitations

- **Cash/manual payment is incomplete.** No `CASH_COLLECTED` or admin mark-PAID;
  the receipt's charged line is not proof cash was collected, and earnings are
  projections.
- **Rescue is disabled.** An unable-to-pickup command can reach `RECOVERING`, but
  replacement transport needs flags and a worker the running stack does not enable.
- **Missing product surfaces:** KYC, payout/ledger, masked or in-app calling,
  scheduled rides, multi-stop trips, saved places and a notification center.
- **FCM is partial.** Push is a hint only; backend-origin data-only display,
  deep links, token refresh wiring and a production Firebase project are open.
- **Driver app needs a fresh GPS fix.** Go-online rejects stale fixes and Matching
  drops locations older than 60 seconds; one Driver client per account, never
  bot and app together.
- **The quick-tunnel endpoint is build-time.** The URL is baked into the APK;
  restarting `cloudflared` requires a rebuild, so use a named tunnel or domain for
  anything durable.
- **CI is billing-blocked** on GitHub Actions and `main` is unprotected; review
  and merge currently rely on local receipts.

## Docs

- [Docs index and reading order](docs/README.md). Core pilot docs:
  [06 — Architecture](docs/06-architecture-and-technology.md),
  [07 — Features and flows](docs/07-product-features-and-flows.md),
  [08 — Operations, testing and release](docs/08-operations-testing-and-release.md),
  [09 — Status, roadmap and decisions](docs/09-status-roadmap-and-decisions.md),
  [10 — Handoff](docs/10-HANDOFF.md).
- Contracts: [00 — Product scope and flows](docs/00-product-scope-flows.md) ·
  [01 — Trip/matching safety](docs/01-trip-matching-safety-contract.md) ·
  [02 — Architecture and engineering](docs/02-architecture-engineering.md) ·
  [03 — Verification and demo](docs/03-verification-demo.md) ·
  [04 — Team execution plan](docs/04-team-execution-plan.md) ·
  [05A — Rider/Trip](docs/05A-member-a-rider-trip-workflow.md) ·
  [05B — Matching/live mobility](docs/05B-member-b-matching-live-mobility.md) ·
  [05C — Trust/platform](docs/05C-member-c-trust-closure-platform.md) ·
  [05D — Driver location/Android](docs/05D-member-d-driver-location-android.md)
- [Decision log](docs/DECISION-LOG.md) and
  [v1.2.1-pilot release notes](docs/RELEASE-NOTES-v1.2.1-pilot.md)

## Contributing

Read [CONTRIBUTING.md](CONTRIBUTING.md): keep branches short-lived; state the
affected flow, invariant/authority owner, unknown outcome and evidence; respect
shared-file owners (`libs.versions.toml` → D; `Directory.Packages.props`,
`compose.yaml`, `infra/` → C). Actions is billing-blocked; merges rely on local
receipts and manual review.
