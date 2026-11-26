# Backlog after the TỚI v2 demo

Status: 2026-11-27, after the login redesign, FCM client/token/Notification
auth, fare quote, Gateway routing proxy and TỚI UI polish merged on `main`.

How to read status in this file:

- **Merged**: code is on `main`.
- **Build/unit verified**: a local build or unit run is recorded. "Tests added"
  is not a pass.
- **Device/backend E2E**: exercised on separate devices against the real
  backend. No ride flow has this evidence at doc time.
- **In progress / not claimed**: active work; do not cite it as delivered.

Merged code is not E2E evidence. At doc time there is no recorded real
2-device/backend ride E2E, no backend-origin FCM delivery, no production
Identity acceptance and no iOS build. The FCM topic test proved client
rendering only.

Delivered on `main` (code, with the evidence caveats above):

- TỚI login redesign (photo backdrop, wordmark, banking-style card); the audit
  records `:app:assembleDebug` passing.
- Android FCM client (Firebase project, `toi_updates` channel, debug topic);
  FCM v1 `/messages:send` returned 200 and two test devices displayed the
  notification.
- FCM installation token register on authenticated start/login and unregister
  on session end. Wired; no run receipt is recorded here.
- Notification service-account auth (`IFcmAccessTokenProvider`, RS256
  assertion, cached token). Unit tests use fake credentials/HTTP; no live
  Google/FCM call.
- Read-only `POST /quotes` in Trip. Backend-only; Android is not wired and
  CreateRide is unchanged.
- Gateway proxy for authenticated Valhalla `/routing/route`,
  `/sources_to_targets` and `/trace_route` with cache and timeouts. The Android
  Gateway token hand-off and live verification are still in progress.
- TỚI UI polish (sticky completion CTAs, compact booking, feedback chips, nav
  inset). No separate build receipt is recorded.

## P0 - demo and truth preservation

1. **On-device backend-mode rehearsal**
   - Run create → offer → accept → PIN → start → complete on an emulator/device
     with real tokens, not only API + JVM tests.
   - Acceptance: screen recording/log with trip id, state transitions, PIN
     verified, final COMPLETED; no token in logs.
   - **Not proven at doc time.**
2. **Deterministic demo bootstrap**
   - One command to start the integration stack, seed a driver, set offer TTL
     (300 s), mint short-lived tokens, and launch the debug Activity.
   - Acceptance: clean-volume run twice with identical results; tokens deleted
     on teardown.
   - **In progress.** A bootstrap script is on `main`, but no clean-volume
     acceptance or teardown proof is recorded. Do not claim it done.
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
2. **Fare quote follow-through**
   - `POST /quotes` is merged as a read-only preview: no Trip write, `quoteId`
     is correlation only, `expiresAt` is a display hint, and CreateRide still
     re-prices without accepting the quote.
   - Remaining: wire Android; decide whether CreateRide must bind/revalidate a
     quote before claiming quote-backed pricing. Do not call the quote a price
     lock.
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
   - **In progress; not claimed.**
7. **Realtime**
   - SSE/WebSocket or validated push-driven invalidation; polling remains
     fallback. Notification service-account auth is merged, but backend-origin
     send and live token registration validation are unproven.
8. **Routing through the gateway**
   - Gateway proxy merged: authenticated `/routing/route`,
     `/sources_to_targets`, `/trace_route`, response cache, 7 s deadline.
   - Remaining: complete and verify the demo session-token hand-off (Gateway
     mode otherwise fails closed to the bundled polyline), live gateway-mode
     verification, rate limiting/quota, and a guarantee that `:8002` is never
     publicly exposed. No live gateway-mode E2E is recorded.
9. **Seed/reset service**
   - Demo fixtures and reset command with explicit environment guard.
   - **In progress; not claimed.**

## P1 - platform/release

- Production Identity (refresh/MFA/disable) and credential provisioning.
  **In progress; no acceptance claim.**
- FCM remaining work: backend-origin send smoke test with a registered token,
  live registration/unregistration validation, deep-link routing, production
  Firebase project. Client/config, token lifecycle code and service-account
  auth are merged.
- iOS: build/sign via Mac or cloud macOS; device-test Live Activity/Dynamic
  Island; free-provisioning expiry documented. **Skipped here: not built.**
- TalkBack manual walkthrough, R8 runtime acceptance, CI billing restoration.
- **Non-blocking/optional:** W15 Baseline Profile runtime acceptance. The branch
  work is not a demo or release gate for this pass, and no runtime acceptance is
  claimed.

## P2 - polish

- Booking/completion sticky CTA and small-screen scroll audit.
- TalkBack pass on the new TỚI screens.
- Demo gallery refresh with the expanded island and backend-mode screenshots.
- Decision Log entries for the debug demo, Valhalla exposure and iOS scaffold.

## Non-goals for the next pass

- Claiming production readiness, backend parity or a 2-device E2E from merged
  code, unit tests or the FCM topic smoke test.
- Fabricating driver, fare, ETA or payment data in production mode.
- Committing tokens, `.env`, Valhalla PBF/tiles or unsigned IPAs.
