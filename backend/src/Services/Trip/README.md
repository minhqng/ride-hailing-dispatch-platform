# Trip

Authority: Trip FSM, FareSnapshot, assignment reference, Rescue, PickupChallenge, Saga.

Database: trip_db.

Dependencies: BuildingBlocks only; never another deployable service.

Owner: A. Persisted lifecycle, assignment, cancellation and guarded async receipt handling.

## W7 cancellation contract

`POST /rides/{tripId}/cancel` accepts `{ "expectedVersion": 1 }` from an authenticated Rider.
The Trip id is the stable cancellation identity. A replay of CANCELLED succeeds even with the original version.
Conflict means refresh the resource; UNKNOWN/503 means refetch this same Trip, never create another ride.

| State | Cancel | Driver release | Payment void |
| --- | --- | --- | --- |
| MATCHING | CANCELLED | Late confirmed reservation becomes cleanup | No known authorization |
| DRIVER_RESERVED | CANCELLED | Exact retained reservation | No known authorization |
| DRIVER_ACCEPTED | CANCELLED | Exact retained reservation | Late authorization requires reconciliation |
| READY_TO_START | CANCELLED | Exact retained reservation | Exact authorization operation key |
| RECOVERING | Conflict; rescue policy owns progress | Existing rescue lineage | Existing rescue lineage |
| IN_PROGRESS | Conflict; start is the point of no return | No pre-start release | No pre-start void |
| CANCELLED | Replay | Preserve obligation | Preserve obligation |
| COMPLETED / MATCH_FAILED | Conflict | Preserve terminal state | No new cancel effect |

Trip and `trip_cleanup_intents` commit atomically. Late confirmed reservations on CANCELLED/MATCH_FAILED
persist an idempotent exact obligation without changing the Trip version or assignment. Migration backfills
retained terminal identities. The table is an observable pending-work ledger; W7 does not claim a running
Saga/Outbox cleanup dispatcher. B must release by tripId + reservationId; a newer reservation must survive.

## W8 async ingress and Rider progress

Requires C-W8 shared messaging dependency (included by merge). Enable `Messaging:Enabled=true`,
configure `Messaging:Host`, `Messaging:Port`, `Messaging:Username`, `Messaging:Password` and the
existing `ConnectionStrings:TripDatabase`. Enabled startup applies Trip migrations and declares
three owned quorum queues: `trip.driver.events.v1`, `trip.matching.events.v1`, `trip.payment.events.v1`.
Readiness waits for all three subscriptions; reconnect is bounded to three transport attempts.
Default remains disabled until B/C producers and deployment credentials are coordinated.

The delivered cleanup executor remains independently opt-in through `Cleanup:Enabled`.
Enabling messaging does not enable cleanup transports or supply production authentication.
Both workers retain their own registrations and durable responsibilities: message ingress
records Trip effects/receipts, while cleanup executes existing exact obligations under leases.

The migration chain retains `20261019141500_AddCleanupExecutorState` unchanged and adds
`AddTripAsyncReceipts` and `AddDriverSourceFence`. Their earlier timestamps do not replace
the delivered cleanup migration: EF applies the missing migrations to an existing database.
Real PostgreSQL upgrade/failure tests preserve Trip rows, create keys, cleanup lease/attempt
state, existing constraints and migration history. Operational rollback disables messaging
and retains the schema and receipts; downgrading receipt/source-fence migrations would erase
durable ordering evidence and is only appropriate for discarded empty test databases.

Use C `MessageEnvelopeV1` v1 with persistent delivery and transport MessageId equal to envelope
messageId. Confirm means broker accepted publication; ACK means A finished its database transaction.
No best-effort Trip publisher was introduced; reliable outbound publication belongs to W9 Outbox.

| Type / routing family | Required payload | Source aggregate |
| --- | --- | --- |
| DriverReserved, DriverAccepted, DriverReservationReleased / `driver.#` | tripId, matchingRound, driverId, reservationId | Driver id; positive monotonic aggregateVersion |
| MatchingProgressed, MatchingFailed / `matching.#` | tripId, matchingRound; stage S0/S1/S2 + status OPEN/EXHAUSTED/UNKNOWN, or resultIdentity + workflowVersion | Trip id; positive monotonic aggregateVersion |
| C Payment events / `payment.#` | tripId, operationKey; full C payload preserved | Payment source identity retained |

B-W09 publishes `DriverReservationReleased` (never `DriverReleased`) and
`MatchingFailed`. The Trip consumer accepts `MatchingFailed` only when the
envelope messageId equals payload resultIdentity, aggregateVersion equals
payload workflowVersion, aggregateId equals tripId, and the payload round
equals the Trip's current round. A stale round is a durable `StaleNoOp` and
never terminates a newer Trip; a failure for a Trip that already holds an
assignment is a `StateConflict` and never regresses it. Unknown types or
versions are `PermanentSchema` and mutate nothing. B's production relay stays
disabled, so this is a consumed contract, not an activated deployment.

Driver/Matching payloads are now consumed under the canonical B-W09 contract;
B's production publication remains an explicit deployment gate.
PaymentAuthorized, PaymentAuthorizationFailed, PaymentCaptured, PaymentCapturePending,
PaymentRequiresReview and PaymentVoided are reconciled against the persisted W10 Saga's
operation, Trip, fare and Payment result identity. Results without an expected Saga remain
`PendingWorkflow` receipts until durable lineage exists; recovery then reprocesses them.

One transaction claims messageId, locks the Trip, applies legal-state/fencing guards, stores the
outcome and original canonical payload, then commits. Duplicate payload with the same messageId
is a no-op; changed business content conflicts. Correlation/causation are stored, trace headers use
C propagation, and changed diagnostic trace metadata does not change business identity. Missing
Trip or acceptance before reservation rolls back the claim and uses bounded retry; exhausted
messages remain in the durable dead queue with original payload. Terminal late reservation creates
exact cleanup. Domain conflicts remain observable receipts, never blind state assignment.

Snapshots add nullable matchingStage/matchingStatus. Progress increments Trip statusVersion, ignores
older source versions/rounds, cannot regress S1 to S0 and cannot overwrite an assigned Trip. Rider
polls while the screen is STARTED, preserves the last snapshot on failure, and labels UNKNOWN honestly.
A notification is only `ResourceInvalidated(tripId)`: matching id refetches authoritative HTTP state;
foreign id is ignored. No status, driver or fare is trusted from notification payload.

M1 rehearsal tests inject deterministic S0 exhausted -> S1 open -> DriverReserved facts, plus stale
progress, against PostgreSQL. RabbitMQ tests close transport after database commit before ACK and
prove redelivery has one durable effect. This is an A integration harness, not a claim of deployed
B Matching, production Identity, Saga, Outbox, or automatic remote cleanup.

Driver receipts retain the source aggregate version separately from Trip statusVersion. A delayed
DriverReserved with a new messageId cannot reassign a reservation already released at a newer Driver
revision; a stale Release cannot remove a replacement. Upgraded Driver receipts without a source
revision require reconciliation before subsequent Driver effects, rather than guessing an ordering.

## W10 persisted workflow

[TripWorkflow](Application/TripWorkflow.cs) stages authorization, capture and exact compensation
with Trip persistence. [TripWorkflowRecovery](Application/TripWorkflowRecovery.cs) locks at most
50 Trip rows per poll to adopt eligible W09 assignments, consume authoritative cleanup-executor
completion, and reconcile retained Payment receipts. Unknown remote outcomes remain pending or
review; deadlines never manufacture success. Existing authorized rows retain their Payment lineage.
The additive Saga migration preserves W09 cleanup lease/attempt state. Operational rollback stops
workers and retains recovery data rather than dropping Saga/receipt/outbox tables.

Void commands from the Saga and the optional Development cleanup transport share the same
authorization-derived operation identity. Canonical DriverReservationReleased confirmations must
match stored cleanup lineage and pass the retained Driver source-version fence. MatchingFailed
and late-reservation cleanup keep their W09 rules.

## Guarded runtime integration

The approved hybrid runtime adds [Driver-scoped reads and commands](Api/DriverTripEndpoints.cs),
[durable Driver operations](Infrastructure/Persistence/TripDriverOperation.cs),
[HTTP dispatch/recovery](Application/TripDriverDispatch.cs), and
[production release transport](Infrastructure/Execution/RuntimeDriverReleaseAuthority.cs).
DriverTripStarted/Completed facts still cannot arbitrarily mutate Trip state. Production Start
returns `412 PICKUP_VERIFICATION_REQUIRED` after assignment/payment/state authorization; no
pickup request field or configuration can bypass it. Full PickupChallenge remains W12.

`GET /driver/rides/active` and `GET /driver/rides/{tripId}` derive the Driver from authenticated
claims and canonical assignment. `POST /driver/rides/{tripId}/start` and `/complete` bind a stable
operation UUID, reservation, round and expected Trip version. Complete atomically commits
physical COMPLETED, Saga/capture and the exact Driver command. Driver I/O follows commit;
failure retains pending forward recovery. Repeating the original request replays; changing its
identity conflicts. Read snapshots expose safe `paymentStatus` and `driverSynchronizationStatus`;
COMPLETED alone never means CAPTURED. Legacy/missing payment evidence is UNAVAILABLE.

Configure `Authentication:Issuer`, `Authentication:Audience`, `Authentication:SigningKey` from
the approved secret source; the existing [validator](../../BuildingBlocks/Security/BearerBaseline.cs)
is reused. No issuer or credential is supplied. Mobile JWT subject/Driver role and
`driver_session_epoch` / `driver_session_id` must bind the current server-owned Driver grant.
Set `ServiceIdentity:DriverServiceSubject` for the configured DriverService principal.
Configure `DriverAuthority:BaseUrl` and `DriverAuthority:BearerToken` for the TripService caller
accepted by Driver. Authority HTTP requires HTTPS outside Development and never follows redirects.

Apply the additive EF migration chain before runtime traffic. Enable `DriverRuntime:RecoveryEnabled`
for restart dispatch of pending completions, and `Cleanup:Enabled` for leased compensation. When
DriverAuthority is configured, cleanup uses the production adapter instead of the legacy Development
adapter. The cleanup executor alone retries Release; the completion recovery worker alone retries
Complete. Missing dependencies leave durable work pending. REQUIRES_REVIEW records retain conflicts;
there is no automatic rekey/redrive. Inspect `trip_driver_operations` and `trip_cleanup_intents` using
the owning database's approved operational access. Roll back by disabling workers/traffic and
retaining rows; down migrations refuse to discard populated operation tables.

HTTP outcomes retain the existing error envelope and retry directives: applied/replay
are 200 (with `X-Operation-Outcome`), malformed requests 400, missing identity 401,
invalid role/session 403, unowned/missing Trip 404, stale assignment/version or conflicting
operation 409, missing pickup 412, and unavailable/unknown dependencies 503. Unknown
mutation outcomes require read-back and the original logical operation, never a new UUID.
Driver's internal result uses the narrow `DriverRuntimeResult` outcome/version contract.

## Rescue replacement authority

[TripReplacementAuthorityService](Application/TripReplacementAuthorityService.cs)
serves Matching's authenticated replacement precheck. Concluding the rescue
writes one `trip_replacement_admissions` row and a deterministic `RideRequested`
outbox command in the same transaction; the command is retried by the existing
Trip outbox. The precheck requires the exact admission, the live `MATCHING` new
round, a confirmed cleanup intent, and Driver's exact historical `releasedAt`
through the read-only
[reservation evidence endpoint](../Driver/Api/DriverRuntimeEndpoints.cs). A
cancellation, replacement reservation or terminal Trip state revokes the
admission, and live Trip state is re-read on every check. A structurally invalid
command is `400`; Driver release evidence that is temporarily unavailable (timeout,
transport failure, non-2xx or malformed reply) is `503` with `retryable: true`
so Matching retries instead of permanently rejecting the command. The endpoint is
mapped only when `ReplacementTransport:Enabled=true`; in that mode startup requires
`ConnectionStrings:TripDatabase`, `DriverReplacementEvidence:BaseUrl`,
`DriverReplacementEvidence:BearerToken` and
`ServiceIdentity:MatchingServiceSubject`, and otherwise fails rather than
defaulting open. Matching's consumer is separately opt-in. See
`DEC-W11-REPLACEMENT-TRANSPORT`. The same flag maps the Driver rescue command
`POST /rides/{tripId}/unable-to-pickup`: that command is the only way a live Trip
enters `RECOVERING`, and only the replacement consumer can open the next round,
so with the transport disabled the route is not mapped (`404`) and no Trip can be
stranded. Every other Driver ride command stays unconditional.

Rider endpoints and W09 recovery are preserved. Identity issuance, actual credential provisioning,
broker ACLs, live relay activation and real-device execution remain deployment/team dependencies.
No B production relay is activated by these source changes.
