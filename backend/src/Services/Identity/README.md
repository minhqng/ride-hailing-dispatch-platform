# Identity service

Owns accounts, roles, credentials and sessions. Issues the HS256 access tokens
that every other service validates.

- **Database:** `identity_db` (role `identity_app`).
- **Dependencies:** BuildingBlocks only.

## Modes

| Mode | Switch | Use |
|---|---|---|
| Production | `Identity:Production:Enabled=true` (`IDENTITY_PRODUCTION_ENABLED` in compose) | Persistent accounts used by the app in every real environment |
| Development demo | `Identity:DevelopmentDemo:Enabled` (Development host only, `compose.demo.yaml`) | `/auth/demo` with configured demo accounts and in-memory sessions for the debug APK |
| Foundation | neither | Health and info only |

## Production endpoints (`/auth`)

| Route | Access | Purpose |
|---|---|---|
| `POST /register` | Public, 10/min per IP | Self sign-up; Riders are active immediately, Drivers start pending approval |
| `POST /login` | Public | Access token (15 min) + rotating refresh token (30 days); MFA challenge when enabled |
| `POST /refresh`, `POST /logout` | Token holder | Rotate or revoke the refresh token |
| `GET /session`, `PATCH /me` | Authenticated | Current session; edit own display name and contact phone |
| `POST /mfa/verify` | MFA challenge token | Exchange a TOTP code for tokens |
| `POST /accounts`, `/accounts/{id}/approve`, `/disable`, `/enable`, `/mfa/enroll`, `/mfa/activate` | `X-Identity-Admin-Key` | Account administration |

- Passwords: PBKDF2-HMAC-SHA512 (≥ 210 000 iterations). Five failed logins per
  account and IP in 15 minutes lock login temporarily.
- Refresh tokens are opaque and stored hashed; reuse of a rotated token is
  rejected. Disabling an account revokes its sessions.
- Driver tokens carry an approval claim; Trip and Driver return
  `403 DRIVER_NOT_APPROVED` until an admin approves the account and the Driver
  signs in again.
- TOTP secrets are encrypted with AES-256-GCM (`MfaEncryptionKey`).

## Configuration

`Authentication:Issuer/Audience/SigningKey`,
`Identity:Production:AdminKey` (≥ 16 chars), `Identity:Production:MfaEncryptionKey`
(base64, 32 bytes), `ConnectionStrings:IdentityDatabase`,
`Identity:Database:MigrateOnStartup`. Startup fails if production mode is on and
a required value is missing. The full contract (token lifetimes, error codes,
migration notes) is in [PRODUCTION.md](PRODUCTION.md).

Tests: `backend/tests/Identity.Tests` (PostgreSQL via Testcontainers).
