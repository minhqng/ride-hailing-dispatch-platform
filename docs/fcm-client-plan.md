# FCM client token registration plan

Status: client lifecycle wired (register on authenticated start/login, unregister
on session end); real FCM topic delivery verified; backend-origin
registration/delivery still pending.

Scope: Android data-layer registration of a push token for this installation with
the Notification authority. The original data-layer slice added no Firebase SDK;
the later debug/demo Firebase wiring is described below. FCM delivery is a
latency signal only; canonical refetch remains the recovery mechanism
(ARCH-RH-005).

## Contract

Backend authority: `backend/src/Workers/Notification` (W11). Registration is
enabled with `Registration:Enabled` and the same validated Rider/Driver JWT
convention as the C security baseline.

| Method | Path | Body | Success | Errors |
| --- | --- | --- | --- | --- |
| PUT | `notifications/installations/{installation}` | `{"token":"..."}` | 204 No Content | 400 `INVALID_REGISTRATION`, 401/403 auth, 409 `REGISTRATION_CONFLICT` |
| DELETE | `notifications/installations/{installation}` | none | 204 No Content | 401/403 auth |

- `installation` is an app-owned UUID installation identifier, not an account id.
- Authorization is a Rider/Driver bearer JWT; the backend takes the subject from
  the validated token, never from the request body.
- Repeated PUT refreshes the token timestamp (idempotent). DELETE deactivates the
  caller's installation. An active installation cannot be reassigned to another
  account; conflict is terminal for the client.
- Token values are never logged, echoed, or included in error messages.

Client implementation in this branch:

- `data/notification/DeviceTokenRegistrar.kt` — seam.
- `data/remote/dto/DeviceTokenDto.kt` — `DeviceTokenRequest(token)`.
- `data/remote/api/NotificationApiService.kt` — Retrofit PUT/DELETE.
- `data/notification/HttpDeviceTokenRegistrar.kt` — production stack via
  `HttpClientFactory` (correlation + credential interceptors), two attempts
  total, fixed 200 ms backoff, retry only `IOException`, 5xx, 408, 429.
  400/401/403/409 are never retried; all failures return `Result.failure`.
- `data/notification/PushTokenSource.kt` — suspend `currentToken()` seam; no
  Firebase type.
- `data/notification/PushTokenRegistrationCoordinator.kt` — serialized
  register/refresh/unregister; duplicate token is a local no-op, failed
  registration is retried, missing token is a no-op.
- `data/src/debug/.../FakePushTokenSource.kt` — debug/local source only; absent
  from release.

## Required Firebase project and configuration

1. A Firebase project with an Android app registered for package
   `dev.ridehailing.mobile`.
2. `google-services.json` from that app, placed at `android/app/google-services.json`
   (supply through the project's secret/config process; never commit signing keys
   or OAuth secrets).
3. Android build wiring, currently absent: `com.google.gms.google-services`
   plugin plus a `firebase-messaging` dependency from the Firebase BOM in the
   version catalog and `android/app/build.gradle.kts`.
4. Backend delivery config, opt-in:
   - `Fcm:ProjectId` (`FCM_PROJECT_ID`) — Firebase project id.
   - `Fcm:AccessTokenFile` (`/run/secrets/fcm/access-token`, mounted from
     `FCM_SECRET_DIRECTORY`) — short-lived OAuth token with Firebase Messaging
     scope, read on every send, rotated atomically by deployment.
   - `Registration:Enabled`, `Auth:Issuer`, `Auth:Audience`, `Auth:SigningKey`.
   - `Messaging:Enabled` plus the broker settings for actual delivery.
5. `compose.notification.yaml` is the opt-in local stack; default core Compose
   does not enable registration or messaging.

## Integration steps

1. Provision the Firebase project/app and secret mount (owner: deployment, not
   this repository).
2. Add the Gradle plugin, Firebase BOM/messaging dependency, and
   `FirebaseMessagingService` on `onNewToken`; this is shared-build work and is
   out of scope for this branch.
3. Create and persist one installation UUID at first launch (DataStore); reuse
   it across token refreshes and process restarts.
4. On login and on every `onNewToken`, call
   `registrar.register(installationId, token)`; on logout, call
   `registrar.unregister(installationId)` before clearing local session state.
   Treat 409 as terminal and surface a re-auth/reinstall decision; never loop.
5. Parent wiring: add a `DataModule`/`AppContainer` factory that constructs
   `HttpDeviceTokenRegistrar(config, credentialProvider)` and inject it into the
   auth/session owner. This branch intentionally does not edit
   `DataModule.kt`/`AppContainer.kt`.
6. Verify against `compose.notification.yaml` with a real Rider/Driver JWT:
   PUT twice → 204 both; DELETE → 204; missing/expired JWT → 401; conflicting
   account → 409.

## Current blocker

- No Firebase project credentials, no `google-services.json`, no
  `firebase-messaging` dependency, and no `FirebaseMessagingService` exist, so a
  real FCM token cannot be minted or refreshed yet.
- Shared Android build files and `DataModule`/`AppContainer` are untouched by
  design: the registrar has no production binding or caller until the parent
  wires it.
- Notification registration/messaging is not part of default core Compose, and
  `FCM_PROJECT_ID`/`FCM_SECRET_DIRECTORY`/`Auth__*` secrets are not provisioned
  locally, so end-to-end delivery remains unproven.
- Evidence for this slice is HTTP-contract only (MockWebServer); no live Firebase
  delivery is claimed.

## Appendix A — exact Firebase project/config/OAuth steps and remaining blocker

Added 2026-11-26 with the `PushTokenSource`/coordinator slice. None of these
steps were executed here; they require credentials this environment does not
have.

### A.1 Create the Firebase project and Android app

Console path:

1. Firebase console → Add project → create `<project-id>`.
2. Project settings → Your apps → Add app → Android, package
   `dev.ridehailing.mobile`. SHA-1 is optional and not required for FCM token
   issuance.
3. Download `google-services.json` for that app.
4. Enable the Firebase Cloud Messaging API for the project.

CLI equivalent (requires authenticated `gcloud` and `firebase-tools`):

```sh
gcloud projects create <project-id> --name="Ride Hailing"
firebase projects:addfirebase <project-id>
firebase apps:create android "Ride Hailing Android" \
  --package-name dev.ridehailing.mobile --project <project-id>
firebase apps:list --project <project-id>          # note the Android app id
firebase apps:sdkconfig android <app-id> --project <project-id> \
  > android/app/google-services.json
gcloud services enable fcm.googleapis.com --project <project-id>
```

Place `android/app/google-services.json` through the untracked config/secret
process. **It is not currently matched by `.gitignore`** (verified with
`git check-ignore`), so add `android/app/google-services.json` to `.gitignore`
before provisioning. Never commit it or any service-account key.

### A.2 Android build wiring (parent/shared build, not this branch)

1. Pin the current stable `com.google.gms.google-services` plugin and Firebase
   BOM in `android/gradle/libs.versions.toml`.
2. Apply the plugin in `android/app/build.gradle.kts` and add
   `implementation(platform(libs.firebase.bom))` plus
   `implementation("com.google.firebase:firebase-messaging")`.
3. Add a `FirebaseMessagingService` subclass whose `onNewToken(token)` forwards
   to `PushTokenRegistrationCoordinator.onTokenRefresh(token)` without logging
   the token, and register it in the manifest with the
   `com.google.firebase.MESSAGING_EVENT` intent filter. `onNewToken` is not
   guaranteed after process death; call `register()` at login as well.
4. Implement a real `PushTokenSource` using `FirebaseMessaging.getInstance()`
   token lookup and keep the fake out of release source sets.

### A.3 Backend OAuth token (`Fcm__AccessTokenFile`)

The Notification worker only reads the bearer token file on every send
(`FcmSender`); it does not mint or refresh OAuth tokens. Deployment must:

```sh
gcloud iam service-accounts create fcm-notification \
  --project <project-id> --display-name="FCM notification sender"
gcloud projects add-iam-policy-binding <project-id> \
  --member="serviceAccount:fcm-notification@<project-id>.iam.gserviceaccount.com" \
  --role="roles/firebasecloudmessaging.admin"
gcloud iam service-accounts keys create /secure/fcm-service-account.json \
  --iam-account=fcm-notification@<project-id>.iam.gserviceaccount.com
```

Grant the principal `cloudmessaging.messages.create` (the role above, or a
custom least-privilege role). Mint an access token with the
`https://www.googleapis.com/auth/firebase.messaging` scope; one local option:

```sh
gcloud auth activate-service-account --key-file=/secure/fcm-service-account.json
gcloud auth print-access-token \
  --scopes=https://www.googleapis.com/auth/firebase.messaging \
  > /secure/fcm/access-token.tmp
chmod 0400 /secure/fcm/access-token.tmp
mv /secure/fcm/access-token.tmp /secure/fcm/access-token   # atomic rotation
```

Tokens expire after about one hour. Rotate atomically before expiry and set
`FCM_SECRET_DIRECTORY` to the containing directory. `FcmSender` treats 401/403
as retryable, so a stale token degrades delivery (bounded retries) rather than
silently claiming success.

### A.4 Opt-in run

```sh
export FCM_PROJECT_ID=<project-id>
export FCM_SECRET_DIRECTORY=/secure/fcm
export AUTH_ISSUER=... AUTH_AUDIENCE=... AUTH_SIGNING_KEY=...
export RABBITMQ_PASSWORD=...
docker compose -f compose.notification.yaml up
```

The container receives `Fcm__ProjectId`, `Fcm__AccessTokenFile`,
`Registration__Enabled`, `Messaging__Enabled` and `Auth__*`; `FCM_PROJECT_ID`
and `FCM_SECRET_DIRECTORY` are host-side Compose variables.

### A.5 Parent wiring (not done in this branch)

Add a `:data` factory that constructs the coordinator with the app-owned
installation UUID and credential provider, for example:

```kotlin
fun createPushTokenRegistrationCoordinator(
    installationId: String,
    config: TransportConfig,
    tokenSource: PushTokenSource,
    credentials: RequestCredentialProvider = NoOpRequestCredentialProvider()
): PushTokenRegistrationCoordinator = PushTokenRegistrationCoordinator(
    installationId = installationId,
    tokenSource = tokenSource,
    registrar = HttpDeviceTokenRegistrar(config, credentials)
)
```

Then expose it from `AppContainer` and call `register()` after login and
`unregister()` before clearing the session on logout. The installation UUID
must be created once and persisted (DataStore) across process restarts. In
debug builds the wiring may use `FakePushTokenSource`; release must use the real
Firebase adapter, so `AppContainer` must not reference the debug-only fake.

### A.6 Remaining blocker

- No Firebase project, `google-services.json`, service account, OAuth token
  file, Google Services plugin, `firebase-messaging` dependency, or
  `FirebaseMessagingService` exists in this repository/environment. A real FCM
  token still cannot be minted or refreshed.
- Consequently there is no live token, no `PUT` with a real token, and no
  end-to-end FCM delivery proof. Tests cover only the HTTP contract and
  coordinator behavior with `FakePushTokenSource` and MockWebServer.
- The OAuth token lifecycle (mint/rotate) is deployment-owned; the backend has
  no refresh loop.


## Implementation update (2026-11-27)

Android FCM is now wired for the debug/demo build:

- Firebase project `ride-hailing-5451b`, Android app
  `dev.ridehailing.mobile`, `google-services.json` supplied locally (untracked).
- `com.google.gms.google-services` 4.6.0 is applied only when
  `android/app/google-services.json` exists; Firebase BOM 35.2.0 and
  `firebase-messaging` are in the app graph.
- `ToiFirebaseMessagingService` handles `onNewToken` and foreground notification
  rendering; channel `toi_updates`; Android 13 runtime permission requested.
- Debug builds subscribe to topic `toi-demo` for smoke tests without extracting
  a token. Token values are never logged or persisted.
- Verified FCM v1 `/messages:send` returns 200 and both the Xiaomi 2211133C and
  Samsung SM-X110 post the notification record.
- Backend FCM service-account JSON and a short-lived `access-token` exist only
  outside the repository (`D:\trainfactory`). The Notification compose profile
  is not started/validated yet.
- Still pending: backend `FCM_PROJECT_ID`/secret mount, `compose.notification.yaml`
  bring-up, and a backend-origin notification test. Production
  credentials/Firebase project are separate.

## Token registration lifecycle (wired 2026-11-27)

Registration and unregistration now run from the Android composition root; no
backend product code changed.

- `DefaultAppContainer` constructs one `PushTokenRegistrationCoordinator` from
  `InstallationIdProvider` (app-owned UUID persisted in SharedPreferences),
  `FirebasePushTokenSource`, and the existing `HttpDeviceTokenRegistrar`.
  `AppContainer.pushTokenCoordinator` stays nullable so test/fixture containers
  are unaffected.
- `RideHailingNavHost` registers on an authenticated cold start (authenticated
  `sessionState` or a Rider/Driver initial root) through a `LaunchedEffect` keyed
  by the coordinator and a stable boolean, so recomposition cannot loop. The
  process-retained coordinator's duplicate-token guard makes Activity recreation
  a local no-op.
- Login success launches `register()` in the composition scope before the
  existing graph navigation, which does not wait for it. Both Rider and Driver
  `onSessionEnded` callbacks launch `unregister()` before the unchanged
  `navigate(AuthGraph) { popUpTo(...) { inclusive = true } }`.
- Registration/unregistration results are intentionally ignored: failure never
  blocks navigation, and the token is never logged or included in a message.
- Token hand-off: `ToiFirebaseMessagingService.onNewToken` writes
  `FirebasePushTokenStore`; `FirebasePushTokenSource.currentToken()` reads that
  store, then `FirebaseMessaging.token`, and clears nothing on failure. The
  service has no container reference, so the next authenticated `register()`
  sends the stored token; `onNewToken` is not guaranteed after process death.

### Backend environment for the opt-in stack

`compose.notification.yaml` needs the host-side variables below; the container
receives them as `Fcm__ProjectId` and `Fcm__AccessTokenFile`, plus
`Registration__Enabled=true`, `Messaging__Enabled=true`, `Auth__*`, and the
RabbitMQ settings.

```sh
export FCM_PROJECT_ID=ride-hailing-5451b
export FCM_SECRET_DIRECTORY=/secure/fcm          # must contain access-token
docker compose -f compose.notification.yaml up
```

The service-account JSON and the short-lived `access-token` exist only outside
this repository (currently `D:\trainfactory`). They must never be copied into
the worktree or committed; `google-services.json` is likewise untracked.

### Safe FCM v1 topic test

Verified 2026-11-27: `/messages:send` to topic `toi-demo` returned HTTP 200, and
both the Xiaomi 2211133C and Samsung SM-X110 posted the notification. This
proves Firebase credentials and client rendering; it does not exercise the
backend Notification worker. The command prints only the status code, never the
bearer token (avoid `set -x` and never `cat` the token into logs).

```sh
curl -sS -o /dev/null -w '%{http_code}\n' \
  -X POST "https://fcm.googleapis.com/v1/projects/${FCM_PROJECT_ID}/messages:send" \
  -H "Authorization: Bearer $(cat "${FCM_SECRET_DIRECTORY}/access-token")" \
  -H "Content-Type: application/json" \
  --data '{"message":{"topic":"toi-demo","notification":{"title":"TỚI smoke test","body":"FCM v1 topic test"}}}'
```

Expected output: `200`. On Windows run this in Git Bash with
`FCM_SECRET_DIRECTORY=/d/trainfactory/<secret-dir>`.

Remaining backend-origin step: start the profile above, register a real
Rider/Driver installation (PUT 204, DELETE 204), then trigger a Notification
worker send and confirm delivery. Backend-origin FCM delivery is still unproven.

## Service-account authentication (backend, 2026-11-27)

The Notification worker no longer depends on an externally rotated access-token
file. `IFcmAccessTokenProvider` has two implementations selected at startup:

- `Fcm:ServiceAccountFile` / `FCM_SERVICE_ACCOUNT_FILE` (preferred) reads a
  Google service-account JSON from the read-only secret mount, signs an RS256
  assertion for `https://www.googleapis.com/auth/firebase.messaging`, exchanges
  it at the service account's `token_uri`, and caches the access token until
  60 seconds before expiry. The JSON is re-read on every refresh, so replacing
  the file rotates the signing key without a restart.
- `Fcm:AccessTokenFile` / `FCM_ACCESS_TOKEN_FILE` remains the fallback: a
  short-lived token file read on every send and rotated atomically by
  deployment, exactly as before.
- If both are configured, the service account wins. If neither is configured,
  startup fails instead of sending unauthenticated requests.
- A missing, unreadable, empty or invalid credential file, or a token-endpoint
  failure, is a retryable delivery outcome: the durable job keeps its bounded
  retries and no FCM request is made. Caller cancellation still propagates.
  Token and private-key values are never logged, recorded or returned.
- The existing `FcmSender` payload, error classification, metrics and
  `UNREGISTERED` handling are unchanged.

### Compose/env for the opt-in stack

```sh
export FCM_PROJECT_ID=ride-hailing-5451b
export FCM_SERVICE_ACCOUNT_FILE=/run/secrets/fcm/service-account.json
export FCM_SECRET_DIRECTORY=/secure/fcm       # mounted at /run/secrets/fcm
export AUTH_ISSUER=... AUTH_AUDIENCE=... AUTH_SIGNING_KEY=...
export RABBITMQ_PASSWORD=...
docker compose -f compose.notification.yaml up
```

`compose.notification.yaml` maps `FCM_SERVICE_ACCOUNT_FILE` to
`Fcm__ServiceAccountFile`, defaulting to the container path above, and
`FCM_ACCESS_TOKEN_FILE` to `Fcm__AccessTokenFile`. To use the legacy fallback
instead, set `FCM_SERVICE_ACCOUNT_FILE=` (explicitly empty) and place
`access-token` in `FCM_SECRET_DIRECTORY`.

The service-account JSON and any access token exist only outside the repository
and must never be copied into the worktree or committed. Prefer a
least-privilege service account with only `cloudmessaging.messages.create`
(e.g. `roles/firebasecloudmessaging.admin` is broader than necessary), keep the
mount read-only, and do not print the file or token in shell traces. Minting is
tested with a generated ephemeral key, a fake clock and a fake HTTP handler;
no live Google/FCM network call is made by the test suite, and live
backend-origin delivery remains unproven.

## Backend-origin FCM smoke runbook (2026-11-27)

Script: `scripts/demo/fcm-backend-smoke.ps1` (new; no backend/Android/compose
product files changed). It starts/reconciles only the `notification` compose
service with `--no-deps`, mounts the service-account directory read-only, mints
a short Rider JWT with `scripts/local-integration/mint-token.py`, exercises the
real registration API, then creates one isolated Rider Trip so Trip's real
outbox emits `NotificationRequested`. It never prints JWTs, FCM tokens, broker
passwords or service-account contents.

### Commands

```powershell
# Default main-stack gate: http://127.0.0.1:8080/health/ready
pwsh -NoProfile -File scripts/demo/fcm-backend-smoke.ps1

# If the integration gateway is mapped elsewhere (for example GATEWAY_PORT=8090):
pwsh -NoProfile -File scripts/demo/fcm-backend-smoke.ps1 `
  -GatewayBaseUrl http://127.0.0.1:8090

# Full delivery proof using a connected debuggable app (token never printed):
pwsh -NoProfile -File scripts/demo/fcm-backend-smoke.ps1 `
  -GatewayBaseUrl http://127.0.0.1:8090 `
  -UseDeviceTokenFromAdb -DeviceSerial fa9ccb21 -RequireDelivery

# No containers/APIs touched; validates the compose overlay and reports health:
pwsh -NoProfile -File scripts/demo/fcm-backend-smoke.ps1 -WhatIf
```

`-DeviceToken <token>` also accepts an explicit real FCM token without adb.
Without either, the script registers a synthetic token and reports `PARTIAL`:
the backend-origin FCM call is still attempted, but FCM rejects the synthetic
token with `INVALID_ARGUMENT`, so no delivery is claimed. Use `-RequireDelivery`
to make a non-`Delivered` outcome fail.

### Credentials, mount and env

- `FCM_PROJECT_ID=ride-hailing-5451b`.
- `FCM_SECRET_DIRECTORY=<host directory containing the JSON>`; Compose mounts
  it read-only at `/run/secrets/fcm`.
- `FCM_SERVICE_ACCOUNT_FILE=/run/secrets/fcm/<actual JSON filename>`; the
  script uses the real filename because the product mount is a directory (the
  README requires a directory for atomic rotation). If the deployment names the
  file `service-account.json`, the Compose default path applies.
- `AUTH_ISSUER`, `AUTH_AUDIENCE`, `AUTH_SIGNING_KEY` are mapped from
  `INTEGRATION_AUTH_*` in `.env`; `RABBITMQ_*` and DB passwords come from `.env`.
- Fallback only: if the JSON is unavailable, the script selects
  `FCM_ACCESS_TOKEN_FILE` by setting `FCM_SERVICE_ACCOUNT_FILE` to an explicit
  empty value and mounts the access-token directory read-only.

Secret rule: never copy the service-account JSON, access token, JWTs or FCM
tokens into the worktree, a chat, a command line, or logs. The JSON remains in
`D:\trainfactory` and is only bind-mounted read-only. `-UseDeviceTokenFromAdb`
reads a debug app's Firebase token via `run-as`; it is debug-only and must not
be used on release devices.

### Expected registration codes

| Step | Expected |
| --- | --- |
| `PUT /notifications/installations/{guid}` with Rider JWT | 204 |
| `DELETE` same installation with Rider JWT | 204 |
| `PUT` without `Authorization` | 401 |
| Re-`PUT` (left active for the send) | 204 |

The Notification registration API is served on the opt-in loopback port 8086
(`compose.notification.yaml`). The Gateway does not route `/notifications`.

### Backend-origin producer (no test-send endpoint)

There is no `POST /notifications/test-send` or equivalent product route. The
only backend-origin producer is Trip:
`TripDbContext.StageTripIntents` adds one `NotificationRequested` outbox row per
Trip version (`notify/{version}`); the Trip relay publishes it to
`notification.commands.v1`; `NotificationPipeline.EnqueueAsync` fans it out to
active `device_registrations`; `FcmSender` sends to each registered token. The
script creates a Trip through `POST /rides` (201) and polls
`notification_jobs` for the result. Direct FCM v1 topic `toi-demo` 200 proves
project credentials and client rendering only; it is not backend-origin.

### Observed result (2026-11-27)

Against the integration project with the gateway on host port 8090 and the
Notification worker on 8086:

- Registration: PUT 204, DELETE 204, anonymous PUT 401, re-PUT 204.
- Backend-origin with a real debug-device token: `notification_jobs.state=Delivered`,
  attempts 1. `Delivered` means FCM accepted the v1 send (HTTP 200); the
  Notification payload is data-only, so the app's notification-display path is
  not exercised. This is the full backend-origin proof.
- Synthetic-token control: `PermanentFailure`, attempts 1 (FCM
  `INVALID_ARGUMENT`), no delivery claim. A retryable state would instead
  indicate service-account/OAuth/network failure.
- The default 8080 check failed because the running integration gateway was
  mapped to 8090; pass `-GatewayBaseUrl` when the stack uses another host port.

The test creates one isolated `fcm-smoke-*` Rider Trip and cancels it
(best-effort, bounded retries); it can briefly appear as an offer to an online
demo driver. It does not recreate or stop postgres, rabbitmq, trip, driver,
matching or gateway and does not reset their data.
