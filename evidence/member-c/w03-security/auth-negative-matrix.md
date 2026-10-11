# W3 security baseline and handoff

Reusable `AddRideBearer` validates issuer/audience/signature/lifetime and explicit
Rider/Driver/Admin policies. Security.Tests executes HTTP negative cases against
ASP.NET TestServer: missing, expired, wrong signing key, wrong role, issuer and
audience; valid Rider still cannot access Driver/Admin. Fixture keys are test only.

Identity issuance and route integration belong to the team; main currently has
health-only services. This PR does not claim live end-to-end authentication.
A/B must review signing/claims configuration before integrating protected routes.

Real RabbitMQ and PostgreSQL tests use separate disposable containers, random host
ports and no shared volumes. Database isolation tests connect with a non-superuser.
CI artifacts retain TRX results; runtime execution is pending until Actions pass.

## Mobile registration draft (review with D)

Authenticated user + device installation identify a registration. Associate role
with the authenticated account, replace FCM token on refresh, invalidate on logout
or provider rejection. Tokens are secrets and never notification payload fields.
A signal contains resourceId/eventType and prompts authoritative refetch; it never
contains PIN, payment credentials or authoritative mutable state. No FCM send yet.

Second review: role alone is insufficient to derive actor identity (Docs 01
section 2.3). OnTokenValidated now rejects missing, blank or multiple subject
claims with 401. Added future-token, missing-expiration and unsigned-token cases.
