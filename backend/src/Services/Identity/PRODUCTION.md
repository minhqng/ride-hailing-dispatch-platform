# Identity Production Slice

> **Status:** production-shaped backend slice, **not a deployment claim**.
> It is implemented and covered by real PostgreSQL (Testcontainers) tests, but
> no production signing keys, secrets, deployment, live E2E, Android production
> client or self-service MFA UX are delivered here. The Development demo under
> `/auth/demo` is separate and remains Development-only.

Identity owns account, role, credential and session state in `identity_db`.
This slice adds persistent accounts, PBKDF2-HMAC-SHA512 password hashing,
short-lived HS256 access JWTs, opaque rotating refresh tokens, account disable,
and TOTP MFA with encrypted secrets at rest. The existing demo path is not
modified.

## Guard and configuration

The slice is mapped only when `Identity:Production:Enabled` is `true`
(default `false`). Enabling it fails startup unless all required settings are
present and valid; no secret is committed in `appsettings*.json`.

| Setting | Required | Meaning |
| --- | --- | --- |
| `Identity:Production:Enabled` | yes (to enable) | Maps `/auth` production endpoints. |
| `Authentication:Issuer` | yes | JWT issuer, also used as the MFA issuer fallback. |
| `Authentication:Audience` | yes | Access-token audience. The challenge audience is `<audience>:mfa-challenge`. |
| `Authentication:SigningKey` | yes | HS256 key, at least 32 UTF-8 bytes. Shared with other services' bearer validation. |
| `Identity:Production:AdminKey` | yes | At least 16 characters. Compared fixed-time to `X-Identity-Admin-Key`. |
| `Identity:Production:MfaEncryptionKey` | yes | Base64 for exactly 32 bytes; AES-256-GCM key for TOTP secrets. |
| `Identity:Production:MfaIssuer` | no | Label in the `otpauth://` URL; defaults to the JWT issuer. |
| `Identity:Production:AccessTokenMinutes` | no | Access-token lifetime, default `15`, allowed 1..60. |
| `Identity:Production:RefreshTokenDays` | no | Refresh-token lifetime, default `30`, allowed 1..90. |
| `Identity:Production:PasswordIterations` | no | PBKDF2 iterations, default `210000`, allowed 210000..1000000. |
| `ConnectionStrings:IdentityDatabase` | yes | Npgsql connection string for `identity_db` (`identity_app` role in compose). |
| `Identity:Database:MigrateOnStartup` | no | Applies the EF migration at startup; default `false`. |

Environment-variable form uses `__`, for example
`Identity__Production__AdminKey`, `Identity__Production__MfaEncryptionKey`,
`ConnectionStrings__IdentityDatabase`.

## Endpoints

Base path is `/auth`. Demo routes remain `/auth/demo` and are not part of this
contract. Error responses use `{ "code": "...", "message": "..." }` without
credential or account-existence details.

### POST `/auth/login` (anonymous)

```json
{ "accountIdentifier": "rider-1", "password": "<password>" }
```

- `200` with `{ accessToken, tokenType: "Bearer", expiresAt, refreshToken,
  refreshTokenExpiresAt, accountId, role }` when MFA is not enabled.
- `200` with `{ mfaRequired: true, challengeToken, expiresAt }` when MFA is
  enabled. The challenge token is a 5-minute JWT for the separate
  `<audience>:mfa-challenge` audience and cannot be used as an access token.
- `401` `INVALID_CREDENTIALS` for an unknown account or wrong password (the
  same generic response and PBKDF2 work in both cases).
- `423` `ACCOUNT_DISABLED` for a disabled account after a correct password.
- `400` `INVALID_REQUEST` when fields are missing.

### POST `/auth/mfa/verify` (anonymous)

```json
{ "challengeToken": "<token>", "code": "123456" }
```

Verifies the RFC 6238 TOTP code (HMAC-SHA1, 30-second step, 6 digits, ┬▒1 step)
and issues the same token pair as login. `401` `INVALID_MFA_CHALLENGE` for a
bad/expired challenge or unavailable MFA state; `401` `INVALID_MFA_CODE` for a
wrong code.

### POST `/auth/refresh` (anonymous)

```json
{ "refreshToken": "<opaque token>" }
```

Rotates the refresh token in one transaction: the presented row must be
unrevoked and unexpired, is revoked with a conditional update (so concurrent
rotation has exactly one winner), and a new row/token pair is issued. A reused,
revoked, expired or unknown token gets `401 INVALID_REFRESH_TOKEN`. The raw
token is never stored; only its SHA-256 hex hash is persisted.

### POST `/auth/logout` (bearer access token)

Revokes the refresh-token row named by the access token's `sid` claim. Returns
`204` and is idempotent. `/auth/session` immediately rejects the old access
token because its session row is revoked; other services validate JWT expiry
only (see boundaries).

### GET `/auth/session` (bearer access token)

Returns `{ accountId, role, expiresAt, mfaEnabled }` after checking the account
still exists/enabled and, when present, that the `sid` refresh-token row is
unrevoked and unexpired. `401 UNAUTHENTICATED` otherwise.

### Admin lifecycle (header `X-Identity-Admin-Key`)

| Endpoint | Body | Result |
| --- | --- | --- |
| `POST /auth/accounts` | `{ accountIdentifier, password, role }` | `201` created; `409 ACCOUNT_EXISTS`; password 8..1024 chars; role `Rider` or `Driver`. |
| `POST /auth/accounts/{id}/disable` | none | `200`; sets `Disabled`, revokes all live refresh tokens; `404` if absent. |
| `POST /auth/accounts/{id}/mfa/enroll` | none | `200` `{ accountId, secret, otpauthUrl, algorithm, digits, period }`; `409` if MFA already enabled. |
| `POST /auth/accounts/{id}/mfa/activate` | `{ code }` | Verifies TOTP and sets `MfaEnabled`; `409 MFA_NOT_ENROLLED`; `401 INVALID_MFA_CODE`. |

Missing or wrong admin key returns `401 UNAUTHORIZED_ADMIN`. There is no
self-service registration or MFA enrollment UI; admin lifecycle is the only
account-creation path in this slice.

## Schema and migration

Initial migration: `20261126090000_InitialIdentity` (hand-written because
`dotnet-ef` was unavailable while authoring; the model snapshot is included).

`identity_accounts`:

- `account_id` varchar(128) primary key
- `role` varchar(16)
- `password_hash`, `password_salt` text (base64; per-account 16-byte random salt)
- `iterations` integer (PBKDF2-HMAC-SHA512 parameters stored per account)
- `disabled` boolean
- `mfa_secret_encrypted` text nullable (AES-256-GCM: nonce|tag|ciphertext,
  account ID as associated data)
- `mfa_enabled` boolean
- `created_at`, `updated_at` timestamptz

`identity_refresh_tokens`:

- `id` uuid primary key (also the access token `sid`)
- `account_id` varchar(128) FK ΓåÆ `identity_accounts`, cascade delete
- `token_hash` varchar(64), unique index
- `expires_at`, `revoked_at` nullable, `created_at` timestamptz
- index `(account_id, expires_at)`

Apply with either:

```bash
# With dotnet-ef installed:
dotnet ef database update \
  --project backend/src/Services/Identity \
  --startup-project backend/src/Services/Identity \
  --connection "Host=...;Database=identity_db;Username=identity_app;Password=..."
```

or run the host with `Identity__Database__MigrateOnStartup=true` after setting
`ConnectionStrings__IdentityDatabase`. The Testcontainers suite proves the
migration applies from an empty database.

## Security boundaries and explicit non-claims

Implemented boundaries:

- PBKDF2-HMAC-SHA512 with per-account random salt, >=210k iterations, fixed-time
  comparison, and stored iteration count.
- Generic login failure response and a dummy PBKDF2 verification for unknown
  accounts.
- Opaque 256-bit refresh tokens, stored only as SHA-256 hashes, single-use
  rotation with concurrency-safe revocation.
- Disabled accounts cannot log in, refresh or use `/auth/session`.
- TOTP secrets encrypted at rest with AES-256-GCM under an externally supplied
  key; the key is validated at startup.
- Admin endpoints use a fixed-time header comparison.
- No production secret, key or credential is committed.

Not delivered / residual risks:

- **No deployment or live E2E claim.** Tests run an in-process host plus real
  PostgreSQL container.
- **Android production client and MFA UX are open.** No Android or presentation
  code was changed; the demo client still targets `/auth/demo`.
- Transport security is assumed at the ingress; the service does not terminate
  TLS itself.
- HS256 shared signing key only. No RS256/JWKS, key rotation or per-client keys.
- Access tokens are not centrally revocable in other services before expiry.
  Logout revokes the refresh row and this service's session check, but a
  previously issued access token remains valid for other JWT-only consumers
  until `exp`.
- Refresh reuse is rejected but does not revoke descendant tokens (no token
  family/fork detection beyond single-use rotation).
- No rate limiting, account lockout, breached-password screening, password
  reset, recovery codes or MFA recovery flow. TOTP replay within the ┬▒1 step
  window is not cached.
- Admin key is a static shared secret over an HTTP header; it needs network
  restriction and secret management outside this repo.
- Not a claim of production readiness, compliance, or complete identity
  platform coverage.

## Tests

Testcontainers needs a reachable Docker endpoint. If the daemon is exposed over
TCP, point `DOCKER_HOST` at it first:

```powershell
$env:DOCKER_HOST = "tcp://127.0.0.1:2375"
dotnet test backend/tests/Identity.Tests/Identity.Tests.csproj -c Release -m:1
```

`Identity.Tests` has 23 passing tests: the 10 existing Development demo /
health tests, 11 production-slice tests covering login success/failure,
disabled account and revocation, refresh rotation/reuse rejection, logout,
session, admin create/disable, MFA enroll/activate/challenge/verify, wrong MFA
code, migration/schema, the disabled-flag mapping guard, and the RFC 6238
vector, plus 2 configuration tests proving startup fails closed without the
required secrets.
