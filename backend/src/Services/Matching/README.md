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

Production registers unavailable Driver authority and a denying candidate gate.
There is no reservation endpoint, worker, publisher or authenticated internal
Driver transport here. `DRIVER_BASE_URL` configures only the existing HTTP shell;
it cannot enable reservation execution. Real Driver application-service adapters
exist only in integration tests. Trip permission/epoch integration, Driver-owned
event publication, late-reservation cleanup and C-owned transport remain external
acceptance gates. See [reconciliation evidence](../../../../evidence/member-b/w07-unknown-reconciliation/README.md).
