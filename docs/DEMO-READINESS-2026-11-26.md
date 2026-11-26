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

1. **UI/backend parity is not implemented.** The v2 demo's "Đặt xe" only
   mutates `ToiDemoState`; it never calls CreateRide. The production app uses
   the backend but still has the v1 UI. Do not claim the new UI is
   backend-backed.
2. **Backend product gaps vs the new UI.**
   - `POST /rides` accepts pickup/dropoff only. No vehicle tier (Xe máy/Ô tô/Xe
     lớn), no payment-method selection, no promo.
   - No fare-quote endpoint; fare is frozen inside CreateRide.
   - No rating, receipt, trip-history list, driver earnings or promotions API.
   - Payment is a message worker/simulator; no rider receipt HTTP endpoint.
   - No public nearby-driver API; discovery is internal to matching.
3. **Live two-device journey is not proven.** Only one emulator is available
   on this host and the integration stack is currently stopped. A real
   rider+driver demo needs two devices/emulators, the integration compose
   profile, and a local `.env`.
4. **`.env` is absent** from the worktree. `compose.integration.yaml` requires
   DB passwords plus `INTEGRATION_AUTH_SIGNING_KEY`; without it the stack cannot
   start with the documented command.
5. **No realtime channel.** No WebSocket/SSE. FCM is a separate branch without
   a live Firebase project. Assignment changes rely on polling/recovery, which
   is risky for a live two-phone demo.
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
- Identity production slice and FCM branch are not merged; dev login uses a
  local demo identity.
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
