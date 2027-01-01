# TỚI 1.0.0

The official release of TỚI, an Android app for booking and dispatching rides in the
Hanoi area: one APK shared by Riders and Drivers, running on a .NET 10 backend of
independent services. For a project overview see the [README](../README.md); the
feature list is in [features.md](features.md), the architecture in
[architecture.md](architecture.md) and the demo script in
[demo-runbook.md](demo-runbook.md).

## Features

**Rider**
- Register, sign in, automatic session refresh; profile and membership tiers
  Bronze → Silver → Gold → Platinum.
- OpenStreetMap with real GPS, destination search in Vietnamese, recent
  destinations.
- Quotes on the Valhalla route for three vehicle classes, 5-minute price lock,
  promo codes `TOI20`/`XEMAY15`, extra stops, book now or schedule in 15/30/60
  minutes.
- Live driver tracking and arrival time, pickup PIN, chat, hotline call,
  cancellation before the start.
- Payment in cash or online through the internal sandbox gateway; itemized
  receipt, rating with a tip, trip history.

**Driver**
- Go online and share location through a foreground service.
- Offers appear automatically, with a "Chuyến mới" (New trip) notification when
  the app is in the background.
- Navigation with Vietnamese voice guidance, PIN verification, start and complete
  the trip, confirm cash collection, report that the rider cannot be picked up
  (Ride Rescue).
- Income per day and per trip, rating.

**Platform**
- Staged driver matching within 3/10/25 km on Redis GEO, binding reservations in
  PostgreSQL; the Redis projection rebuilds itself after data loss.
- Idempotent commands, outbox/inbox over RabbitMQ, protection against duplicate
  trips and against a trip being both collected in cash and paid online.
- Rotating JWT sessions, driver sessions bound to the assignment, encrypted PINs
  with a limited number of attempts.
- FCM push notifications, OpenTelemetry, a single-host production bundle with
  Caddy.

## Download and install

- File `TOI-1.0.0.apk`: package `dev.ridehailing.mobile.qa`, `versionName
  1.0.0-qa-local`, `versionCode 1` (`qaRelease` variant, R8 enabled, 311 files).
- SHA-256: `4D2907A13A58FDDCE8C4FEFB09A8E7957B2D011C900BE17CDB859DAE65CC5C7F`
- The APK reaches the backend over a USB cable, base URL
  `http://127.0.0.1:8090/`:
  ```
  adb -s <serial> reverse tcp:8090 tcp:8090
  adb -s <serial> install TOI-1.0.0.apk
  ```
- The APK is signed with a test key. If the device already has an earlier build of
  the app, uninstall it first
  (`adb -s <serial> uninstall dev.ridehailing.mobile.qa`), otherwise the install
  fails with `INSTALL_FAILED_UPDATE_INCOMPATIBLE` or
  `INSTALL_FAILED_VERSION_DOWNGRADE`; uninstalling deletes the login session on
  the device.

Run the backend as described in "Setup and run" in the [README](../README.md),
with `GATEWAY_PORT=8090` in `.env`; the demo accounts and script are in
[demo-runbook.md](demo-runbook.md).

## Testing

| Group | Result |
|---|---|
| Android unit tests | 1,615 passed (domain 69, data 463, presentation 1,052, app 31) |
| Backend tests | 2,126 passed in 11 projects |
| API E2E | 79/79 checks passed |
| UI tests on devices | 234/234 scenarios passed on Samsung SM-X110 running Android 15 and Android 16; 230/234 on a Pixel 7 emulator, where 4 layout checks depend on the screen height |
| Payment E2E through the API | 45/45 cases passed |

## Known limitations

- Payment is simulated: cash is recorded when the driver confirms it, and the
  online gateway is an internal sandbox without real money.
- "USB debugging" must be enabled on the device to use `adb reverse`. HTTP
  loopback is allowed only in `qaRelease`; the `release` variant requires
  production HTTPS.
- There is no driver KYC, income payout, masked calling or admin interface.
