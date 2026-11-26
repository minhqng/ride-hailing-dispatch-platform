# Development Identity Demo

> **Status:** Development-only vertical slice. **Not production identity.**
> This path exists so the Android app can authenticate locally against the
> Identity service and attach a bearer session to Gateway requests. It is not a
> production issuer, account store, password policy, or session platform.

The slice follows the documented identity boundary: Identity owns account/role
(docs/00 §2.2, §4.2), Android only renders the server-derived role (RHI-019),
and logout clears the local session and recovery hints without mutating Trip or
Driver business state (docs/00 §4.2, §524).

## Development-only guard

Demo routes are mapped **only** when both conditions hold:

1. the host environment is `Development`; and
2. `Identity:DevelopmentDemo:Enabled` is `true`.

Mapping them in any other environment returns `404`, even if the flag is set.
No production issuer, production key, or committed secret is introduced. The
demo password and HS256 signing key must come from environment/configuration;
the `Accounts` list in `appsettings.Development.json` contains only public demo
account IDs and roles.

Session records live in Identity process memory. A restart invalidates every
issued demo token; users simply log in again. That limitation is intentional
and is not acceptable production behavior.

## Contract

Base: Identity service (`IDENTITY_PORT`, default `8081`). Routes are prefixed
`/auth/demo` to make their scope obvious.

### POST `/auth/demo/login` (anonymous)

```json
{ "accountIdentifier": "rider-demo", "password": "<configured demo password>" }
```

Success `200`:

```json
{
  "accountId": "rider-demo",
  "role": "Rider",
  "sessionToken": "<HS256 JWT>",
  "expiresAt": "2026-11-26T13:00:00Z"
}
```

Failures: `400 INVALID_REQUEST` for a missing value; `401
INVALID_CREDENTIALS` for an unknown account or wrong password. The endpoint
performs the password comparison even for an unknown account.

The JWT carries `sub` (account ID), `role` (`Rider` or `Driver`), and `jti`
(session ID). Issuer, audience, lifetime, and signing key are configuration.

### GET `/auth/demo/session` (Bearer required)

Returns the current authoritative role:

```json
{ "accountId": "rider-demo", "role": "Rider", "expiresAt": "2026-11-26T13:00:00Z" }
```

`401 UNAUTHENTICATED` when the token is missing/expired, the signature is
invalid, or the session was revoked by logout.

### POST `/auth/demo/logout` (Bearer required)

Revokes the token's `jti` and returns `204`. Logout is idempotent for an
already-revoked but still signature-valid token. Subsequent
`/auth/demo/session` calls return `401`.

## Configuration

No values below are committed. Supply them via environment (or an untracked
`.env` used by Compose):

```text
Authentication__Issuer=ride-hailing-development
Authentication__Audience=ride-hailing-api
Authentication__SigningKey=<at least 32 random bytes>
Identity__DevelopmentDemo__Enabled=true
Identity__DevelopmentDemo__DemoPassword=<local demo password>
```

The same `Authentication__*` values must be given to every service that
validates the token (Gateway, Trip, Driver, Matching when used by the demo).
`appsettings.Development.json` supplies the public accounts:

| Account ID | Role |
| --- | --- |
| `rider-demo` | Rider |
| `driver-demo` | Driver |

For a local demo, choose a throwaway password such as `ride-demo-local` when
exporting `Identity__DevelopmentDemo__DemoPassword`; do not reuse it anywhere
else.

### Run Identity directly

```powershell
$env:ASPNETCORE_ENVIRONMENT = "Development"
$env:Authentication__Issuer = "ride-hailing-development"
$env:Authentication__Audience = "ride-hailing-api"
$env:Authentication__SigningKey = "<32+ random characters>"
$env:Identity__DevelopmentDemo__Enabled = "true"
$env:Identity__DevelopmentDemo__DemoPassword = "ride-demo-local"
dotnet run --project backend/src/Services/Identity/Identity.csproj --urls http://127.0.0.1:8081
```

Smoke check:

```powershell
$login = Invoke-RestMethod -Method Post http://127.0.0.1:8081/auth/demo/login `
  -ContentType application/json `
  -Body '{"accountIdentifier":"rider-demo","password":"ride-demo-local"}'
Invoke-RestMethod http://127.0.0.1:8081/auth/demo/session `
  -Headers @{ Authorization = "Bearer $($login.sessionToken)" }
```

## Compose demo overlay

`compose.demo.yaml` is a commit-ready overlay on top of `compose.integration.yaml`.
It adds only the Development Identity demo environment and inherits the
integration issuer/audience/signing key from the untracked `.env`; it is a local
demo, never a production deployment.

Prepare `.env` and mint/export the short-lived service tokens exactly as
`infra/integration/README.md` describes. Then, from the repository root:

```bash
docker compose -p ride-hailing-mobile-integration \
  -f compose.yaml -f compose.integration.yaml -f compose.demo.yaml \
  up -d --build postgres redis rabbitmq identity gateway trip driver matching
```

The overlay sets `ASPNETCORE_ENVIRONMENT=Development`, passes
`INTEGRATION_AUTH_ISSUER` / `INTEGRATION_AUTH_AUDIENCE` /
`INTEGRATION_AUTH_SIGNING_KEY` as `Authentication__*`, enables
`Identity__DevelopmentDemo__Enabled`, fixes
`Identity__DevelopmentDemo__DemoPassword=ride-demo-local` and sets a 60-minute
`SessionLifetimeMinutes`. The signing key stays in the untracked `.env`; the
demo password is a fixed local value, not a secret or a production credential.

Demo accounts:

| Account ID | Role |
| --- | --- |
| `rider-demo` | Rider |
| `driver-demo` | Driver |

The demo-only password is `ride-demo-local`. Never reuse or expose it outside
this local Development demo.

Use an Android **debug** build; release builds keep the fail-closed repository.
The emulator reaches the host Identity port at `http://10.0.2.2:8081/`.

Teardown uses the documented script from `infra/integration/README.md`; it
forces the integration project name and preserves the normal local stack:

```bash
bash scripts/local-integration/teardown.sh
# --volumes removes only ride-hailing-mobile-integration volumes.
bash scripts/local-integration/teardown.sh --volumes
```

## Android slice

New files (all under `android/data/src/main/java/dev/ridehailing/mobile/data/auth/development/`):

- `DevelopmentIdentitySession.kt` — session value and `DevelopmentSessionStore`
  seam; default is in-memory.
- `DevelopmentIdentityApi.kt` — Retrofit contract for the three endpoints.
- `DevelopmentAuthRepository.kt` — existing `AuthRepository` implementation:
  server-derived role, session reconciliation, server revocation on logout, and
  the existing lifecycle/recovery invalidation ordering.
- `DevelopmentRequestCredentialProvider.kt` — existing
  `RequestCredentialProvider` implementation returning `Authorization: Bearer
  <token>` only while a live session exists.
- `DevelopmentIdentityDemo.kt` — composition helper. It refuses non-debug
  `TransportConfig` and shares one store between repository and provider.

No production graph changes were made: `DataModule` and `AppContainer` are
untouched. The production `DefaultAuthRepository` still fails closed.

### Parent wiring required

1. In `android/data/.../di/DataModule.kt`, thread an optional credential
   provider into the HTTP factories and pass it to
   `HttpClientFactory.createOkHttpClient`:
   - `createTripRepository(..., credentials: RequestCredentialProvider = NoOpRequestCredentialProvider())`
   - `createDriverRepository(..., credentials: RequestCredentialProvider = NoOpRequestCredentialProvider())`
   - `createDriverLocationUploader(..., credentials: RequestCredentialProvider = NoOpRequestCredentialProvider())`
   - `createDriverAcceptCommands(...)` already accepts `credentials`; use it
     when building its `OkHttpClient` instead of ignoring it.

2. In `android/app/.../di/AppContainer.kt`, create the demo only for debug and
   fall back to the existing fail-closed repository otherwise:

```kotlin
private val identityDemo =
    if (transportConfig.isDebug) DevelopmentIdentityDemo.create(
        transportConfig = transportConfig,
        identityBaseUrl = "http://10.0.2.2:8081/",
        demoPassword = BuildConfig.IDENTITY_DEMO_PASSWORD,
        lifecycleInvalidation = { driverLifecycleSessionStore.invalidate() },
        localStateCleanup = { recoveryPreferencesRepository.clearAll() }
    ) else null

override val authRepository: AuthRepository =
    identityDemo?.authRepository
        ?: DataModule.createAuthRepository(driverLifecycleSessionStore, recoveryPreferencesRepository)
override val sessionProvider: SessionProvider = authRepository
```

   `BuildConfig.IDENTITY_DEMO_PASSWORD` must come from an untracked local/debug
   property; do not commit the password.

3. Pass `identityDemo.credentialProvider` to the Trip/Driver factories above so
   those requests carry the same token. Gateway must validate with the same
   issuer/audience/key; the integration overlay's existing `Authentication__*`
   and `Services__*` settings cover this when `identity` is included.

## What this is not

- Not a production identity provider, registration system, SSO, KYC, password
  policy, refresh-token flow, MFA, or account-recovery flow. This document
  describes the demo only; a separate opt-in production slice exists under
  `/auth` (see below).
- Not durable: sessions and revocations are process memory only.
- Not a production role source: accounts are static configuration and a single
  shared demo password exists only for local demonstration.
- Not multi-device/session analytics; logout revokes one token and no
  administrative session inventory exists.
- Not a change to Trip/Driver/Payment authority; those services still validate
  the bearer token and own their business decisions.

## Tests

Backend demo/health tests use an in-process host and need no Docker. The
production-slice tests in the same project use Testcontainers PostgreSQL:

```powershell
dotnet test backend/tests/Identity.Tests/Identity.Tests.csproj -c Release --nologo
```

Demo coverage: role issuance, JWT claims, wrong/unknown credentials, session
lookup, logout revocation, missing token, disabled flag, and non-Development
mapping. Production coverage is listed in `backend/src/Services/Identity/PRODUCTION.md`.

Android (JVM MockWebServer):

```powershell
cd android
./gradlew :data:testDebugUnitTest --tests "dev.ridehailing.mobile.data.auth.development.*"
```

Covers login, server-derived role, bearer attachment, session reconciliation,
logout revocation/header, credential clearing, rejected login, revoked session,
and expiry.

## Production identity slice (separate, fail-closed)

The production slice is opt-in with `Identity__Production__Enabled=true`
(default `false`). When disabled, its `/auth/login`, `/auth/refresh`,
`/auth/session`, `/auth/logout`, `/auth/mfa/*` and admin routes are not mapped
(404). Enabling it without the required configuration stops Identity at startup
instead of issuing unverifiable tokens. Demo routes under `/auth/demo` remain
independent and still require the Development host plus
`Identity__DevelopmentDemo__Enabled=true`.

Compose passes the following variables through the untracked `.env`; no value
is committed:

| Compose/env variable | Configuration key | Required when production is enabled |
| --- | --- | --- |
| `IDENTITY_DB_PASSWORD` | `ConnectionStrings__IdentityDatabase` (password) | yes (also required by the base Postgres service) |
| `IDENTITY_AUTH_ISSUER` | `Authentication__Issuer` | yes |
| `IDENTITY_AUTH_AUDIENCE` | `Authentication__Audience` | yes |
| `IDENTITY_AUTH_SIGNING_KEY` | `Authentication__SigningKey` | yes (HS256, at least 32 bytes) |
| `IDENTITY_ADMIN_KEY` | `Identity__Production__AdminKey` | yes (at least 16 characters) |
| `IDENTITY_MFA_ENCRYPTION_KEY` | `Identity__Production__MfaEncryptionKey` | yes (base64 for exactly 32 bytes) |
| `IDENTITY_PRODUCTION_ENABLED` | `Identity__Production__Enabled` | set to `true` to map `/auth` |
| `IDENTITY_DB_MIGRATE_ON_STARTUP` | `Identity__Database__MigrateOnStartup` | optional; applies the EF migration at startup |

The database role `identity_app` and database `identity_db` are created by
`infra/postgres/init/01-roles.sh`; the compose connection string uses
`Host=postgres;Database=identity_db;Username=identity_app`. Apply migrations
with `IDENTITY_DB_MIGRATE_ON_STARTUP=true` or `dotnet ef database update`.

Demo password: the direct-run/demo host uses
`Identity__DevelopmentDemo__DemoPassword`; the integration demo overlay fixes
the non-secret local value `ride-demo-local`. Never reuse it outside the local
Development demo. See `backend/src/Services/Identity/PRODUCTION.md` for the
production endpoint contract, schema and security boundaries.
