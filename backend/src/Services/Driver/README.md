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

Redis projection library `driver_projection_v4` uses distinct function names and
can load alongside v2/v3 without replacing them. Existing PostgreSQL-domain v2/v3
metadata is interpreted as epoch zero; legacy Redis-authority metadata remains
rejected under the existing cutover policy. V4 rejects lower epochs before
projection writes, and recovery publishes a monotonic epoch fence outside the
database transaction. Retire v2/v3 writers first and remove the old libraries only
after confirming no callers remain. Redis outages degrade discovery only;
recovery replay/lookup and current accepted-sample replay can repair the
projection. No network call occurs inside the Driver database transaction.

The migration's Down path refuses rollback once any positive epoch exists:
dropping that fence would let retired authority become valid again. Preserve
recovery bindings and use an explicitly reviewed fenced rollback/migration if
recovery has been used; reverting the application to an old binary is unsafe.
The reservation-decision migration has its own independent rollback guard.

Authenticated location ingress accepts AVAILABLE, ON_TRIP and RESERVED with the
same durable session, epoch, sequence and sample-identity guards. OFFLINE
remains rejected: 01 §11.2 forbids silent offline background tracking. ON_TRIP
and RESERVED samples update location metadata only and never enter GEO; a
RESERVED sample leaves the derived status, the reservation and the assignment
untouched, and keeps the last authoritative position fresh for the release
re-index. V4 also fences delayed busy-state samples across completion: only an
AVAILABLE sample at the exact retained Driver version may restore candidate
eligibility. Drain v3 writers before enabling ON_TRIP ingress; retaining a v3
writer would bypass that new completion fence. Status-only transitions supply
no coordinates.

## Local authoritative Outbox

Apply `20261022020721_AddDriverOutbox` before running this Driver build.
GoOnline, GoOffline, Reserve and exact Release insert one outgoing intent in
their existing authoritative PostgreSQL transaction. Exact replays, negative
decisions, session/fence-only updates and location samples add no lifecycle event.
Release emits `DriverReservationReleased`, without a second `DriverAvailable`.

The [v1 local contracts](Messaging/DriverTransitionEvents.cs) reuse
`MessageEnvelopeV1`. Optional reservation lineage is frozen on first success;
legacy nulls remain null and replay never backfills events. Release recovers the
original round and correlation, but only its own command may supply causation.
Missing correlation intentionally fails shared envelope publication validation;
missing round also fails Trip's reservation-fact validation. These rows are local
intents awaiting an approved source/consumer contract.

`DriverOutboxStore` provides local `SKIP LOCKED` claims and token/worker/expiry
settlement. Its required `OutboxDeliveryOptions` validates attempt budget, lease
duration and retry delay; no production relay is registered. Database
constraints and an immutable-intent trigger keep delivery changes separate from
business identity. Only a positive `PublishOutcome.Confirmed` settlement sets
`SENT`; core store tests simulate that result. The optional
[isolated relay](Messaging/README.md#disposable-relay-proof) adds real broker
confirmation tests and eligibility-aware claims; it has no production mode.

Publication remains disabled. Trip now consumes `DriverReservationReleased` and
`MatchingFailed` under the canonical B-W09 contract (messageId=resultIdentity,
aggregateVersion=workflowVersion, exact round/reservation fencing). Joint wire
schema/routing approval, authenticated transport, relay supervision, connected
consumer deduplication and a production relay mode remain gates. Do not alias
release event names.
The Outbox migration refuses downgrade once any outgoing intent or new lineage
exists; preserve it and use a separately reviewed fenced recovery.

## Driver-owned ride lifecycle

`MarkTripStartedService` and `MarkTripCompletedService` are application primitives
behind the guarded runtime HTTP endpoints below. Each command binds Driver, Trip,
reservation, matching round, expected Driver version, trusted source and operation
UUID. Source and operation identify a command; they do not authenticate its caller.
`ITripLifecycleAuthority` uses the approved authenticated Trip HTTP adapter. Missing
configuration remains UNKNOWN. Production Start authority is denied until W12 supplies
real verified pickup; a permission result alone is never a distributed transaction fence.

Start requires exact current RESERVED ownership and corroborating history with a
known matching round. It preserves reservation/Trip identities through ON_TRIP.
Completion requires exact current ON_TRIP ownership and trusted evidence that
Trip has already durably completed the same assignment. Driver never writes Trip
state or verifies Payment/PickupChallenge itself. A RESERVED row alone grants no
permission to start.

The forward lifecycle migration records start/completion operation bindings and
historical versions separately from release. Completion clears both current
identities and returns Driver to AVAILABLE; its reservation remains permanently
consumed. It leaves release time/reason unset. Exact completed history is queried
as `HistoricallyCompleted`, independently of any newer current reservation.
Same-operation replay reports the original committed outcome/version and refreshes
only the current Driver projection. Changing an operation's assignment, round,
expected version or supplied lineage conflicts. Operation identity is scoped by
operation kind, source and UUID; start and completion are different kinds.

Each real transition atomically persists its history and one immutable local
`DriverTripStarted` or `DriverTripCompleted` intent. Completion does not append
another `DriverAvailable`. Original W9 intents remain unchanged. Both new types
are excluded from the isolated relay allowlist, even if configured as approved.
The approved hybrid contract below supplies HTTP authority and committed acceptance facts;
no production publication is enabled by default.

A permission check before a Driver transaction cannot atomically fence later
Trip permission loss. A must supply a durable authorized transition/operation
contract with assignment fencing and a defined point of no return. The current
Trip implementation does not provide the complete PickupChallenge start proof.
Controlled test authorities prove B-local behavior only. The connected runtime tests
in Trip.Tests separately exercise Payment-failure compensation through real broker,
database and guarded Driver HTTP; they do not prove production credentials or pickup.

After an unavailable or lost response, retain the original D/T/R and operation
identity and reconcile/retry it. Pre-start exact release cannot undo ON_TRIP.
Redis failure never undoes a committed transition; replay can repair the current
status projection, and completion eligibility still requires a fresh authorized
location sample at the new version. Apply the new forward migration before using
the primitives; drain old Driver writers before lifecycle traffic. Retain expanded
schema and receipts on rollback once lifecycle evidence exists.

## Guarded runtime integration

[Runtime endpoints](Api/DriverRuntimeEndpoints.cs) expose authenticated Driver acceptance and
TripService-only assignment lookup, Start/Complete and exact release. The mobile acceptance
route derives DriverId from claims and checks the persisted session grant, reservation history,
round and expected version. [Acceptance](Application/AcceptDriverTripService.cs) commits one
business OperationId receipt and one separate stable-message DriverAccepted outbox fact with
a newer Driver revision. No fact is emitted before commit. Trip requires the business OperationId
and retains its existing W09 source-version/assignment/inbox fences.

Internal commands bind the full immutable operation. Start/Complete use durable history receipts;
release additionally records the exact runtime command in `driver_runtime_operations` in the
release transaction. Replay reports historical success without releasing a newer reservation.
ON_TRIP cannot be released. Completion requires A's exact durable COMPLETED operation; it never
sets Trip state. Redis remains a derived post-commit projection.

Operation receipts are namespaced by business kind and UUID: a mobile acceptance UUID cannot
shadow a TripService release UUID. Release accepts only the supplied version, or the one known
acceptance-only revision of the same original reservation, under the current row lock/CAS.
This lets pre-start compensation win concurrent acceptance without changing the immutable request
or clearing any newer reservation. Other version/round/ownership conflicts remain rejected.

Use the shared `Authentication:Issuer`, `Authentication:Audience`, `Authentication:SigningKey`
validator configuration and provision `ServiceIdentity:TripServiceSubject` explicitly. Set
`TripAuthority:BaseUrl` and `TripAuthority:BearerToken` for a DriverService principal accepted
by Trip. HTTPS is mandatory outside Development; redirects are disabled. No credentials or
issuer are built in. Mobile JWT session claims must match the server-owned Driver grant.

`GET /internal/driver/reservations/{reservationId}` is a read-only exact-reservation
evidence route used by Trip/Matching replacement authority. It accepts only the
configured `ServiceIdentity:TripServiceSubject` or `ServiceIdentity:MatchingServiceSubject`
under the matching service role, or the Development test principal; it never mutates
a reservation and never mints an identity. Both subjects are required for their
respective callers and a missing/blank subject leaves that caller default-denied.

[DriverFactRelay](Messaging/DriverFactRelay.cs) reuses existing durable claims, eligibility and
fenced settlement for DriverReserved/Accepted/ReservationReleased on the canonical event exchange.
It preserves MessageId under crash/republication, limits publication time, retains unknown leases
and parks exhausted attempts. [DriverFactWorker](Messaging/DriverFactWorker.cs) is registered only
when `DriverFactRelay:Enabled` is explicitly enabled. It remains OFF in delivered configuration.
Do not enable it without separate authorization, provisioned topology/topic ACLs, credentials,
`Messaging:Host`, `Port`, `VirtualHost`, `Username`, `Password`, and production TLS. It cannot run
alongside the isolated sink relay because their delivery acknowledgements must not be mixed.
This worker publishes only; it does not grant itself topology/ACL privileges. Never grant other
producers write access to Driver-owned routing keys. Retain receipts/outbox/history on rollback.
## Deterministic fault proofs

The test-only [DriverCommitFault](../../../tests/Driver.Tests/DriverCommitFault.cs)
uses EF transaction interception for `Driver.BeforeReserveCommit`,
`Driver.AfterReserveCommitBeforeResponse`, `Driver.BeforeReleaseCommit`, and
`Driver.AfterReleaseCommitBeforeResponse`. Its scoped options and staged
PostgreSQL history/current-row checks bind the exact Driver/Trip/reservation.
Before-commit barriers retain transaction locks; after-commit barriers execute
only after provider-confirmed commit. Waits have finite deadlines and caller
cancellation, and tests release gates and await operations in cleanup.
The helper is compiled only into the test assembly: production has no fault
configuration, environment switch, request field, or DI registration.

[Database proofs](../../../tests/Driver.Tests/DriverDeterministicFaultTests.cs)
observe the exact contender's PostgreSQL lock wait before releasing the winner.
They cover rollback, caller cancellation, confirmed-commit response suppression,
same-identity reconciliation and stale-release fencing of newer ownership,
including durable history, versions and outgoing intents.
[Redis reorder proofs](../../../tests/Driver.Tests/DriverProjectionReorderTests.cs)
record reverse input and seeds `271828`, `314159`, `20261024`; they inspect actual
hash metadata and GEO membership/coordinates through lifecycle and session
reordering, with v3 and v4 libraries loaded together. Redis remains derived
state and cannot establish reservation or Rescue permission.
