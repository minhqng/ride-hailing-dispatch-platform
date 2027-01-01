# Identity production mode

Contract of the production `/auth` endpoints: configuration, requests, error
codes, schema and security boundaries. For an overview of the service see
[README.md](README.md). The Development demo under `/auth/demo` is separate and
not part of this contract.

Identity owns account, role, credential and session state in `identity_db`:
persistent accounts, PBKDF2-HMAC-SHA512 password hashing, short-lived HS256
access JWTs, opaque rotating refresh tokens, Driver approval, account disable and
TOTP MFA with secrets encrypted at rest.

## Configuration

The endpoints are mapped only when `Identity:Production:Enabled` is `true`
(default `false`). Enabling it fails startup unless all required settings are
present and valid; no secret is committed in `appsettings*.json`.

| Setting | Required | Meaning |
| --- | --- | --- |
| `Identity:Production:Enabled` | yes (to enable) | Maps the `/auth` production endpoints. |
| `Authentication:Issuer` | yes | JWT issuer, also used as the MFA issuer fallback. |
| `Authentication:Audience` | yes | Access-token audience. The challenge audience is `<audience>:mfa-challenge`. |
| `Authentication:SigningKey` | yes | HS256 key, at least 32 UTF-8 bytes. Shared with other services' bearer validation. |
| `Identity:Production:AdminKey` | yes | At least 16 characters. Compared in fixed time with `X-Identity-Admin-Key`. |
| `Identity:Production:MfaEncryptionKey` | yes | Base64 for exactly 32 bytes; AES-256-GCM key for TOTP secrets. |
| `Identity:Production:MfaIssuer` | no | Label in the `otpauth://` URL; defaults to the JWT issuer. |
| `Identity:Production:AccessTokenMinutes` | no | Access-token lifetime, default `15`, allowed 1..60. |
| `Identity:Production:RefreshTokenDays` | no | Refresh-token lifetime, default `30`, allowed 1..90. |
| `Identity:Production:PasswordIterations` | no | PBKDF2 iterations, default `210000`, allowed 210000..1000000. |
| `ConnectionStrings:IdentityDatabase` | yes | Npgsql connection string for `identity_db` (`identity_app` role in compose). |
| `Identity:Database:MigrateOnStartup` | no | Applies the EF migrations at startup; default `false`. |

Environment-variable form uses `__`, for example
`Identity__Production__AdminKey`, `Identity__Production__MfaEncryptionKey`,
`ConnectionStrings__IdentityDatabase`.

## Endpoints

The base path is `/auth`. Error responses use `{ "code": "...", "message": "..." }`
without credential details.

An *account payload* is `{ accountId, role, approved, driverApproved, disabled,
displayName, phone, createdAt }`. A *token payload* is `{ accessToken,
tokenType: "Bearer", expiresAt, refreshToken, refreshTokenExpiresAt, accountId,
role, driverApproved, approved }`.

### POST `/auth/register` (anonymous, 10 requests/minute per IP)

```json
{ "accountIdentifier": "rider@example.com", "password": "<password>", "role": "Rider", "displayName": "Rider" }
```

- `201` with the account payload. The identifier is an email address or an E.164
  phone number; the password has 8..1024 characters; the role is `Rider` or
  `Driver`; `displayName` is optional, at most 100 characters.
- Riders are approved immediately. Drivers can sign in but stay unapproved until an
  admin approves the account.
- `400 INVALID_REQUEST`, `409 ACCOUNT_EXISTS`, `429 RATE_LIMITED`.

### POST `/auth/login` (anonymous)

```json
{ "accountIdentifier": "rider@example.com", "password": "<password>" }
```

- `200` with the token payload when MFA is not enabled.
- `200` with `{ mfaRequired: true, challengeToken, expiresAt, role,
  driverApproved }` when MFA is enabled. The challenge token is a 5-minute JWT for
  the separate `<audience>:mfa-challenge` audience and cannot be used as an access
  token.
- `401 INVALID_CREDENTIALS` for an unknown account or a wrong password (the same
  response and the same PBKDF2 work in both cases).
- `429 TOO_MANY_ATTEMPTS` after 5 failures for the same account and IP within 15
  minutes.
- `423 ACCOUNT_DISABLED` for a disabled account after a correct password.
- `400 INVALID_REQUEST` when fields are missing.

### POST `/auth/mfa/verify` (anonymous)

```json
{ "challengeToken": "<token>", "code": "123456" }
```

Verifies the RFC 6238 TOTP code (HMAC-SHA1, 30-second step, 6 digits, ±1 step) and
returns the token payload. `401 INVALID_MFA_CHALLENGE` for a bad or expired
challenge or an unavailable MFA state; `401 INVALID_MFA_CODE` for a wrong code.

### POST `/auth/refresh` (anonymous)

```json
{ "refreshToken": "<opaque token>" }
```

Rotates the refresh token in one transaction: the presented row must be unrevoked
and unexpired, is revoked with a conditional update (so concurrent rotation has
exactly one winner), and a new row/token pair is issued. A reused, revoked, expired
or unknown token gets `401 INVALID_REFRESH_TOKEN`. The raw token is never stored;
only its SHA-256 hex hash is persisted.

### POST `/auth/logout` (bearer access token)

Revokes the refresh-token row named by the access token's `sid` claim. Returns
`204` and is idempotent. `/auth/session` immediately rejects the old access token;
other services validate only the JWT itself (see
[Security boundaries](#security-boundaries)).

### GET `/auth/session` (bearer access token)

Returns `{ accountId, role, driverApproved, displayName, phone, approved, disabled,
expiresAt, mfaEnabled }` after checking that the account exists and is enabled and
that the `sid` refresh-token row is unrevoked and unexpired. `401 UNAUTHENTICATED`
otherwise.

### PATCH `/auth/me` (bearer access token)

Changes the caller's own `displayName` (at most 100 characters) and/or `phone`
(E.164); `null` or a blank value clears the field. Returns the account payload. Any
other property is rejected with `400 INVALID_REQUEST`, so role and approval cannot be
changed here. `409 PHONE_ALREADY_IN_USE` when another account has the phone number.

### Account administration (header `X-Identity-Admin-Key`)

| Endpoint | Body | Result |
| --- | --- | --- |
| `POST /auth/accounts` | `{ accountIdentifier, password, role, displayName? }` | `201` with the account payload, already approved; `409 ACCOUNT_EXISTS`; same password, role and name rules as registration. |
| `POST /auth/accounts/{id}/approve` | none | `200`; approves a Driver. The Driver signs in again to get a token with the approval. |
| `POST /auth/accounts/{id}/disable` | none | `200`; disables the account and revokes all its live refresh tokens. |
| `POST /auth/accounts/{id}/enable` | none | `200`; enables the account again. |
| `POST /auth/accounts/{id}/mfa/enroll` | none | `200` `{ accountId, secret, otpauthUrl, algorithm, digits, period }`; `409 MFA_ALREADY_ENABLED`. |
| `POST /auth/accounts/{id}/mfa/activate` | `{ code }` | Verifies the TOTP code and enables MFA; `409 MFA_NOT_ENROLLED`; `401 INVALID_MFA_CODE`. |

A missing or wrong admin key returns `401 UNAUTHORIZED_ADMIN`; an unknown `{id}`
returns `404 ACCOUNT_NOT_FOUND`. The MFA endpoints return `423 ACCOUNT_DISABLED` for a
disabled account.

## Access-token claims

`sub` (account id), `role`, `driverApproved`, `sid` (refresh-token row) and `jti`, plus
issuer, audience and expiry. Trip and Driver refuse Driver operations without an
approved claim.

## Schema

`identity_accounts`:

- `account_id` varchar(128) primary key
- `role` varchar(16)
- `password_hash`, `password_salt` text (base64; per-account 16-byte random salt)
- `iterations` integer (PBKDF2-HMAC-SHA512 parameter stored per account)
- `disabled` boolean, `approved` boolean (default true)
- `display_name` varchar(100) nullable
- `phone` varchar(32) nullable, unique when present
- `mfa_secret_encrypted` text nullable (AES-256-GCM: nonce|tag|ciphertext, account ID
  as associated data)
- `mfa_enabled` boolean
- `created_at`, `updated_at` timestamptz

`identity_refresh_tokens`:

- `id` uuid primary key (also the access token `sid`)
- `account_id` varchar(128) FK → `identity_accounts`, cascade delete
- `token_hash` varchar(64), unique index
- `expires_at`, `revoked_at` nullable, `created_at` timestamptz
- index `(account_id, expires_at)`

Apply the migrations with either:

```bash
# With dotnet-ef installed:
dotnet ef database update \
  --project backend/src/Services/Identity \
  --startup-project backend/src/Services/Identity \
  --connection "Host=...;Database=identity_db;Username=identity_app;Password=..."
```

or run the host with `Identity__Database__MigrateOnStartup=true` after setting
`ConnectionStrings__IdentityDatabase`.

## Security boundaries

- PBKDF2-HMAC-SHA512 with a per-account random salt, at least 210,000 iterations and
  fixed-time comparison.
- Generic login failure response and a dummy PBKDF2 verification for unknown
  accounts.
- Opaque 256-bit refresh tokens, stored only as SHA-256 hashes, single-use rotation
  with concurrency-safe revocation.
- Disabled accounts cannot log in, refresh or use `/auth/session`.
- TOTP secrets are encrypted at rest with an externally supplied key that is validated
  at startup.
- Admin endpoints use a fixed-time header comparison.

Known limits:

- Transport security is provided by the ingress; the service does not terminate TLS.
- One shared HS256 signing key; no RS256/JWKS, key rotation or per-client keys.
- Other services accept an access token until it expires, even after logout or
  disable. Logout revokes only the refresh row and this service's session check.
- A reused refresh token is rejected, but the tokens issued after it stay valid (no
  token-family detection).
- The login lockout and the registration limit live in process memory; several
  replicas would each keep their own counters.
- There is no password reset, breached-password screening, recovery code or MFA
  recovery flow. A TOTP code can be used again within its ±1 step window.
- The admin key is a static shared secret in an HTTP header; restrict network access
  to it and manage it outside the repository.

## Tests

`backend/tests/Identity.Tests` runs the production endpoints against PostgreSQL in
Testcontainers, which needs a reachable Docker endpoint. If the daemon is exposed over
TCP, point `DOCKER_HOST` at it first:

```powershell
$env:DOCKER_HOST = "tcp://127.0.0.1:2375"
dotnet test backend/tests/Identity.Tests/Identity.Tests.csproj -c Release -m:1
```
