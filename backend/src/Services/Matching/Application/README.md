# Matching application

Round and attempt identities live in PostgreSQL. Same-round replay reads the frozen
ledger and never grants permission to start a reservation. Existing attempt UNKNOWN
outcomes are reconciled with the same Driver/Trip/reservation identity.

Ordinary `MatchingRoundService` and `RideRequestedIntakeService` ingress accepts the
first locally observed round for a Trip and rejects another round. An arbitrary first
round integer is retained for compatibility with the local API; it does not establish
Trip current-round authority. Final admission is serialized by a per-Trip PostgreSQL
transaction advisory lock, including concurrent different-round proposals.

`AcceptReplacementAsync` is the production B-owned ingress for Trip's Ride
Rescue replacement command. Trip is the durable authority: it records one
`trip_replacement_admissions` row and a deterministic `RideRequested` outbox
command atomically with the rescue conclusion. Matching reconstructs the exact
superseded `RESERVED` attempt from its own database, then calls Trip's
authenticated authority endpoint. A grant binds the exact old attempt,
replacement round, source operation and Trip authority version; independent
Driver history must confirm the same historical release timestamp. The
replacement round must be exactly old round plus one, with integer overflow
rejected. Envelope `CausationId` must parse as that same source operation GUID.
The immutable grant is stored in `matching_inputs.RescueAdmissionJson`.
Replays preserve its lineage.
Only exact `HistoricallyReleased` evidence proves pre-start cleanup. Missing,
contradictory, current, completed or unavailable evidence cannot admit replacement.

Fresh remote reserve calls recheck current permission and local state after the
candidate-read test hook. Local supersession fences fresh reserve/retry and stage
progress. Stage and NO_DRIVER transactions take the same per-Trip admission lock
before their round lock, final supersession check and commit, ordering local mutation
against replacement admission. Reconciliation can retain a conclusive old reservation fact on its original
round for cleanup; it never writes a replacement identity. Permission prechecks are
not distributed atomic fences: the durable Matching receipt plus per-Trip
advisory lock serialize intake, and Trip OCC plus exact round/reservation
fencing remain the final assignment authority. A cancellation, replacement
reservation or terminal Trip state revokes the admission explicitly, and the
authority re-reads live Trip state so a late permission cannot authorize a
second assignment.

Both sides are default-deny. Trip maps the authority endpoint only when
`ReplacementTransport:Enabled=true`; Matching installs the consumer, HTTP
adapters and startup validation only when
`Matching:ReplacementAuthority:Enabled=true`. Enabling requires the Matching
database plus authenticated Trip/Driver authority URLs and tokens. Trip answers
with an explicit tri-state: a durable denial is `Conflict` (rejected), while a
timeout, 5xx, auth/configuration failure, missing dependency or a reply that
violates the wire contract is `Unavailable` and retries before dead-lettering.
The same message identity replays one durable receipt; malformed Trip requests
are a permanent schema failure.
Disable the Matching consumer first, then the Trip endpoint; durable admissions
and outbox rows remain and may be replayed after re-enable. While Matching is
disabled its durable queue retains commands, so enable the consumer first and
monitor queue depth. Ordinary Matching reservation execution and W12
PickupChallenge remain outside this contract.

`MatchingRecoveryDiagnostics` returns local round/stage and local supersession.
`Recovering` and current Trip round remain null with `trip-authority-unavailable`;
cancellation is not interpreted as Trip RECOVERING. No public diagnostic route exists.

`MatchingFaultpoints` is an internal constructor-only friend-test seam, disabled by
default and unavailable through production DI or configuration. It carries the exact
claimed attempt. `AfterCandidateReadBeforeReserve` executes after durable claim/read
and before final permission/local checks. `AfterReserveTimeoutBeforeReconcile`
executes after timeout uncertainty has been persisted and before the caller can
continue into reconciliation. Test callbacks must use bounded cancellation and release
barriers in `finally`; callback failures propagate and never fabricate rejection.

Before any schema downgrade, stop Matching ingress, reservation execution and
reconciliation, stage progression, and the outbox relay. Keep them quiesced throughout
the complete downgrade. Guards and table locks protect each migration transaction;
the whole EF migration chain is not atomic, and locks release between migrations.
Run no W11 runtime against a downgraded schema. If a later guard refuses, retain all
rows and reapply the current schema before restarting. Never delete reservation
history, input receipts, or admission lineage to force a downgrade through a guard.
Legacy terminal rounds with untouched PENDING outbox intents retain their supported
delivery downgrade; live accepted rounds, rescue admission, and delivery evidence
require a separately fenced rollback decision.
