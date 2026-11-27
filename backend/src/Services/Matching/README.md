# Matching

Authority: MatchingRound/Stage/Attempt, ranking, Redis candidate projection.

Database: matching_db.

Dependencies: BuildingBlocks only; never another deployable service.

Owner: B. Discovery/ranking and frozen round/attempt persistence are implemented.

Reservation execution is an explicitly invoked application primitive:
`MatchingReservationExecutionService.StartAsync` requires `ICandidateStartGate`
permission before the existing durable claim; `ReconcileAsync` observes an existing
attempt with its original Driver/Trip/reservation/version identity. Inspection,
Driver interaction and guarded round-locked finalization use separate scopes;
no Matching connection or transaction is held during authority calls. Each
invocation has a five-second authority budget, at most one query and one reserve.
Optional same-identity retry also requires candidate permission.

Only exact, versioned ownership finalizes `RESERVED`. Exact historical release
finalizes `REJECTED`; absent snapshots and negative reserve replies retain
`UNKNOWN` because they do not exclude an earlier committed effect. Identity
contradictions return an explicit invariant error and keep the attempt fenced.
The round itself remains `PROCESSING`.

Production registers unavailable Driver authority and a denying candidate gate
for ordinary reservation execution. The W11 replacement command consumer is
separate and opt-in: when `Matching:ReplacementAuthority:Enabled=true`, Matching
hosts `matching.commands.v1`, calls the authenticated Trip authority and reads
exact Driver release evidence without mutating Driver state. Both sides default
to disabled. There is no ordinary reservation execution endpoint/worker or
authenticated internal Driver reserve transport enabled. `DRIVER_BASE_URL`
configures only the existing HTTP shell; it cannot enable reservation execution.
Real Driver application-service adapters
exist only in integration tests. Trip permission/epoch integration, Driver-owned
event publication, late-reservation cleanup and C-owned transport remain external
acceptance gates. See [reconciliation evidence](../../../../evidence/member-b/w07-unknown-reconciliation/README.md).

## Local Outbox delivery readiness

Apply `20261022020732_AddMatchingOutboxDelivery` before using this build.
It extends the existing W8 `matching_outbox`; the terminal writer and atomic
`NO_DRIVER + MatchingFailed` transaction remain unchanged. Existing rows retain
their MessageId, Trip/round, type, stored envelope and creation time, with delivery
state `PENDING` and attempt count zero.

`MatchingOutboxStore` claims with `FOR UPDATE SKIP LOCKED` in a short transaction,
then returns the original stored envelope after commit. It requires explicit,
validated attempt/lease/retry policy, parks exhausted work, and fences settlement
by current worker, token and unexpired lease. Unknown outcomes cannot set `SENT`.
Delivery updates never rebuild an envelope from the round's newer revision,
including after cancellation, or change round/stage/attempt/result identity.
Downgrade refuses to discard delivery evidence once a row has been processed.

No publisher, relay, worker or new endpoint is enabled. Trip consumes
`MatchingFailed` under the canonical contract (messageId=resultIdentity,
aggregateVersion=workflowVersion, current round required); joint wire/routing
approval, authenticated transport, connected consumer acceptance and a
production relay mode remain production gates. Local settlement tests simulate
shared publish outcomes. The optional
[isolated relay](Messaging/README.md) adds real relay-to-broker proofs,
eligibility-aware claims and test-only worker registration, default off.

## Nearby Rider read model

`GET /nearby-drivers` is a Rider-only, privacy-limited read over the same Redis
GEO projection used by discovery: 250 m grid aggregation, k-anonymity
suppression below three drivers per cell, anonymous count/distance buckets, and
no driver ids, plates, reservation ids, or raw driver coordinates. Radius is
clamped to 200-5000 m and cells to 20. It is advisory only and cannot assign a
driver. Redis failure is `503`, never an empty result. See
[docs/07 — Matching/Ride Rescue](../../../../docs/07-product-features-and-flows.md).

SSE invalidation is intentionally not added in this slice: Matching cannot
prove Rider/Driver trip ownership without crossing the Trip boundary, and the
current Gateway forwarder is not a streaming transport. FCM remains a hint and
clients refetch canonical Trip state. The same document records the required
auth, ownership, heartbeat, connection-bound and hint-only preconditions for a
future SSE slice.
