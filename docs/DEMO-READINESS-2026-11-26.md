# Demo readiness audit - 2026-11-26

Scope: TỚI Android v2 demo, production Android app, backend ride lifecycle,
self-hosted Valhalla, iOS scaffold. This is a readiness check, not a release
claim.

## Status update (2026-11-27, post-merge)

This block supersedes the audit verdict below. The remaining sections are kept
as the 2026-11-26 snapshot plus dated updates.

Merged on `main` since the audit:

- Login redesign; `:app:assembleDebug` recorded in the audit.
- Android FCM client and installation token register/unregister lifecycle.
  The client is proven only for topic delivery (v1 send 200, notification
  displayed on two devices); the lifecycle wiring has no recorded run.
- Notification service-account auth. Unit tests use fake credentials/HTTP; no
  live Google/FCM call was made.
- Read-only `POST /quotes` (backend-only; Android not wired; CreateRide
  unchanged; not a price lock).
- Gateway Valhalla routing proxy with auth, cache and 7 s timeout. Tests were
  added; Android cutover and live gateway-mode E2E are pending.
- TỚI UI polish; no separate build receipt recorded.

Status vocabulary: **merged** = code on `main`; **build/unit** = a recorded
local build/unit run; **E2E** = separate devices against the real backend.

| Track | Merged | Build/unit evidence | Device/backend E2E |
| --- | --- | --- | --- |
| TỚI v2 debug UI + backend mode | yes | `assembleDebug` for login; older v1.1.0 suites | **not proven** |
| Two-device ride (create→…→complete) | n/a | API-level path in the earlier audit | **not proven** |
| FCM client (topic delivery) | yes | send 200 + 2 devices displayed | client-only, not backend-origin |
| FCM token lifecycle | yes | code wired | **not validated** |
| Notification service-account auth | yes | fake-credential unit tests | **pending** |
| Fare quote | backend only | tests added, no consolidated pass receipt | Android not wired |
| Gateway routing proxy | yes | tests added | **no live E2E**; Android cutover in progress |
| Production Identity | in progress | not recorded | no |
| iOS | scaffold | not compiled | no (skipped) |

**Bottom line:** no real 2-device/backend ride E2E, no backend-origin FCM
delivery and no production Identity acceptance exist at doc time. Do not claim
backend parity. For the shortest evidence path see the root `README.md`
(“Fastest path to trustworthy demo evidence”).

## Verdict (2026-11-26 audit snapshot)

At the original audit there were two separate products in this branch:

1. **TỚI v2 UI demo** - `ToiDemoActivity` (debug). 16 screens, real map,
   animations, Dynamic Island-style pill, rider + driver flows. At audit time
   its state was local/synthetic and it did **not** call the ride backend.
2. **Production app + backend** - real Trip/Driver/Matching/Payment authority
   with the previous (v1) UI. The canonical ride lifecycle is implemented; at
   audit time the new TỚI UI was not wired to it.

The debug UI now has a backend mode, but no artifact has a recorded on-device
ride E2E. Demo them as two tracks and say so explicitly.

## Ready

- Android UI demo: rider home, search, booking, matching (found animation),
  active trip + expandable island, receipt, history, promotions, account;
  driver home, offer, pickup, in-trip, receipt, trips, income, account.
- Real map + route: MapLibre/OpenFreeMap; Valhalla route now wired into the
  demo with a bundled fallback polyline.
- Valhalla self-hosted: Vietnam OSM tiles built (4m18s, 1.1 GB). Verified
  route Hồ Hoàn Kiếm → Lotte Center 4.913 km / 341 s; matrix driver → pickup
  2.082 km / 194 s; `trace_route` available.
- Backend core lifecycle: create ride, progressive matching, driver offer
  accept/reject, reservation, pickup challenge PIN, start/complete, cancel,
  unable-to-pickup rescue, payment authorization/capture/void worker.
- Production app data layer: real Trip/Driver APIs, recovery, PIN, offer
  accept/reject, lifecycle commands.
- Prior evidence: backend 1168/1177 (9 Windows `/bin/sh` child-process
  failures only); Android JVM 763/763; presentation connected 197/197; app
  connected 6/6 at the v1.1.0 baseline.
- iOS: SwiftUI + ActivityKit/Live Activity + Dynamic Island scaffold, XcodeGen
  and Codemagic config. Not compiled or signed.

## Missing / blockers at audit time

### P0 - will change the demo story

1. **Core backend mode is implemented; product parity is not.** The v2 demo
   now calls CreateRide/active/offer/accept/PIN/start/complete when tokens are
   injected, but the UI has not been exercised on a device. Production app still
   uses the v1 UI. Do not claim full backend parity.
2. **Backend product gaps vs the new UI.**
   - `POST /rides` accepts pickup/dropoff only. No vehicle tier (Xe máy/Ô tô/Xe
     lớn), no payment-method selection, no promo.
   - `POST /quotes` now exists, but it is a read-only backend preview: Android
     is not wired, `quoteId` is not accepted by CreateRide, and the fare is
     still frozen fresh inside CreateRide. It is not a price lock.
   - No rating, receipt HTTP endpoint, trip-history list, driver earnings or
     promotions API.
   - Payment is a message worker/simulator.
   - No public nearby-driver API; discovery is internal to matching
     (nearby work is in progress and not claimed).
3. **Live two-device journey is not proven.** The integration stack was stopped
   at audit time, and the FCM notification smoke test on two devices did not
   exercise the ride flow. A real rider+driver demo needs the integration
   compose profile and a local `.env` on two devices/emulators.
4. **`.env` is not committed.** The integration profile requires DB passwords
   plus `INTEGRATION_AUTH_SIGNING_KEY`; provision it locally before the demo.
5. **No realtime channel.** No WebSocket/SSE. The Android FCM client is wired
   and smoke-tested on both test devices, but it is debug/demo scope:
   backend-origin delivery is pending and the merged token register/unregister
   lifecycle has not been validated live. Assignment changes still rely on
   polling/recovery, which is risky for a live two-phone demo.
6. **Valhalla routing is mid-cutover.** The Gateway now proxies authenticated
   `/routing/route`, `/sources_to_targets` and `/trace_route` with cache and a
    7 s deadline. The demo's Gateway token hand-off and live gateway-mode E2E
   are still being verified; until accepted, Gateway mode fails closed to the
   bundled polyline. There is no rate limiting/quota, and `:8002` must not be
   exposed publicly.
7. **iOS cannot be built here.** Windows has no Xcode; GitHub Actions macOS is
   billing-blocked; Codemagic needs an account. Unsigned IPA still needs
   Sideloadly/Apple ID; true Dynamic Island needs iPhone 14 Pro+ on iOS 17+.

### P1 - quality/safety gaps

- New demo lacks backend semantics: DRIVER_RESERVED vs DRIVER_ACCEPTED,
  READY_TO_START, payment authorization, PIN verification, Ride Rescue.
- Driver "arrived" is a UI-only phase; the canonical start requires a PIN.
- Production Identity is in progress, not accepted; dev login still uses a
  local demo identity. The FCM client and token register/unregister wiring are
  merged, but the lifecycle is not validated live and backend-origin delivery
  is pending.
- New UI has no connected tests or TalkBack walkthrough. W15/Baseline Profile
  work is optional and non-blocking; no performance evidence is claimed or
  required for this pass.
- CI billing blocks macOS/standard runners; only local receipts are available.

## Recommended demo plan

**Track A - product/UI (4-5 min, reliable)**
Home → search → booking (real Valhalla route) → matching/found → active trip
(expand the island) → receipt; switch role → driver home → offer → pickup →
in-trip → receipt. Say: "Dữ liệu chuyến đang là demo state; bản production dùng
backend thật."

**Track B - backend proof (4-5 min, separate)**
Use the production app or an API harness: driver online/location → rider
CreateRide → matching → offer accept → pickup PIN → start → complete, plus one
rescue/cancel scene if two devices are available. Show backend health/logs and
the Valhalla route/matrix curls.

If only one device is available, do not fake a two-phone journey. Show Track A
plus a recorded/API Track B and state the limitation.

## Morning checklist

- Start WSL Docker (`wsl -d CodexDocker -u root -- sh -lc "true"`), then
  `docker ps`; keep the distro alive for Valhalla.
- Start Valhalla: `docker start toi-valhalla` or
  `docker compose -f infra/routing/valhalla/compose.yaml up -d`; check
  `http://localhost:8002/status`.
- Restore/rotate `.env`; start the integration profile with the documented
  `docker compose -p ride-hailing-mobile-integration ... up -d` command.
- Build/install the debug APK; launch demo screens with
  `--es screen home|search|booking|trip|driver|driver-offer|...`.
- Test flight mode once: Valhalla down → demo must keep the fallback polyline;
  map tiles unavailable → map fallback must not crash.
- Reset demo by force-stopping `dev.ridehailing.mobile`.

## Backend audit addendum (deep pass)

Confirmed service map: Gateway 8080, Identity 8081, Driver 8082, Trip 8083,
Matching 8084, Payment 8085, Notification 8086 (opt-in). At audit time Gateway
proxied `/rides`, `/driver/**` and `/driver-offers/current`
(`Gateway/MobileAuthorityRoutes.cs`); the post-audit routing proxy adds
`/routing/route`, `/routing/sources_to_targets` and `/routing/trace_route`.
Notifications are not proxied.

Canonical Trip states: `Matching → DriverReserved → DriverAccepted →
ReadyToStart → InProgress → Completed`, plus `Recovering`, `Cancelled`,
`MatchFailed`. There is no `Arrived` state; arrival is location/UX only.

Additional blockers found:

1. **Identity is not in the integration overlay.** It must be started/overridden
   manually; otherwise there is no demo login/token issue path.
2. **Driver seed + session claims are required.** Without a `drivers` row and a
   Driver JWT containing `driver-session-epoch`/`driver-session-id`, go-online,
   accept, start and PIN return 403.
3. **Offer TTL is 30 s.** With one driver it expires mid-demo and rematches to
   failure. Set `DriverOffer__TtlSeconds=300` on Trip and Driver for the demo.
4. **No accepted deterministic seed/reset command.** Driver rows were inserted
   manually at audit time. A bootstrap script is now on `main`, but clean-volume
   acceptance is not recorded; seed/reset remains in progress and is not claimed.
5. **No device-level full E2E** (Rider create → offer → accept → PIN → start →
   complete). The late-night update below records an API-level run only. The last
   full backend suite run was 1168/1177 with 9 Windows-only `/bin/sh` failures; a
   fresh v1.1.0 Docker run was not executed in this audit.
6. **Payment/receipt is simulated.** Payment is a broker worker with
   AUTHORIZED/CAPTURED/VOIDED states; there is no rider receipt HTTP endpoint.
7. **No backend source** for history list, rating, driver income, vehicle/tier,
   payment method, promo/tip or nearby-driver map. Those TỚI screens remain
   local demo data.
8. **Valhalla was stopped at audit time** because the WSL distro/dockerd exited.
   Restart the distro/dockerd and container before the demo; verify
   `http://localhost:8002/status`. The repo compose now bind-mounts `./data`,
   matching the build README.

## Test status used for this audit

- Android v2 routing slice: 6/6 JVM tests, `assembleDebug` pass.
- Valhalla: tiles built, route 4.913 km / 341 s, matrix 2.082 km / 194 s.
- Earlier integrated baseline: Android JVM 763/763, presentation connected
  197/197, app connected 6/6.
- Backend full suite: 1168/1177 on the latest recorded Docker run (9 Windows
  `/bin/sh` failures); not rerun end-to-end in this audit.
- iOS: scaffold only; no compile/sign/device install.

Post-merge note (2026-11-27): the rows above are the last recorded baselines.
Unit/contract tests were added for the fare quote, Gateway routing and FCM
service-account auth, but no consolidated post-merge Android/backend run is
recorded here. Do not read v1.1.0 receipts as coverage for the merged changes.

## Implementation update (late night)

Since the original audit:

- **Core backend mode implemented for UI v2.** `ToiDemoActivity` accepts
  `gateway/riderToken/driverToken/driverId/driverSessionEpoch/driverSessionId`;
  without tokens it stays local. See `docs/TOI-BACKEND-MODE.md`.
- Live path wired: create ride, active polling, cancel, offer, accept, pickup
  PIN read/verify, start, complete, go online/offline.
- Backend E2E proven by API at that time: create → reserve → accept → PIN
  verify → start → complete, including `isPaymentAuthorized=true`. This is
  API-level only; it was not rerun at doc time and does not satisfy the
  on-device or two-device items.
- Local UI coherence extended: trip records now carry payment method, tip,
  rating and discount; cancelled rides enter history; rider feedback updates
  driver receipt/income/aggregate; demo session reset added.
- Tests: presentation JVM suite passes, including 17 backend mapping/fallback/
  PIN tests; `:app:assembleDebug` passes.

Still open at that point: service tier/payment method/promo fields in CreateRide,
rating/receipt/history-list/earnings APIs, canonical Arrived, nearby API,
realtime channel, routing gateway, production identity, FCM
backend/registration, 2-device rehearsal, iOS build/signing. The backend UI mode
has not been exercised on-device. Post-audit follow-up: the read-only quote and
the Gateway routing proxy are now merged, but the Android wiring/cutover and the
FCM backend-origin smoke test are not.

## Implementation update (2026-11-27: login + FCM)

- **Login redesign delivered** (`6cfc365`): full-screen `toi_login_bg` photo
  backdrop with navy gradient, large TỚI wordmark, white banking/super-app form
  card and CTA. The old route illustration card was removed in the follow-up
  cleanup; status-bar icon handling and the IME-safe scroll layout remain.
  `:app:assembleDebug` passes. Login behavior is unchanged (local demo
  identity); this is UI delivery, not identity/backend parity.
- **Android FCM client delivered** (`721e138`): Firebase project
  `ride-hailing-5451b`, untracked `google-services.json`, messaging service,
  `toi_updates` channel and debug topic. FCM v1 send returned 200; notification
  records posted on Xiaomi 2211133C and Samsung SM-X110.
- **FCM token lifecycle wired** (`f5444ca`): register on authenticated
  start/login, unregister on session end; wiring only, no run receipt recorded.
- **Notification service-account auth** (`3b6496c`): the worker can mint FCM
  tokens from a mounted service-account JSON (fallback: rotated access-token
  file). Unit tests use fake credentials/HTTP; no live backend-origin send was
  made.
- **Still open for FCM:** `compose.notification.yaml` bring-up, backend-origin
  send smoke test, live token registration/unregistration validation, deep-link
  routing and a production Firebase project. The two-device notification smoke
  test is not a two-device ride E2E.
