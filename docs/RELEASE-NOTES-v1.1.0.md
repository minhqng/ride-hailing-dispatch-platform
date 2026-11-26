# v1.1.0 — Identity demo, offer wire, FCM registrar and release fixes

v1.1.0 supersedes v1.0.0. It integrates the Development-only identity demo,
server-authoritative current-offer/reject/expiry with the real Android offer
repository and UI actions, an abandoned-offer sweeper, the FCM device-token
registrar and push-token coordinator, and two release-blocking fixes.

## Highlights

- Development-only Identity demo: login/session/logout and Android bearer
  credential wiring; enabled only in debug and clearly not production.
- Server-authoritative current offer, explicit reject and expiry, with the
  Android `RealDriverOfferRepository`; the Driver Offer screen exposes
  Reject/Expire with explicit server outcomes, and a bounded sweeper concludes
  abandoned offers through the same durable release path. Production
  identity/credentials remain open.
- FCM device-token registrar with bounded retry plus an idempotent
  `PushTokenSource`/registration coordinator; the Firebase client/config is
  still required.
- R8 release startup fixed: keep rules for the identity/token bridges prevent
  the removed-class `ClassCastException`.
- Landscape IME fixed: the Login submit action is an IME-aware bottom bar and
  stays reachable above the keyboard.

## Verified

- Android JVM 802/802; backend Release build 0 errors; Identity 10/10; Offer
  policy + sweeper 10/10; FCM registrar/coordinator 13/13.
- R8 release startup: COLD 591/531/604 ms, PID alive, 0 FATAL (test-signed APK
  only).
- Landscape IME: release PASS 2/2 with `Sign In` above the IME.
- Presentation/app connected: v1.1.0 **197/197** (receipt
  `20261126T120823Z-4c1b92b2`) and **6/6** (receipt
  `20261126T121330Z-99170fd4`) at head `e9a0d7a`, tree clean; v1.0.0 remains
  recorded as 197/197 and 6/6.

## Release assets (GitHub v1.1.0)

Asset set for the GitHub `v1.1.0` release:

- `app-debug.apk` - debug build for local demo use;
- `app-release-test-signed.apk` - R8 release build, test-signed only;
- `app-release-mapping.txt` - R8 mapping for the release build;
- `SHA256.txt` - checksums for the assets above;
- `BUILD-INFO.txt` - source head, build times, sizes and signing certificate.

Checksums and build identity are attached as `SHA256.txt` and `BUILD-INFO.txt`.
The release APK certificate is `CN=Ride Hailing v1.1.0 Test, OU=Test Only,
O=Local, C=VN` (SHA-256
`4eb946f3ace9e35e4cb895069f403e2b3fdf7941fd109834bf025e683f0fc2d6`), a
disposable test key.

The release APK uses test-only signing. No production signing key, keystore or
Play credential is included, and these assets are not a production-signed
build.

## Not claimed

Core Gate/M0/M2/M3, production identity/credentials, live authenticated
two-device acceptance, Android Firebase client/deep links, full R8 runtime,
manual TalkBack, an integrated Docker/Testcontainers rerun, W15 performance and
CI-billing restoration.

## Notes

- The identity demo is not a production issuer and must not be exposed outside
  a Development host with an explicit demo flag/password.
- The release APK is test-signed only; no production signing credential is
  included.
- v1.0.0 remains in history/tag form; v1.1.0 is the release of record.
