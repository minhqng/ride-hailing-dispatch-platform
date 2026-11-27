# Pre-demo audit — TỚI pilot

Read-only static audit of the current worktree. No source edits, no build, no
Docker/adb, no APK install, no E2E claim. Evidence is limited to source, generated
build artifacts already present in the worktree, and the generated APK/manifest.

**Counts: P0 = 3 · P1 = 8 · P2 = 12. Verdict: NO-GO until the three P0s close.**

## P0 — must fix before the demo

### P0-1. The release APK points at an ephemeral Cloudflare Quick Tunnel

- Evidence: generated release `BuildConfig.java:13,15` has a
  `trycloudflare.com` host for both gateway and identity. The APK was built at
  `2026-11-27 05:23` (`android/app/build/outputs/apk/release/app-release.apk`).
  `android/app/build.gradle.kts:67-76` still defaults to `10.0.2.2` unless
  `-PgatewayBaseUrl/-PidentityBaseUrl` is supplied. The deployment docs already
  call Quick Tunnels ephemeral (`docs/DEPLOY-ZERO-COST.md:241`).
- Impact: if `cloudflared` restarts, the baked URL changes and the installed APK
  can no longer reach Identity or the Gateway. The demo cannot be fixed without a
  rebuild/reinstall. A plain `assembleRelease` also produces an HTTP/loopback
  build that Android blocks because release cleartext is disabled.
- Exact fix: rebuild against the stable public origin (DuckDNS/named tunnel or a
  fixed host), verify the generated release `BuildConfig` and the installed APK,
  and add a release-build check that fails when the URL is HTTP, `10.0.2.2`,
  `127.0.0.1`, `localhost`, or `*.trycloudflare.com`.

### P0-2. Release DEX still contains demo/loopback constants

- Evidence: scanning `classes3.dex` from the release APK finds `10.0.2.2`,
  `toi-demo`, and the default identity-demo password literal configured at
  `android/app/build.gradle.kts:58-62`. Source: `TransportConfig.kt:22`,
  `RideHailingApp.kt:28-32`, `ToiFirebaseMessagingService.kt:40-45`.
  The release manifest itself is clean: `MainActivity` is the only app activity,
  `ToiDemoActivity`/debug probes are absent, and only the library
  `GoogleApiActivity` is merged in. R8/minification is off
  (`android/app/build.gradle.kts:94-102`), so dead demo constants survive.
- Impact: directly fails the release gate in
  `docs/E2E-PILOT-CHECKLIST.md:11-12` (“no 10.0.2.2, demo identity, ToiDemo”
  checks). A reviewer inspecting the APK sees demo material even though the
  production path does not use it.
- Exact fix: move `IDENTITY_DEMO_PASSWORD`, the emulator URL default, the
  `toi-demo` topic, and the debug-only notifier to `src/debug`/debug build
  config. Remove `IDENTITY_DEMO_PASSWORD` from `defaultConfig`. Rebuild, then run
  a package-scoped APK string scan. Do not grep the whole DEX for
  `127.0.0.1`/`localhost`; dependency strings are present and need triage first.

### P0-3. Public admin API + client-controlled admin header forwarding

- Evidence: `deploy/prod/Caddyfile:73-76` exposes all `/auth/*` to the public
  Internet and proxies it to Identity. `Gateway/MobileAuthorityRoutes.cs:19-20`
  marks every `/auth` route public, and `:75` forwards a client-supplied
  `X-Identity-Admin-Key` upstream. `IdentityEndpoints.cs:312-511` exposes
  create-account, approve, enable/disable, and MFA-enroll/activate endpoints
  protected only by that static header (`:573-581`).
- Impact: the mobile edge should never carry an admin credential. Anyone who
  obtains the key can create/approve/disable accounts and enroll MFA from the
  public hostname. The key is not in the APK, so this is not an immediate
  anonymous takeover, but it removes the network boundary and makes key leakage
  a full account-takeover event.
- Exact fix: remove `X-Identity-Admin-Key` from the Gateway forwarded-header
  list; block `/auth/accounts*` at Caddy (404/403) and expose admin operations
  only on an internal listener; replace the static header with service
  authentication or an operator-only network policy. Add a test that a Rider
  token plus a forged admin header cannot reach `/auth/accounts`.

## P1 — fix if time permits

### P1-1. Active-trip road route is silently disabled in the app factory

- Evidence: `MainActivity.kt:62-70` builds `RiderActiveTripViewModel.Factory`
  without `routeRepository`. The fallback in `RideHailingNavHost.kt:211-218`
  does pass it, but MainActivity always supplies its own provider, so the
  fallback is unreachable. `RiderActiveTripViewModel.kt:615-616` returns early
  when the repository is null, leaving `RiderActiveTripMapState.routeState` at
  `Idle` and no polyline (`RiderActiveTripScreen.kt:410,416-431`).
- Impact: the demo map shows pickup/dropoff and the driver dot but never the
  Valhalla road route. The user sees no error, so the gap is easy to miss.
- Exact fix: add `routeRepository = container.routeRepository` to the
  MainActivity factory. Add a release-composition test asserting the factory
  receives both `chatRepository` and `routeRepository`.

### P1-2. Gateway drops the body of `PUT /notifications/...`

- Evidence: `MobileAuthorityRoutes.cs:69-74` copies the request body only when
  the method is `POST`. Device registration uses `PUT` with a token body
  (`NotificationApiService.kt:20-23`, `HttpDeviceTokenRegistrar.kt:37-38`).
- Impact: when registration goes through the Gateway, Notification receives an
  empty body and rejects the request. The production Caddy route bypasses the
  Gateway for `/notifications/*`, so the release path is masked; the root
  compose/debug path is not. Push registration can silently fail.
- Exact fix: forward `StreamContent` and `Content-Type` for `POST`, `PUT`, and
  `PATCH`; add a Gateway test proving `PUT` body and token arrive intact.

### P1-3. Pending Driver approval is enforced only in the mobile UI

- Evidence: self-registered Drivers get `Approved = false`
  (`IdentityEndpoints.cs:287-290`) and the token carries `driverApproved`
  (`:518-519`). The Driver service policy is only `RequireRole("Driver")`
  (`backend/src/Services/Driver/Program.cs:46`); Trip driver routes use the same
  role-only policy (`backend/src/Services/Trip/Program.cs:25-27`,
  `DriverTripEndpoints.cs:18-22`). The Gateway also checks only the role
  (`MobileAuthorityRoutes.cs:183-191`).
- Impact: a pending Driver who bypasses the app (or a bug in the app) can call
  go-online, accept, arrive, start, and complete with a valid Driver-role token.
  The “pending approval cannot enter operations” E2E item is not enforced by
  the authority.
- Exact fix: require the `driverApproved` claim (or a server-side account check)
  in the `Driver` policy used by Driver and Trip, and reject `/driver/*` at the
  Gateway when the claim is false. Add an API test with a pending Driver token.

### P1-4. Receipt omits the membership discount

- Evidence: `RiderProductEndpoints.cs:186` sets receipt `discount` from
  `PromoDiscountMinor` only. The full breakdown (including membership) is
  present at `:208`, but Android `RideReceiptDto` (`RideProductDto.kt:33-56`)
  does not decode `pricing`, and `RideProductMapper.kt:52` maps only
  `fare.discountMinor`. The receipt dialog renders that single value at
  `RiderTripHistoryScreen.kt:558-562`.
- Impact: a Gold/Platinum member sees a lower “Cước phí” but no membership
  discount line; if the promo is zero, the “Ưu đãi / thành viên” row disappears
  entirely. The membership demo cannot be verified from the receipt.
- Exact fix: either add `MembershipDiscountMinor` to the receipt DTO and show
  separate promo/membership rows, or set `discount = promo + membership` and
  keep the breakdown in the payload. Add a mapper/UI test with a non-zero
  membership discount.

### P1-5. `quoteId` is optional on `POST /rides`

- Evidence: `CreateRideBody.QuoteId` is nullable (`TripContracts.cs:127-133`),
  and `CreateRideHandler.cs:166-232` falls back to a fresh server price when it
  is absent. The Android request DTO is also nullable
  (`CreateRideRequestDto.kt:23`) and the ViewModel correctly gates on a quote,
  but the server accepts a caller that omits it.
- Impact: a client can bypass the quote lock and get a different fare than the
  one shown/agreed, or submit a promo without a quote. The E2E promise “Create
  ride sends current quoteId; server freezes same total” is not an authority
  invariant.
- Exact fix: require a non-empty `quoteId` for production CreateRide and return
  `QUOTE_REQUIRED`/`QUOTE_INVALID`; keep the no-quote path behind a test/
  Development flag only.

### P1-6. Session tokens are plaintext and included in backup

- Evidence: `AuthTokenStore.kt:49-82` stores access and refresh tokens in
  ordinary Preferences DataStore (`auth_tokens`, `:121-122`), with no Keystore
  encryption. `AndroidManifest.xml:18` enables backup; `backup_rules.xml:3` and
  `data_extraction_rules.xml:4,7` exclude only
  `driver_lifecycle_session.preferences_pb`, not `auth_tokens`.
- Impact: a cloud backup/device transfer can restore a live refresh token, and
  app-private storage is the only protection on a rooted/backed-up device.
  This is a token-theft path, not just a storage-style issue.
- Exact fix: exclude `datastore/auth_tokens.preferences_pb` in both backup
  files immediately; move token material to Keystore-backed encryption when the
  dependency is approved. Add a backup-rule test.

### P1-7. SSE read timeout is shorter than the server heartbeat

- Evidence: `TransportConfig.kt:17` sets a 10 s read timeout;
  `HttpClientFactory.kt:38` applies it to the shared client;
  `TripEventClient.kt:43-58` uses that client for SSE. The server sends a
  heartbeat every 15 s (`TripSnapshotStream.cs:31`). The ViewModel reconnects
  with backoff (`RiderActiveTripViewModel.kt:587-590`,
  `DriverTripViewModel.kt:714-717`).
- Impact: an idle event stream is killed after 10 s, before the first heartbeat.
  The client reconnects and re-reads the snapshot, so updates usually recover,
  but there is a recurring 1 s+ blind window and connection churn during the
  demo. A slow reconnect can make “within 5 s” cross-device checks flaky.
- Exact fix: give SSE a dedicated OkHttp client with `readTimeout(0)` or a
  timeout greater than the 15 s heartbeat; alternatively lower the heartbeat to
  below the client timeout. Add a test that an idle stream survives two
  heartbeat intervals.

### P1-8. Production booking UI still shows demo placeholders

- Evidence: `MapFirstBookingForm.kt:726` shows `Ví dụ: RIDE20`, while the
  configured promo is `TOI20` (`backend/src/Services/Trip/appsettings.json:46`).
  The manual coordinate fields use HCMC demo points (`10.772/106.698`,
  `10.818/106.652`) at `MapFirstBookingForm.kt:1127,1135,1143,1151`, while the
  app's map camera is Hanoi (`RideMapStyle.kt:25-27`).
- Impact: a demo operator following the placeholder gets `PROMO_INVALID`, and
  the manual fallback suggests the wrong city. These are exactly the
  user-visible demo artefacts the release scan is meant to remove.
- Exact fix: change the promo hint to a neutral “Nhập mã ưu đãi” or the actual
  TOI20 demo code; use neutral or Hanoi-consistent coordinate hints.

## P2 — after the demo

1. **`rider-demo` GOLD override ships in production config.**
   `backend/src/Services/Trip/appsettings.json:75-77`. Move the demo override to
   `deploy/demo`/environment only; otherwise any account named `rider-demo`
   silently gets GOLD.
2. **MFA is not usable in the app.** `ProductionAuthRepository.kt:134-136`
   returns `MFA_REQUIRED`, but no screen accepts `challengeToken`/code
   (`AuthViewModel.kt:270` only prints a message). Any MFA-enabled demo account
   cannot log in. Hide MFA for pilot accounts or add the challenge screen.
3. **Rate limits are in-process and keyed by the proxy IP.**
   `LoginAttemptLimiter.cs:1-48`; `Identity/Program.cs:62-86` uses
   `RemoteIpAddress`. Behind Caddy/Gateway all users may share one bucket, and
   a multi-replica deploy gets independent budgets. Acceptable for one pilot
   instance; document it.
4. **`.gitignore` gaps.** `.gitignore:29-31` covers `.env`/`*.pfx` but not
   `service-account*.json`, `access-token*`, `*.pem`, `*.key`. No tracked secret
   was found; add the patterns before staging.
5. **`nearbyDrivers` is debug-only surface.** `RideMap.kt:81,247-260` has a
   nearby-driver layer whose only callers are `toi` screens; the Gateway
   `/nearby-drivers` route (`MobileAuthorityRoutes.cs:37`) has no production
   client. If the nearby-dot work was dropped, remove the parameter/layer or
   keep it debug-only. Do not confuse it with the live driver-location path.
6. **`DEMO_CENTER` remains a production fallback.** `RideMapStyle.kt:25-27`
   (Hanoi coordinates, comment says HCMC) and `RideMapCamera.kt:33-34`. Current
   callers pass `initialCenter`, so it is edge-only; replace with an explicit
   error/neutral camera or correct the comment/coordinates.
7. **Root `compose.yaml` Gateway has no upstream service URLs.**
   `compose.yaml:70-77` sets only Valhalla; `/auth`, `/rides`, `/quotes`,
   `/membership`, `/driver`, `/notifications` will return 503 from that Gateway.
   `compose.integration.yaml:152-154` has the addresses. Use the integration
   file for gateway-based local tests or document it.
8. **FCM token refresh is not wired to registration.**
   `PushTokenRegistrationCoordinator.onTokenRefresh` (`:37-44`) has no
   production caller; `ToiFirebaseMessagingService.onNewToken` only updates an
   in-memory store (`:48-50`). A rotated token is not PUT to Notification until
   the next login/start.
9. **Debug notifier remains in `src/main`.** `ToiTripLiveUpdateNotifier` and
   the Firebase service are referenced only by the debug TỚI activity; move
   demo-only notification code to `src/debug` to shrink the release demo
   surface.
10. **Nominatim is a direct external dependency.** `NominatimRiderPlaceSearch.kt:109-113`
    calls OSM directly with a 5 s timeout. No retry/caching; a public-service
    throttle can break destination search. Acceptable for pilot, document the
    dependency and fallback.
11. **Release builds can silently be unsigned.** `android/app/build.gradle.kts:25-38,103-105`
    warns and continues when `keystore.properties` is missing. The inspected APK
    is signed (V2 signer present), but a future release job must fail closed.
12. **Profile placeholders are visible.** `RiderAccountScreen.kt:150-154`
    (“server has not supplied a profile”) and `DriverAccountScreen.kt:142-146`
    (“profile after verification”). Honest, but the account tab looks
    unfinished; either show the session's `displayName`/phone or mark it as a
    pilot limitation.

## Route coverage check

All Android Retrofit calls were compared with the Gateway/Caddy mapping. No
missing route/404 was found. The only route-level failure is the PUT body loss.

| UI call | Edge route | Status |
|---|---|---|
| `POST /auth/register`, `/auth/login`, `/auth/refresh`, `/auth/logout`, `GET /auth/session` | Caddy `/auth/*` → Identity; Gateway `/auth/{**path}` public | OK |
| `POST /quotes` | Gateway exact `/quotes`, Rider | OK |
| `GET/POST /rides`, `/rides/active`, `/rides/{id}`, cancel, receipt, rating, pickup-challenge, driver-location, unable-to-pickup | Gateway `/rides` catch-all, GET/POST | OK |
| Chat `GET/POST /rides/{id}/messages`, `/messages/read`, `/messages/unread` | Gateway `/rides` catch-all | OK |
| `GET /membership/me` | Gateway exact, Rider | OK |
| `PUT/DELETE /notifications/installations/{id}` | Caddy direct; Gateway route exists | **PUT body dropped (P1-2)** |
| `GET /driver/earnings/summary|daily` | Gateway exact, Driver | OK |
| `GET /driver-offers/current`, `/driver/**` | Gateway catch-all, Driver | OK |
| `POST /routing/route` | Gateway dedicated, Rider/Driver | OK |
| `GET /nearby-drivers` | Gateway route exists | No production caller (P2-5) |

## Release/config check

| Check | Result |
|---|---|
| Launcher | PASS — release merged manifest has `MainActivity` only |
| Debug-only activities | PASS — `ToiDemoActivity`/probe activities absent from release manifest |
| Signing | PASS for the inspected APK — `apksigner` reports a V2 signer |
| Cleartext | PASS — main manifest has no cleartext; debug adds it |
| BuildConfig URL | **FAIL/P0-1** — release APK uses a Quick Tunnel |
| Demo strings in APK | **FAIL/P0-2** — app constants remain in DEX |
| Token storage/backup | **FAIL/P1-6** |
| API timeouts | WARN/P1-7 — 10 s is fine for REST, not for SSE |
| R8/minify | WARN — intentionally off; accepted for pilot |
| Silent unsigned fallback | WARN/P2-11 |

## Auth/security check

- **Secrets in tracked files:** none found by pattern scan; `.env`,
  `keystore.properties`, `google-services.json` are ignored
  (`.gitignore:10,19,30`). PASS, but see P2-4.
- **Rate limit/lockout:** login lockout and register limit exist
  (`IdentityEndpoints.cs:64-97`, `Identity/Program.cs:62-86`), but in-process
  and proxy-IP-scoped (P2-3).
- **Admin header:** FAIL/P0-3.
- **Role checks:** Rider/Driver role gates exist, but pending Driver approval is
  not enforced (P1-3).
- **Ownership:** PASS for trips (`CreateRideEndpoints.cs:175-191`), receipt
  (`RiderProductEndpoints.cs:168-171`), chat (`TripChatService.cs:417-437`), and
  membership (`MembershipEndpoints.cs:44-55`, subject only).

## Pricing/membership check

- Client-trusted tier/promo: **PASS** — `TripPricingService` re-prices from the
  server table; `QuoteLockPolicy.cs:54-75` binds coordinates, tier, payment,
  promo, route hash, and price version.
- `quoteId` required: **FAIL/P1-5**.
- Membership discount in quote: **PASS** — `RideQuoteEndpoints.cs:116-121`,
  `MapFirstBookingForm.kt:885-898`.
- Membership discount in receipt: **FAIL/P1-4**.
- Fake/local fare fallback: **PASS** in production (no client estimate); the
  legacy no-quote seam is P1-5.
- Demo price data in production config: **P2-1** (`rider-demo` GOLD).

## Chat check

- Terminal state: **PASS** — `TripStateRules.IsChatOpen` closes on terminal
  states; `CHAT_CLOSED` maps to a terminal UI state
  (`RealChatRepository.kt:176-193`, `TripChatViewModel.kt:270-273`).
- Auth/ownership: **PASS** — `ResolveSenderRole` derives Rider/Driver from the
  Trip row (`TripChatService.cs:417-437`).
- Duplicate send: **PASS** — stable client key, replay, duplicate-key mapping
  (`TripChatService.cs:89-99,351-354`).
- Read/unread: **PASS** — monotonic read cursor and other-read projection
  (`TripChatService.cs:267-302`).
- Polling lifecycle: **PASS** — `repeatOnLifecycle(STARTED)` and typed UI
  (`TripChatScreen.kt:73-85`).
- Rate limit is in-process (`TripChatRateLimiter.cs`); acceptable for one pilot
  instance, P2.

## Dead/partial map and driver-dot inventory

No uncommitted driver-dot file is dead:

- `DriverLocationDto.kt`, `DriverLocationMapper.kt`,
  `DriverLocationSnapshot.kt`, `RiderActiveTripMapState.kt`, `TripRoute.kt`,
  `DriverLocationEndpoints.cs`, `DriverLocationContract.cs` are all referenced
  by `RiderActiveTripViewModel.kt:655-696` / `RiderActiveTripScreen.kt:410-412`
  and `DriverEndpoints.cs:29`. **Do not revert these.**
- `RideMap.kt:80` `currentLocation` is used by `RiderHomeScreen.kt:359` and
  `DriverHomeScreen.kt:647`; it is live, not dropped.
- `RiderActiveTripScreen.kt:405-415` does not pass `currentLocation`, but that
  is consistent with “no rider dot on the active-trip map”; only remove the
  parameter if that product decision is reversed.
- The only nearby-dot surface is `RideMap.kt:81,247-260` plus the
  `/nearby-drivers` route. It has no production caller; if nearby-dot work was
  dropped, revert that parameter/layer and the route, not the driver-location
  files.

## Additions to `docs/E2E-PILOT-CHECKLIST.md`

Add these checks:

- [ ] Release APK built with the stable public URL; install and verify the baked
      `BuildConfig`, not just the build machine.
- [ ] Raw APK string scan (app package scope) shows no `10.0.2.2`, loopback,
      demo password, or `toi-demo`; `ToiDemoActivity` absent.
- [ ] Public `/auth/accounts*` is blocked at the edge; a client-supplied
      `X-Identity-Admin-Key` cannot reach Identity.
- [ ] Pending Driver token gets 403 from go-online/accept/arrive/start; approval
      then works.
- [ ] CreateRide without `quoteId` is rejected; expired/foreign/reused quote is
      rejected; no-quote legacy path is not reachable in release.
- [ ] Receipt shows promo and membership discounts separately; cash receipt
      status and charged amount agree.
- [ ] Chat: duplicate send/replay, read/unread, closed chat after completion,
      and foreign-trip 404.
- [ ] Notification PUT body reaches Notification through the public edge;
      register after login, unregister on logout, and rotate a token.
- [ ] Token backup/restore does not restore a live session; logout revokes the
      refresh token.
- [ ] Active-trip map shows the road route (P1-1) and the driver dot; SSE
      survives two 15 s heartbeat windows without reconnect churn.
- [ ] Offline/5xx/timeout states for quote, route, membership, receipt, chat,
      and notification registration show explicit retry, never a fake value.
- [ ] `rider-demo` GOLD override is absent from the production account used in
      the demo.

## GO / NO-GO

**Current status: NO-GO.**

- [ ] P0-1 stable public URL baked into the release APK and verified.
- [ ] P0-2 release DEX free of demo/loopback constants; APK rebuilt/signed.
- [ ] P0-3 admin endpoints blocked from the public edge; admin header no longer
      forwarded by the mobile Gateway.
- [ ] P1-1 active-trip `RouteRepository` wired in `MainActivity`.
- [ ] P1-2 PUT notification body forwarded (or Caddy-only path documented and
      tested).
- [ ] P1-3 pending Driver approval enforced by the authority, not only the UI.
- [ ] P1-4 receipt membership discount visible.
- [ ] P1-5 `quoteId` required for redeemable CreateRide.
- [ ] P1-6 auth tokens excluded from backup (and encrypted if time permits).
- [ ] P1-7 SSE timeout/heartbeat fixed.
- [ ] P1-8 demo placeholders/promo hint corrected.
- [ ] `docs/E2E-PILOT-CHECKLIST.md` updated with the additions above.
- [ ] No P0/P1 open; evidence attached for the release APK, manifest, and
      E2E run.

**Not verified:** on-device E2E, two-phone flow, tunnel restart, APK install,
backend runtime, signing keystore contents, and test pass/fail counts. No such
claim is made here.
