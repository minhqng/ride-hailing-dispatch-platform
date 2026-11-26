# v1.1.0 integration — identity demo, offer wire, FCM registrar and release fixes

## Baseline

v1.1.0 builds on the `v1.0.0` release baseline `ba89548`. The integration branch
adds twelve delivery commits before the final docs commit:

| Commit | Author | Scope |
| --- | --- | --- |
| `e0b3aa5` | vitquaybarking | Development-only Identity demo (backend + Android auth/credential) |
| `c473c9e` | vitquaybarking | Server-authoritative current offer/Reject/expiry + Android real offer repository |
| `44bbb4c` | vitquaybarking | FCM device-token registrar and MockWebServer tests |
| `a1541a2` | vitquaybarking | Evidence alignment for the v1.0.0 baseline |
| `7c8735f` | vitquaybarking | Regenerated D repair manifest for the integrated note |
| `662f095` | vitquaybarking | App composition wiring for identity, offer and token registration |
| `7b065e4` | vitquaybarking | R8 keep rules and landscape-IME login fix |
| `642a209` | vitquaybarking | v1.1.0 release/connected evidence package |
| `b78e34b` | vitquaybarking | Restore the loading-state ellipsis expected by the connected test |
| `949367e` | vitquaybarking | Push-token registration coordinator on the device-token registrar |
| `6f5d35c` | vitquaybarking | Driver Offer reject/expire actions and explicit outcome UI |
| `895e9b2` | vitquaybarking | Abandoned-offer expiry sweeper and shared `DriverOffer:TtlSeconds` |

Original member branches and tags remain the source baselines; the integration
commits above are the release line. The previous v1.0.0 evidence and review
notes remain valid for their baseline.

## What changed

- **Development identity demo**: Identity service routes `/auth/demo/login`,
  `/auth/demo/session`, `/auth/demo/logout`, enabled only when the host is
  `Development` and the demo flag/password are configured. Android debug builds
  can obtain a real bearer session through `DevelopmentAuthRepository` and
  `DevelopmentRequestCredentialProvider`; release builds keep the fail-closed
  default. This is a demo, not a production issuer.
- **Current offer wire**: `GET /driver-offers/current`, `POST /rides/{tripId}/reject`
  (`REJECTED`/`EXPIRED`), server TTL, expiry on Accept, and Android
  `RealDriverOfferRepository` implementing query, exact `DriverAcceptContext`,
  reject and expiry. The Driver Offer screen now exposes server-authoritative
  Reject/Expire actions with explicit outcomes; the displayed countdown can only
  request expiry and never decides it. A bounded sweeper concludes abandoned
  `DRIVER_RESERVED` offers through the same durable release/rematch path, with a
  shared `DriverOffer:TtlSeconds` (default 30, 1..300) enforced in Trip and
  Driver. Production identity/credentials remain open.
- **FCM token registrar**: `DeviceTokenRegistrar`/`HttpDeviceTokenRegistrar`
  against `PUT/DELETE notifications/installations/{installation}` with bounded
  retry and no retry on 400/401/403/409. `PushTokenSource` and
  `PushTokenRegistrationCoordinator` add idempotent register/refresh/unregister
  semantics with a debug fake; the Firebase client/config is not present yet.
- **Release fixes**:
  - R8 removed `DevelopmentIdentityDemo`/`HttpDeviceTokenRegistrar` while the
    app container still referenced them, causing a release startup
    `ClassCastException`. `app/src/main/keepRules/leader-bridge.keep` keeps the
    bridges; release startup now passes.
  - Landscape IME: the Login submit action moved to an IME-aware bottom bar and
    the form is scrollable; with the IME at 686 px the `Sign In` action remains
    visible above the keyboard.

## Verification

| Gate | Result |
| --- | --- |
| Android JVM | 802/802 (app 28, data 246, domain 62, presentation 466) |
| Backend Release build | 0 errors (17 existing warnings) |
| Identity development demo | 10/10 |
| Offer policy + expiry sweeper | 10/10 |
| FCM registrar/coordinator | 13/13 |
| R8 release startup | PASS - COLD 591/531/604 ms, PID alive, 0 FATAL |
| Landscape IME (release) | PASS 2/2 - `Sign In` above IME (IME top 394) |
| Presentation connected | **197/197** on v1.1.0, head `e9a0d7a`, receipt `20261126T120823Z-4c1b92b2` |
| App connected | **6/6** on v1.1.0, head `e9a0d7a`, receipt `20261126T121330Z-99170fd4` |

CI checks remain billing-blocked; no branch ruleset is active. Local receipts
are the executed evidence for this candidate.

## Not claimed

No Core Gate, M0/M2/M3, production release, production identity, live
authenticated two-device journey, Android Firebase client, full R8 runtime,
manual TalkBack walkthrough, Docker/Testcontainers suite, W15 performance or CI
restoration claim is made. See the README open gates.

## Release

v1.1.0 supersedes v1.0.0; the final connected/release confirmation is recorded
above. The v1.0.0 tag remains as history; v1.1.0 is the release of record.
