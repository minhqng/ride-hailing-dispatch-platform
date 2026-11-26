# v1.1.0 — Identity demo, offer wire, FCM registrar and release fixes

v1.1.0 supersedes v1.0.0. It integrates the Development-only identity demo,
server-authoritative current-offer/reject/expiry with the real Android offer
repository, the FCM device-token registrar, and two release-blocking fixes.

## Highlights

- Development-only Identity demo: login/session/logout and Android bearer
  credential wiring; enabled only in debug and clearly not production.
- Server-authoritative current offer, explicit reject and expiry, with the
  Android `RealDriverOfferRepository`; the production identity/credentials and
  reject/expiry UI remain open.
- FCM device-token registrar with bounded retry; Firebase client/config is
  still required.
- R8 release startup fixed: keep rules for the identity/token bridges prevent
  the removed-class `ClassCastException`.
- Landscape IME fixed: the Login submit action is an IME-aware bottom bar and
  stays reachable above the keyboard.

## Verified

- Android JVM 783/783; backend Release build 0 errors; Identity 10/10; Offer
  policy 5/5; FCM registrar 7/7.
- R8 release startup: COLD 1537 ms, PID alive, 0 FATAL (test-signed APK only).
- Landscape IME: debug PASS; release confirmation recorded in the final
  evidence.
- Presentation/app connected: v1.0.0 197/197 and 6/6; v1.1.0 re-run pending
  final confirmation.

## Not claimed

Core Gate/M0/M2/M3, production identity/credentials, live authenticated
two-device acceptance, Android Firebase client/deep links, full R8 runtime,
manual TalkBack, Docker/Testcontainers suites, W15 performance and CI-billing
restoration.

## Notes

- The identity demo is not a production issuer and must not be exposed outside
  a Development host with an explicit demo flag/password.
- The release APK is test-signed only; no production signing credential is
  included.
- v1.0.0 remains in history/tag form; v1.1.0 is the release of record.
