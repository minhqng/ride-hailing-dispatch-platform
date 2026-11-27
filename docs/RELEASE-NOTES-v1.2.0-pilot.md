# TỚI v1.2.0-pilot

Pilot ride-hailing build with a real .NET backend and a single Android APK for
Rider and Driver. This is a **pilot**, not a commercial production release.

## Highlights

- Production auth: register/login/refresh rotation/logout, driver approval gate,
  lockout and token storage.
- Pricing P1/P2: `p1-v1` Hanoi table, Valhalla route distance/duration, quote-v2
  lock, promo, surge, VAT, commission, receipt/earnings breakdown.
- Membership: BRONZE/SILVER/GOLD/PLATINUM, rolling 30-day stats, 3/5/8% discount,
  progress API/UI.
- Trip chat: basic + read receipts/unread/idempotent client message IDs.
- Real map: GPS pickup, Nominatim search, OpenFreeMap, Valhalla route, driver
  location dot, home matching, old-TỚI visual overhaul.
- Auto-refresh: rider home/active trip/history; driver income/account; SSE
  fallback polling.
- Driver profile/location endpoints, driver approval enforcement, Redis GEO
  re-projection fix.
- E2E tooling: `scripts/e2e/toi_pilot_e2e.py` and
  `scripts/demo/driver_bot.py` (normal + rescue mode).
- Docs consolidated into `docs/06`–`docs/09`; zero-cost deploy bundle included.

## Verified in this cycle

- API E2E: **56/56 PASS** on the live integration stack.
- Driver bot normal mode: **PASS** multiple runs (offer → accept → arrive → PIN
  verify → start → movement → complete → receipt).
- Rider active trip UI: driver card, stepper, route/stops, payment, receipt.
- Release APK: signed, built with public HTTPS gateway/identity URLs.

## Known limitations

- Full two-device no-adb E2E remains NOT_RUN; driver app live flow needs a fresh
  GPS fix and a single Driver session owner.
- Replacement transport is default-deny; rescue is not enabled in the running
  stack.
- Cash/manual payment confirmation and admin mark-PAID are not implemented.
- Call driver, schedule ride, multi-stop, saved places, KYC upload, payout,
  notification center and full push/HyperIsland verification are post-pilot.
- Payment is a simulator; no real acquiring, refunds or KYC.

## APK

Asset: `toi-pilot-2026-11-27.apk` (signed release, 57.8 MB). Keystore is kept
outside the repository.

## Docs

Start with `docs/06-architecture-and-technology.md`,
`docs/07-product-features-and-flows.md`,
`docs/08-operations-testing-and-release.md`,
`docs/09-status-roadmap-and-decisions.md`.
