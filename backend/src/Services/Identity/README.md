# Identity

Authority: Account, role, token/session.

Database: identity_db.

Dependencies: BuildingBlocks only; never another deployable service.

Owner: C with A.

## Modes

- **Foundation** (default): health/info plus the shared bearer baseline.
- **Development demo** (`Identity:DevelopmentDemo:Enabled`, Development host
  only): `/auth/demo` with configured demo accounts and process-memory
  sessions. Not production identity. See `docs/identity-demo.md`.
- **Production slice** (`Identity:Production:Enabled`, default `false`):
  persistent PostgreSQL accounts, PBKDF2-HMAC-SHA512 passwords, HS256 access
  JWTs, opaque rotating refresh tokens, account disable, and TOTP MFA with
  AES-GCM encrypted secrets. Admin lifecycle endpoints use
  `X-Identity-Admin-Key`. See `docs/identity-production.md` for the endpoint
  contract, required secrets/configuration, migration and security boundaries.

The production slice is backend-shaped and tested against real PostgreSQL; it
is not a deployment claim. No production key or credential is committed. The
Development demo remains separate and untouched under `/auth/demo`.
