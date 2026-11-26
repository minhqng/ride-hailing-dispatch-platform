# FCM client token registration plan

Status: transport slice implemented; Firebase client integration blocked.

Scope: Android data-layer registration of a push token for this installation with
the Notification authority. This slice deliberately adds **no Firebase SDK**.
FCM delivery is a latency signal only; canonical refetch remains the recovery
mechanism (ARCH-RH-005).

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
