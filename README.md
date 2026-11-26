# Ride-Hailing & Dispatch Platform

> **Integrated W12-W16 delivery candidate.** The A/B/C/D streams are merged on
> `main`. The Android, backend and evidence gates below were executed locally
> and on an API 36 emulator. This is **not** a production or Core Gate claim:
> live authenticated two-device acceptance, production Driver Offer/identity
> wiring, the Android FCM client, full R8 runtime acceptance and manual TalkBack
> remain open (see **Open gates** and `docs/INTEGRATION-2026-11-26.md`).

A two-sided Android ride-hailing application (one APK, Rider + Driver) built
around a complete ride lifecycle that stays coherent when drivers move, requests
race, matching expands, outcomes become unknown, events duplicate, an assigned
driver fails before pickup, and the Android process dies. The project optimizes
**mobile depth × two-sided interaction × explainable allocation × distributed
correctness × demonstrability**.

## Architecture

```text
ANDROID APP (one APK)                    BACKEND (.NET 10, independent services)
Rider graph / Driver graph               Gateway · Identity · Driver
Compose · UDF · StateFlow                Trip/Saga(+PIN) · Matching(+Redis GEO)
recovery IDs · no local authority        Payment(simulator) · Notification worker
        │ HTTPS                                 PostgreSQL (per-service DBs)
        └──────────── Gateway ────────────────  RabbitMQ · Redis · OTel
```

- Android modules: `:app` → `:presentation` + `:data` + `:domain` (`:domain` pure Kotlin).
- Backend deployables: Gateway, Identity, Driver, Trip, Matching, Payment, Notification.
- Authority rule: **Android sends commands and renders state; it never decides
  distributed business truth.** Signals (FCM, map, countdown, deeplink) are hints
  followed by authoritative refetch.

## Implemented surface (merged on `main`)

- Rider booking/active-trip UI, Driver home/offer/trip UI and the shared design system.
- Trip lifecycle with payment authorization, Pickup PIN challenge/verify/lockout,
  and an API Start guard that rejects unverified pickup with `412 PICKUP_VERIFICATION_REQUIRED`.
- Progressive matching, reservation identity fencing and rescue/replacement
  backend proofs; production Offer query/Reject/expiry remains an open B/D gate.
- Driver Accept transport with a durable reservation-scoped ledger, session
  fencing, explicit same-operation retry, and server-authoritative retirement of
  stale old-session operations (`POST /driver/runtime-operations/query`).
- Driver foreground location service, process-death/recreation recovery, explicit
  rotation, and doze/FGS boundary proofs.
- Platform reliability: Payment simulator/Saga/outbox, Notification delivery and
  failure isolation, OpenTelemetry/Grafana/Prometheus/Jaeger stack.
- Accessibility/adaptive evidence: Compose accessibility checks, contrast tokens,
  real OS resize/recreation identities.

## Verification (2026-11-26)

| Gate | Result |
| --- | --- |
| Android JVM (`domain + data + presentation + app`) | **763/763 pass**, 0 failures |
| Presentation connected (API 36, 1080×1920@420) | **197/197 pass** |
| App connected (FGS fencing + real resize) | **6/6 pass** |
| Backend `RideHailing.Backend.slnx -c Release` | **Build succeeded, 0 errors** |
| D R8 startup smoke (test-signed release APK) | **PASS** — COLD 1030 ms, PID alive, 0 FATAL |
| D server-authoritative operation query | **7/7 pure unit tests**; adapter 25/25, interaction 10/10 |

CI checks on pull requests are currently **billing-blocked** on GitHub Actions
(zero-step startup failures). Merges used the repository write permission; no
required ruleset blocks them. The local suites above are the executed evidence.
Raw receipts live under `android/build/test-receipts/` and the D evidence under
`evidence/member-d/phase2-regression-repair/`.

## Quick start

Prerequisites: Android Studio 2026.1.4+ (or JDK 17 + Android SDK
`platforms;android-36`), Docker Engine + Compose for the full backend stack, and
network access on first build.

```sh
# Android gates (no backend required)
cd android
./gradlew test lint :app:assembleDebug :app:assembleRelease

# Backend (requires Docker/Postgres/Redis/RabbitMQ)
cp .env.example .env      # local values only; never commit .env
docker compose config
docker compose up -d postgres redis rabbitmq
```

The Android app reaches the host via `10.0.2.2` on an emulator; physical devices
use an explicitly configured LAN/tunnel endpoint. Base URLs come from build
config/local properties, never hardcoded IPs.

## Open gates (not claimed)

- **Core Gate / M0 / M2 / M3 / production release**: a live authenticated
  two-device journey (Offer → Accept → Pickup PIN → Start → Complete) has not
  been executed.
- **Production Driver Offer on Android**: release wiring still binds
  `UnavailableDriverOfferRepository`; the B-owned offer query/reject/expiry wire
  is not mapped to the Android production repository.
- **Identity/credentials**: `NoOpRequestCredentialProvider` remains the default;
  a full identity platform is a C non-goal/external dependency.
- **Android FCM/deep-link client**: backend notification delivery exists; the
  Android Firebase client/deep-link routing is not integrated.
- **Full R8 runtime acceptance (issue #98)**: startup smoke PASS only;
  Rider/Driver navigation, authenticated serialization/Retrofit/ViewModel,
  DataStore/session, notification/deeplink and live Offer/Trip paths are not executed.
- **Manual TalkBack** and **landscape IME** full acceptance.
- **Docker/Testcontainers** backend integration suites (Docker absent on the
  verification workstation); B Matching 33/33 and D query 7/7 unit-level checks passed.
- **W15 performance/Baseline Profile** and a final integrated release tag; the
  integrated `v1.0.0` tag is created with this README.

## Documentation and evidence

- `docs/` — canonical contracts 00–05D (read in order; do not rewrite).
- `docs/03-verification-demo.md` — verification and milestone gates.
- `docs/INTEGRATION-2026-11-26.md` — integrated baseline, provenance notes and review boundary.
- `evidence/member-a/`, `evidence/member-c/`, `evidence/member-d/` — proof artifacts
  and review checklists.
- `evidence/member-d/phase2-regression-repair/review-findings.md` — D R-01–R-07 verdict.
- `CONTRIBUTING.md` — branch/review workflow.

## Team workflow

Short-lived feature branches, reviewed PRs, CI checks. Shared files have single
owners (`libs.versions.toml` → D, `Directory.Packages.props` + `compose.yaml` → C).
