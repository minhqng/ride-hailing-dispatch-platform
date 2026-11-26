# Demo readiness audit - 2026-11-26

Scope: TỚI Android v2 demo, production Android app, backend ride lifecycle,
self-hosted Valhalla, iOS scaffold. This is a readiness check, not a release
claim.

## Verdict

There are two separate products in this branch:

1. **TỚI v2 UI demo** - `ToiDemoActivity` (debug). 16 screens, real map,
   animations, Dynamic Island-style pill, rider + driver flows. Its state is
   local/synthetic; it does **not** call the ride backend.
2. **Production app + backend** - real Trip/Driver/Matching/Payment authority
   with the previous (v1) UI. The canonical ride lifecycle is implemented, but
   the new TỚI UI is not wired to it.

No single artifact is currently both the polished UI and the real backend
journey. For tomorrow, demo them as two tracks and say so explicitly.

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

## Missing / blockers for tomorrow

### P0 - will change the demo story

1. **Core backend mode is implemented; product parity is not.** The v2 demo
   now calls CreateRide/active/offer/accept/PIN/start/complete when tokens are
   injected, but the UI has not been exercised on a device. Production app still
   uses the v1 UI. Do not claim full backend parity.
2. **Backend product gaps vs the new UI.**
   - `POST /rides` accepts pickup/dropoff only. No vehicle tier (Xe máy/Ô tô/Xe
     lớn), no payment-method selection, no promo.
   - No fare-quote endpoint; fare is frozen inside CreateRide.
   - No rating, receipt, trip-history list, driver earnings or promotions API.
   - Payment is a message worker/simulator; no rider receipt HTTP endpoint.
   - No public nearby-driver API; discovery is internal to matching.
3. **Live two-device journey is not proven.** The integration stack is
   currently stopped, and the FCM notification smoke test on two devices did
   not exercise the ride flow. A real rider+driver demo needs the integration
   compose profile and a local `.env` on two devices/emulators.
4. **`.env` is not committed.** The integration profile requires DB passwords
   plus `INTEGRATION_AUTH_SIGNING_KEY`; provision it locally before the demo.
5. **No realtime channel.** No WebSocket/SSE. The Android FCM client is wired
   and smoke-tested on both test devices, but it is debug/demo scope: no
   backend-origin delivery and no validated token registration yet. Assignment
   changes still rely on polling/recovery, which is risky for a live two-phone
   demo.
6. **Valhalla is direct-only.** Demo calls `10.0.2.2:8002`; no gateway proxy,
   auth, rate limit, cache or TLS. If WSL/dockerd stops, routing falls back to
   the bundled polyline.
7. **iOS cannot be built here.** Windows has no Xcode; GitHub Actions macOS is
   billing-blocked; Codemagic needs an account. Unsigned IPA still needs
   Sideloadly/Apple ID; true Dynamic Island needs iPhone 14 Pro+ on iOS 17+.

### P1 - quality/safety gaps

- New demo lacks backend semantics: DRIVER_RESERVED vs DRIVER_ACCEPTED,
  READY_TO_START, payment authorization, PIN verification, Ride Rescue.
- Driver "arrived" is a UI-only phase; the canonical start requires a PIN.
- Identity production slice is not merged; dev login uses a local demo
  identity. The FCM client is merged, but token registration on login/logout
  and backend-origin delivery are not validated.
- New UI has no connected tests, TalkBack walkthrough or W15 performance proof.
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
Matching 8084, Payment 8085, Notification 8086 (opt-in). Gateway only proxies
`/rides`, `/driver/**` and `/driver-offers/current` (`Gateway/MobileAuthorityRoutes.cs`);
notifications are not proxied.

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
4. **No deterministic seed/reset command.** Driver rows are inserted manually;
   the demo must be rehearsed from a clean database.
5. **The full E2E has never been run end to end** (Rider create → offer →
   accept → PIN → start → complete). The last recorded full backend run was
   1168/1177 with 9 Windows-only `/bin/sh` failures; a fresh v1.1.0 Docker run
   was not executed in this audit.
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

## Implementation update (late night)

Since the original audit:

- **Core backend mode implemented for UI v2.** `ToiDemoActivity` accepts
  `gateway/riderToken/driverToken/driverId/driverSessionEpoch/driverSessionId`;
  without tokens it stays local. See `docs/TOI-BACKEND-MODE.md`.
- Live path wired: create ride, active polling, cancel, offer, accept, pickup
  PIN read/verify, start, complete, go online/offline.
- Backend E2E proven by API: create → reserve → accept → PIN verify → start →
  complete, including `isPaymentAuthorized=true`.
- Local UI coherence extended: trip records now carry payment method, tip,
  rating and discount; cancelled rides enter history; rider feedback updates
  driver receipt/income/aggregate; demo session reset added.
- Tests: presentation JVM suite passes, including 17 backend mapping/fallback/
  PIN tests; `:app:assembleDebug` passes.

Still open: service tier/payment method/promo fields in CreateRide, fare quote,
rating/receipt/history-list/earnings APIs, canonical Arrived, nearby API,
realtime channel, routing gateway, production identity, FCM backend/registration,
2-device rehearsal, iOS build/signing. The backend UI mode has not been exercised
on-device.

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
- **Still open for FCM:** backend `FCM_PROJECT_ID`/secret mount, backend-origin
  send, token registration/unregistration validation, deep-link routing and a
  production Firebase project. The two-device notification smoke test is not a
  two-device ride E2E.
