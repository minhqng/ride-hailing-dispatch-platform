# Ride-Hailing & Dispatch Platform

> **Current `main` (2026-11-27, post-merge):** the v1.1.0 production baseline is
> intact, and `main` additionally contains the **TỚI v2 debug demo**, a
> **backend-backed demo mode** wired to real Trip/Driver services, a
> **self-hosted Valhalla** setup plus a **Gateway routing proxy**, and an **iOS
> SwiftUI + Live Activity scaffold**. Today's merges also include the **login
> redesign**, **Android FCM client/token lifecycle**, **Notification
> service-account auth**, a **read-only fare quote** and **TỚI UI polish**.
>
> Status is deliberately split, and merged code is not E2E evidence:
>
> - **Merged code:** the items above; the demo remains debug-only and does not
>   change production APIs, release manifests or business authority.
> - **Build/unit evidence:** recorded for the login `assembleDebug` and the
>   v1.1.0 baselines. Quote/routing/FCM tests were added; no consolidated
>   post-merge run is recorded here.
> - **Real 2-device/backend ride E2E:** **not proven**. Only an earlier API-level
>   path is recorded.
> - **FCM backend-origin delivery:** **pending** (the two-device topic test
>   proves client rendering only).
> - **Production identity:** **in progress**, not accepted.
> - **iOS:** **skipped** (not built or signed).
>
> Backend product parity (tier/payment/promo, rating/receipt/history/earnings,
> Arrived, nearby, realtime), the Android routing cutover and demo bootstrap
> acceptance remain open. See `docs/DEMO-READINESS-2026-11-26.md`,
> `docs/TOI-BACKEND-MODE.md` and `docs/BACKLOG.md`.

> **v1.1.0 release (tag `v1.1.0`; tested code `e9a0d7a`).** v1.1.0 adds twelve integration
> commits above `v1.0.0` (`ba89548`): a Development-only identity demo,
> server-authoritative current-offer/reject/expiry with the real Android offer
> repository and UI actions, an FCM device-token registrar plus push-token
> coordinator, and R8/IME release fixes. Android JVM, backend build, Identity,
> Offer policy/sweeper, FCM registrar/coordinator, R8 startup, landscape IME
> and the v1.1.0 connected suites pass locally (presentation **197/197**,
> app **6/6**; receipts in `docs/INTEGRATION-2026-11-26-V1.1.0.md`). This is
> **not** a production or Core Gate claim: at v1.1.0, live authenticated
> two-device acceptance, production identity credentials, the Android FCM
> client, full R8 runtime acceptance and manual TalkBack were open (see **Open
> gates** and `docs/INTEGRATION-2026-11-26-V1.1.0.md`). v1.1.0 supersedes
> `v1.0.0`.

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
  backend proofs; server-authoritative current-offer/Reject/expiry wire with the
  Android `RealDriverOfferRepository`, UI reject/expire actions and a bounded
  abandoned-offer sweeper (production identity/credentials remain open).
- Development-only identity demo: backend Identity login/session/logout and
  Android dev auth/credential wiring, enabled only in debug (not production).
- FCM device-token registrar and idempotent push-token registration coordinator,
  wired to register on authenticated start/login and unregister on session end;
  the debug Android Firebase client/config is supplied locally (untracked).
- Read-only `POST /quotes` in Trip: preview fare/distance/ETA using the same
  P0 policy as CreateRide. Backend-only; Android is not wired, `quoteId` is not
  accepted by CreateRide, and the quote is not a price lock.
- Gateway Valhalla proxy for authenticated `/routing/route`,
  `/routing/sources_to_targets` and `/routing/trace_route`, with canonical
  request caching and a 7 s deadline. Gateway mode needs the demo's session
  token; that hand-off and live gateway verification are still in progress, and
  without them routing falls back to the bundled polyline. No rate
  limiting/quota is implemented.
- Notification service-account auth: `IFcmAccessTokenProvider` mints and caches
  a Firebase-scoped token from a mounted service-account JSON (rotated
  access-token file remains the fallback). Live backend-origin delivery is
  unproven.
- Login landscape IME fix: the submit action is an IME-aware bottom bar and
  remains reachable above the keyboard.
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

These rows are the **v1.1.0 baseline**, not a rerun of the post-merge changes.
The fare quote, Gateway routing and FCM service-account slices added tests, but
no consolidated post-merge Android/backend receipt is recorded in these docs.

| Gate | Result |
| --- | --- |
| Android JVM (`domain + data + presentation + app`) | **802/802 pass**, 0 failures (app 28, data 246, domain 62, presentation 466) |
| Presentation connected (API 36, 1080×1920@420) | **197/197 pass** on v1.1.0, head `e9a0d7a`, receipt `20261126T120823Z-4c1b92b2` |
| App connected (FGS fencing + real resize) | **6/6 pass** on v1.1.0, head `e9a0d7a`, receipt `20261126T121330Z-99170fd4` |
| Backend `RideHailing.Backend.slnx -c Release` | **Build succeeded, 0 errors** (17 existing warnings) |
| Identity development demo | **10/10 tests** |
| Offer policy + expiry sweeper / FCM registrar + coordinator | **10/10 / 13/13 tests** |
| R8 release startup (v1.1.0, test-signed) | **PASS** — COLD 591/531/604 ms, PID alive, 0 FATAL |
| Landscape IME (v1.1.0) | release **PASS 2/2**, `Sign In` above the IME |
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

### Development identity demo (debug only)

The Identity service exposes a demo login only when the host environment is
`Development` and the demo flag/password are configured. It is not a production
issuer; sessions are process-memory and restart-invalidated.

```powershell
$env:ASPNETCORE_ENVIRONMENT = "Development"
$env:Authentication__Issuer = "ride-hailing-development"
$env:Authentication__Audience = "ride-hailing-api"
$env:Authentication__SigningKey = "<at least 32 random bytes>"
$env:Identity__DevelopmentDemo__Enabled = "true"
$env:Identity__DevelopmentDemo__DemoPassword = "ride-demo-local"
dotnet run --project backend/src/Services/Identity/Identity.csproj --urls http://127.0.0.1:8081
```

> **Local demo only.** The `ride-hailing-development` issuer, `ride-hailing-api`
> audience and password `ride-demo-local` are demo values. Never use them in
> production, never expose this issuer outside a local `Development` host, and
> never reuse the password or signing key anywhere else.

Demo accounts are `rider-demo` (Rider) and `driver-demo` (Driver). Android debug
builds can use the demo through `BuildConfig.IDENTITY_DEMO_PASSWORD` from an
untracked local property.

For the full local demo stack, layer the commit-ready demo overlay on the
integration overlay (the untracked `.env` `INTEGRATION_AUTH_*` values and minted
service tokens described in `infra/integration/README.md` are required):

```bash
docker compose -p ride-hailing-mobile-integration \
  -f compose.yaml -f compose.integration.yaml -f compose.demo.yaml \
  up -d --build postgres redis rabbitmq identity gateway trip driver matching
```

Identity receives `INTEGRATION_AUTH_ISSUER`, `INTEGRATION_AUTH_AUDIENCE` and
`INTEGRATION_AUTH_SIGNING_KEY` from `.env`; the overlay fixes the demo password
to `ride-demo-local` and enables the demo only in `Development`. An Android
**debug** build is required; release builds keep the fail-closed repository.
This is a local demo, not E2E evidence. See `docs/identity-demo.md` for the
contract, overlay details and teardown.

## Fastest path to trustworthy demo evidence

1. **Bootstrap.** Provision the untracked `.env` (`INTEGRATION_AUTH_*`), start
   the integration stack and Valhalla, seed the driver and build the debug APK.
   A bootstrap script is on `main` (`scripts/demo/toi-backend-bootstrap.ps1`,
   documented in `docs/TOI-BACKEND-MODE.md`), but its clean-volume acceptance is
   still open, so treat it as convenience, not evidence.
2. **2-3-device E2E.** Rider and Driver on separate devices (a third observer
   device is optional): create → offer → accept → PIN → start → complete,
   without manual DB edits. Record the trip id, transitions and logs.
3. **FCM backend/token.** Bring up `compose.notification.yaml`, register a real
   installation token, trigger a Notification worker send and confirm delivery
   to the device. The topic smoke test is not this step.
4. **Connected tests.** Run the Android connected suites and the relevant
   backend test projects against the merged tree; record receipts instead of
   citing the v1.1.0 baseline.
5. **P1 parity.** Service tier/payment/promo in CreateRide, quote wiring (and any
   quote binding decision), rating/receipt/history/earnings, canonical Arrived,
   nearby, realtime, and the Android Gateway token hand-off/live routing check.

Do not skip from step 1 to a release or parity claim.

## Open gates (not claimed)

- **TỚI v2 backend demo on-device**: the debug UI backend mode is compile/unit
  tested; the create → offer → accept → PIN → start → complete path was proven
  at the API layer only. No on-device or two-device ride E2E is recorded.
- **TỚI v2 backend product parity**: service tier/payment/promo in CreateRide,
  rating/receipt/history/earnings APIs, canonical Arrived, nearby drivers and
  realtime are not implemented. The fare quote is backend-only (Android not
  wired, CreateRide does not bind it), and the Gateway routing proxy exists but
  live gateway verification (including the demo token hand-off) and rate
  limiting are open.
- **iOS**: SwiftUI/Live Activity scaffold only; no Xcode build, signing or
  Dynamic Island device proof. A Mac or cloud macOS account is required.
- **Core Gate / M0 / M2 / M3 / production release**: a live authenticated
  two-device journey (Offer → Accept → Pickup PIN → Start → Complete) has not
  been executed.
- **Production Identity/credentials**: in progress, not accepted. The debug-only
  demo is not a production issuer; production accounts, refresh, MFA and
  credential provisioning remain open.
- **FCM backend-origin/deep links**: the Android client, token lifecycle and
  Notification service-account auth are merged. Backend-origin delivery with a
  registered token, live registration/unregistration validation, deep-link
  routing and a production Firebase project remain open.
- **Full R8 runtime acceptance (issue #98)**: startup and the landscape-IME
  submit path are fixed; authenticated navigation, serialization/Retrofit/
  ViewModel, DataStore/session, notification/deeplink and live Offer/Trip paths
  remain unproven.
- **Manual TalkBack** full walkthrough; the release landscape-IME check now
  passes 2/2.
- **Integrated Docker/Testcontainers rerun** on the v1.1.0 tree; Docker is
  absent on the verification workstation. B's baseline evidence includes a
  10-project clean-clone Testcontainers run (2026-11-21); D query 7/7
  unit-level checks passed.
- **Non-blocking/optional:** W15 Baseline Profile runtime acceptance. It is not
  a gate for this demo/release pass, and no runtime acceptance is claimed.

The `v1.1.0` tag still supersedes `v1.0.0`.

## Documentation and evidence

- `docs/` - canonical contracts 00-05D (read in order; do not rewrite).
- `docs/03-verification-demo.md` - verification and milestone gates.
- `docs/DEMO-READINESS-2026-11-26.md` - TỚI v2 demo gap matrix and checklist.
- `docs/TOI-BACKEND-MODE.md` - run the v2 UI against real Trip/Driver tokens.
- `docs/TRIP-QUOTE.md` - read-only fare quote contract and its limits.
- `docs/fcm-client-plan.md` - FCM client/token lifecycle, backend-origin
  pending steps.
- `docs/AUDIT-2026-11-27.md` - documentation audit and stale-doc findings.
- `docs/BACKLOG.md` - remaining demo/backend/release work and acceptance criteria.
- `docs/UI-OVERHAUL-v1.2.md` - superseded navy/teal v1 shell (history only).
- `infra/routing/valhalla/README.md` - self-hosted route/matrix/map-matching.
- `ios/ToiDemo/README.md` - SwiftUI Live Activity scaffold; not built here.
- `docs/INTEGRATION-2026-11-26.md` - v1.0.0 integrated baseline, provenance notes and review boundary.
- `docs/INTEGRATION-2026-11-26-V1.1.0.md` - v1.1.0 identity/offer/FCM/IME integration baseline.
- `docs/RELEASE-NOTES-v1.1.0.md` - v1.1.0 release notes.
- `evidence/member-a/`, `evidence/member-c/`, `evidence/member-d/` - proof artifacts
  and review checklists.
- `evidence/member-d/phase2-regression-repair/review-findings.md` - D R-01-R-07 verdict.
- `CONTRIBUTING.md` - branch/review workflow.

## Team workflow

Short-lived feature branches, reviewed PRs, CI checks. Shared files have single
owners (`libs.versions.toml` → D, `Directory.Packages.props` + `compose.yaml` → C).
