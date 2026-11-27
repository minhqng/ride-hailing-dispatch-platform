# TỚI pilot E2E checklist — standalone, no adb

Status: required before demo. No test may depend on `adb reverse`, USB, emulator,
or a debug-only identity/session.

## 0. Build and configuration gate

- [ ] Release APK built with `-PgatewayBaseUrl=https://<tunnel>/` and
      `-PidentityBaseUrl=https://<tunnel>/` (or the exact public identity URL).
- [ ] APK signature verified; version/code visible.
- [ ] APK contains no `10.0.2.2`, `127.0.0.1`, `localhost`, demo identity, or
      `ToiDemoActivity` launcher.
- [ ] Gateway/public URL routes `/auth/*` to Identity and `/rides`, `/quotes`,
      `/membership`, `/notifications` correctly.
- [ ] `cloudflared` process stable; public `/health/live` returns 200.
- [ ] Postgres/Trip/Identity/Gateway/Driver/Matching/Notification healthy.
- [ ] Migrations applied: pricing, membership, identity approval, chat.
- [ ] Test data reset; driver seeded AVAILABLE; no stale active trip.

## 1. No-adb environment proof

- [ ] Install release APK on both phones while USB connected.
- [ ] Run `adb reverse --remove-all`.
- [ ] Unplug USB; `adb devices` must show no device for the test.
- [ ] Disable USB debugging or revoke USB authorizations; relaunch app.
- [ ] Switch one phone to 4G/hotspot (not the PC LAN) and repeat login + booking.
- [ ] Kill app and relaunch from launcher; session and pending state survive.
- [ ] Confirm backend access logs show public tunnel traffic, not localhost.

## 2. Rider flows

- [ ] Register a new rider (email and phone variants), duplicate identifier rejected.
- [ ] Login wrong password → generic error; repeated failures → lockout message.
- [ ] Login correct; app enters Rider 5-tab shell.
- [ ] Logout; relaunch → login screen; back button cannot re-enter.
- [ ] GPS permission allow → real pickup; deny → permission state; retry works.
- [ ] GPS off/timeout → unavailable state; no fake coordinate.
- [ ] Destination search: real OSM result, empty result, network error, retry.
- [ ] Manual coordinate fallback works; invalid coordinates rejected.
- [ ] Select Xe máy / Ô tô / Xe lớn; quote refreshes and price differs.
- [ ] Payment: only cash enabled; card/wallet visibly disabled, cannot submit.
- [ ] Promo `TOI20`: valid code applies discount; invalid code shows `PROMO_INVALID`;
      removing code restores price.
- [ ] Quote breakdown: base/distance/time/surge/promo/membership/VAT/total.
- [ ] Wait for quote expiry → submit blocked/refresh required; no stale price.
- [ ] Create ride sends current quoteId/promo; server freezes same total.
- [ ] Duplicate submit / double tap does not create two trips.
- [ ] Active trip: map, status, driver info, PIN, chat, cancel.
- [ ] Cancel before/after accept; confirm/cancel dialog; state updates.
- [ ] Complete trip → receipt: fare/discount/tip/total/charged/payment status.
- [ ] Rating 1–5 + tip; one rating per trip; receipt reflects rating.
- [ ] History filters all/completed/cancelled; receipt opens and retries.
- [ ] Membership card: tier, discount, stats, progress; refresh after completion.
- [ ] Book again after terminal trip.

## 3. Driver flows

- [ ] Driver login; pending approval account cannot enter operations.
- [ ] Approved driver enters 5-tab shell.
- [ ] Go online/offline; backend state matches; app kill/relaunch preserves state.
- [ ] GPS permission/service states; no tracking when offline or backend down.
- [ ] Receive offer with countdown; reject → offer closes; accept → trip opens.
- [ ] Offer expiry; stale/duplicate accept handled.
- [ ] Arrive at pickup; rider sees arrived state.
- [ ] PIN: wrong code rejected; correct code starts trip; expired PIN handled.
- [ ] Chat with rider; unread/read state (after advanced chat).
- [ ] Complete trip; cannot complete before start; payment status respected.
- [ ] Unable-to-pickup flow; trip releases/cancels correctly.
- [ ] Earnings: gross/tip/total, commission/tax/net if displayed, by day/tier.
- [ ] Driver history/detail; no fake profile data.
- [ ] Logout stops location tracking and clears session.

## 4. Cross-device / realtime

- [ ] Two physical phones, no USB; rider books, driver receives offer.
- [ ] Accept → both see matching state within 5 s.
- [ ] Arrive → rider status updates.
- [ ] Start → both statuses and map update.
- [ ] Chat message appears on the other device within polling interval.
- [ ] Complete → rider receipt and driver earnings within 5 s.
- [ ] SSE reconnect after network toggle/background/foreground.
- [ ] Push notification (FCM/HyperIsland) for offer with app backgrounded.
- [ ] Samsung fallback notification; Xiaomi HyperIsland Focus verified or documented.

## 5. Failure and recovery

- [ ] Airplane mode mid-booking → retry with same idempotency key.
- [ ] Tunnel restart / 502 → app shows retry, no duplicate trip.
- [ ] App process death during active trip → restore correct state.
- [ ] Token expiry → refresh rotation; no logout loop.
- [ ] Quote expired between quote and create → clear error, no wrong fare.
- [ ] Stale status version → refresh/reconcile, no double mutation.
- [ ] Backend restart during active trip → client recovers from snapshot.
- [ ] Invalid/unknown promo, route unavailable, membership unavailable → explicit errors.

## 6. Evidence and exit criteria

- [ ] Record screen video of rider and driver devices for the full happy path.
- [ ] Screenshot receipt, membership, earnings, chat, promo breakdown.
- [ ] Save backend logs for the test window and tunnel URL.
- [ ] No P0/P1 defects open.
- [ ] Code freeze after this checklist; only demo-critical fixes allowed.
- [ ] Fallback ready: API E2E script + recorded video if devices/tunnel fail.
