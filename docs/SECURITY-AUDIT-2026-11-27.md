# Security Audit — 2026-11-27

`docs/SECURITY-AUDIT-2026-11-27.md` · Read-only static review; no runtime tests.

**Counts:** Critical 0 · High 0 · Medium 2 · Low 3

**M1 — No rate limiting or login lockout.** `backend/src/Services/Identity/IdentityEndpoints.cs:33`; no `AddRateLimiter` exists in any service host. Enables password guessing, credential stuffing, quote/registration spam. Add per-IP and per-account limits plus lockout.

**M2 — CI/container supply chain.** `.github/workflows/backend.yml:12-16` and all workflows omit `permissions:`; actions use mutable tags (`actions/checkout@v4`); `backend/Dockerfile:6,13` uses floating `dotnet:10.0` images and runs as root. Add `permissions: contents: read`, pin action SHAs and image digests, add non-root `USER`.

**L1 — Development mutating routes.** Unauthenticated Payment dev endpoints (`backend/src/Services/Payment/Program.cs:85,128,137`) and Matching diagnostics (`backend/src/Services/Matching/Program.cs:275`) activate when `ASPNETCORE_ENVIRONMENT=Development`, as in `compose.yaml:165,241`. Loopback-only, but local tampering is possible. Gate them behind an explicit demo flag.

**L2 — Gitignore gaps.** `.gitignore:29` ignores `.env` but not `service-account*.json`, `access-token`, `*.pem`, `*.key`; FCM consumes these. Add patterns.

**L3 — Demo-only exposure.** Fixed password `ride-demo-local` (`compose.demo.yaml:31`), fixed demo subjects, debug topic `toi-demo` (`android/app/src/main/java/dev/ridehailing/mobile/notification/ToiFirebaseMessagingService.kt:36`), tokens passed via intent extras (`ToiDemoActivity.kt:47`). Keep release builds free of these.

**Verified:** no tracked secrets/JWTs/private keys; read-only external secret mount (`compose.notification.yaml:21-25`); HS256 with issuer, audience, lifetime and zero skew (`BearerBaseline.cs:16-39`); role and ownership checks; parameterized SQL; coordinate ranges (`GeoPoint.cs:15-25`).

**Not verified:** git history, deployed environment/TLS, GitHub default token permissions, release Android manifest.
