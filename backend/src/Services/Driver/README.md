# Driver

Authority: Driver/Vehicle/availability/reservation/current-trip.

Database: driver_db.

Dependencies: BuildingBlocks only; never another deployable service.

Owner: B.

## Authenticated session recovery

Driver session continuity follows Doc01 §1.5. `GET /driver/state` exposes the
current `sessionEpoch` (legacy rows start at zero), alongside the existing
business state. It does not issue or replace a session.

`POST /driver/session-recoveries` accepts
`{ "requestId": "<UUID>", "expectedEpoch": 0, "expectedVersion": 7 }`.
The Driver owner comes exclusively from the authenticated Driver principal.
The operation compares epoch and business version under the Driver row lock,
then returns `{ "requestId": "<UUID>", "sessionId": "<server UUID>", "epoch": 1 }`.
It preserves business version/status, Trip and reservation identities, and the
business-state timestamp. Recovery works in OFFLINE, AVAILABLE, RESERVED and
ON_TRIP; it grants no release, acceptance or Trip transition.

Persist request identity before sending. After response loss, use
`GET /driver/session-recoveries/{requestId}` for the same authenticated owner,
or replay the original POST. Current grant replay returns the same result;
changed expectations for an already granted request conflict. Missing operations
return 404; retired grants return 409 and cannot silently rotate again. A fresh
recovery operation requires an explicit new request and current expectations.
After adopting a grant, refetch Driver/Trip authority before resuming work.

Lifecycle and location bodies accept optional `sessionEpoch`, default zero for
legacy callers. After recovery, both the exact epoch and server-issued session
id are required. The new session starts command ordering at sequence zero;
retired sessions cannot mutate lifecycle or authoritative location acceptance.
Location identity/sequence and exact accepted sample are committed under the
same owning-row lock as session rotation. Genuine sample retries may repair a
failed Redis projection after the database transaction ends. Redis never decides
Driver session, business version or sample acceptance.

Production currently registers the existing Driver authorization policy but no
bearer-token validation scheme. These routes therefore remain fail closed until
the actual Identity integration is configured. Test-host authentication proves
route ownership/role checks only; it is not a live authenticated deployment.

## Migration and projection rollout

Apply `20261019090000_AddDriverSessionRecovery` through the repository migration
workflow before enabling recovery traffic. It preserves legacy fences and adds
epoch zero, durable request bindings, and accepted-location evidence. Drain old
Driver binaries/writers before enabling positive epochs; old binaries do not
understand the new authority fence. Do not serve recovery traffic across mixed
old/new Driver authorities.

Redis projection library `driver_projection_v3` uses distinct function names and
can load alongside v2 without replacing it. Existing PostgreSQL-domain v2
metadata is interpreted as epoch zero; legacy Redis-authority metadata remains
rejected under the existing cutover policy. V3 rejects lower epochs before
projection writes, and recovery publishes a monotonic epoch fence outside the
database transaction. Retire v2 writers first and remove the old library only
after confirming no callers remain. Redis outages degrade discovery only;
recovery replay/lookup and current accepted-sample replay can repair the
projection. No network call occurs inside the Driver database transaction.

The migration's Down path refuses rollback once any positive epoch exists:
dropping that fence would let retired authority become valid again. Preserve
recovery bindings and use an explicitly reviewed fenced rollback/migration if
recovery has been used; reverting the application to an old binary is unsafe.
The reservation-decision migration has its own independent rollback guard.
