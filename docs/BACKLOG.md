# Backlog after the TỚI v2 demo

Status: 2026-11-27, after the login-redesign and Android FCM client commits.
Ordered by demo/release risk. No item is claimed done unless its acceptance
evidence exists.

Delivered since the audit (debug/demo scope, not release evidence): the TỚI
login redesign (photo backdrop, large wordmark, banking-style form card, no
route box) and the Android FCM client project/config plus a two-device
notification smoke test. The open gates below are unchanged; the FCM smoke test
is not a ride E2E.

## P0 - demo and truth preservation

1. **On-device backend-mode rehearsal**
   - Run create → offer → accept → PIN → start → complete on an emulator/device
     with real tokens, not only API + JVM tests.
   - Acceptance: screen recording/log with trip id, state transitions, PIN
     verified, final COMPLETED; no token in logs.
2. **Deterministic demo bootstrap**
   - One command to start the integration stack, seed a driver, set offer TTL
     (300 s), mint short-lived tokens, and launch the debug Activity.
   - Acceptance: clean-volume run twice with identical results; tokens deleted
     on teardown.
3. **Two-device path**
   - Rider and Driver on separate devices/emulators; prove assignment, PIN and
     completion without manual DB edits.
   - Acceptance: recorded E2E, backend logs, no stale assignment/rescue defect.
     The FCM notification smoke test on two devices does not satisfy this item.

## P1 - backend product parity (schema + contracts)

1. **Service tier and payment method**
   - Extend CreateRide/quote with `serviceTier` and `paymentMethod`; version the
     fare policy; persist in Trip snapshot; Android sends and renders it.
   - Acceptance: contract tests per tier/payment, migration, idempotency replay,
     Android UI state; no fare drift.
2. **Fare quote endpoint**
   - `POST /quotes` returns fare/distance/ETA/price version; CreateRide must
     revalidate the frozen quote.
3. **Rating + receipt**
   - Trip completion/rating endpoint, per-driver aggregate, receipt read model
     (fare, tip, discount, payment, service, driver).
4. **History list + driver earnings**
   - Authenticated list endpoints with pagination; terminal trips readable;
     earnings derived from completed/captured trips.
5. **Arrived state**
   - Canonical driver-arrived transition with timestamp; PIN/start guards remain.
6. **Nearby drivers**
   - Read-only, privacy-limited projection from Matching; no raw driver
     locations to the rider.
7. **Realtime**
   - SSE/WebSocket or validated push-driven invalidation; polling remains
     fallback. The Android client now receives FCM notifications, but
     backend-origin send and token registration are unproven.
8. **Routing through the gateway**
   - Proxy Valhalla `/route`, `/sources_to_targets`, `/trace_route`; auth, quota,
     cache by origin/destination, timeout/fallback; no direct public `:8002`.
9. **Seed/reset service**
   - Demo fixtures and reset command with explicit environment guard.

## P1 - platform/release

- Production Identity merge (refresh/MFA/disable) and credential provisioning.
- FCM remaining work: backend `FCM_PROJECT_ID`/secret mount and backend-origin
  send; token register on login and unregister on logout validation; deep-link
  routing; production Firebase project. Android project/config and the
  two-device smoke test are done in debug scope.
- iOS: build/sign via Mac or cloud macOS; device-test Live Activity/Dynamic
  Island; free-provisioning expiry documented.
- W15 Baseline Profile runtime acceptance (ART rejection remains), TalkBack
  manual walkthrough, R8 runtime acceptance, CI billing restoration.

## P2 - polish

- Booking/completion sticky CTA and small-screen scroll audit.
- TalkBack pass on the new TỚI screens.
- Demo gallery refresh with the expanded island and backend-mode screenshots.
- Decision Log entries for the debug demo, Valhalla exposure and iOS scaffold.

## Non-goals for the next pass

- Claiming production readiness from the debug demo.
- Fabricating driver, fare, ETA or payment data in production mode.
- Committing tokens, `.env`, Valhalla PBF/tiles or unsigned IPAs.
