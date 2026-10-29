# Decision Log

Approved amendments to the canonical document set. Every entry records a
technical-leader decision, its exact scope and the canonical text it amends.
`docs/README.md` defines precedence; an entry governs only inside its stated
scope and never rewrites the original requirement it qualifies.

Entries do not record evidence as PASS. An entry may open a staged acceptance
checkpoint; only executed evidence at the required layer can make that
checkpoint GREEN.

| ID | Title | Status | Amends |
|---|---|---|---|
| `DEC-W10-G1` | Staged W10 durable-core acceptance; lifecycle closure stays open | `APPROVED_BY_TECHNICAL_LEADER` | docs/04 G1 acceptance semantics; W11 eligibility note |
| `DEC-W10-DRIVER-RELEASE` | One authoritative Driver release execution path: guarded HTTP | `APPROVED_BY_TECHNICAL_LEADER` | docs/02 §16 messaging/retry-owner usage for release |
| `DEC-W10-PAYMENT-VOID` | RabbitMQ is the production Payment Void transport | `APPROVED_BY_TECHNICAL_LEADER` | docs/02 §16; docs/05C C-W10-04 runtime transport |
| `DEC-W11-RESCUE-PAYMENT` | Ride Rescue: same Trip, same charge; one Trip Saga | `APPROVED_DESIGN_DIRECTION` (W11 contract) | docs/00 §4.8; docs/01 §4.5/§6.9; docs/04 Week 11 |
| `DEC-W11-REPLACEMENT-TRANSPORT` | Ride Rescue replacement: Trip-owned admission, authenticated precheck, durable Matching intake | `APPROVED_DESIGN_DIRECTION` (W11 production contract) | DEC-W11-RESCUE-PAYMENT §Required progression; docs/00 §4.8 |
| `DEC-W12-ORDINARY-MATCHING-TRANSPORT` | Ordinary RideRequested production matching: Trip admission, Matching executor, authenticated Driver reserve | `APPROVED_BY_TECHNICAL_LEADER` | docs/02 §11/§16; docs/04 W6–W8 residual; DEC-W11-REPLACEMENT-TRANSPORT §Out of scope |
| `DEC-W10-ANDROID-EVIDENCE` | Accurate naming of the single-JVM Rider/Driver test | `APPROVED_BY_TECHNICAL_LEADER` | docs/05D D-W10-11 evidence wording |
| `DEC-W10-CI-GOVERNANCE` | CI restoration and branch-protection proposal | `APPROVED_BY_TECHNICAL_LEADER` | docs/03 §18/§19; docs/04 §12 (proposal only) |

Recorded: 2026-10-28 (W10/W11 entries) and 2026-10-29
(`DEC-W12-ORDINARY-MATCHING-TRANSPORT`). Approval evidence: the technical
leader's Build directives for those dates explicitly approved these
directions. No additional signature, meeting or external review is asserted.

---

## DEC-W10-G1 — Staged durable-core acceptance

```text
ID:
DEC-W10-G1

Status:
APPROVED_BY_TECHNICAL_LEADER

Recorded:
2026-10-28

Scope:
W10–W12 milestone reconciliation
```

### Context

`docs/04-team-execution-plan.md` defines the `G1 — Durable Shared Core` gate
with five conditions, the last being “baseline ride lifecycle closes”.
`RHI-022` requires a successful current `PickupChallenge` verification before
`StartTrip`. PickupChallenge is scheduled in W12, after W11. W10 ships a
fail-closed Start (`412 PICKUP_VERIFICATION_REQUIRED`) and no server-owned
pickup authority. The canonical set is therefore internally inconsistent; the
2026-10-26 leader decision to fail closed was recorded only in
`plans/20261026-w10-runtime-contract/reports/architecture-decision.md`, not in
a canonical Decision Log.

### Decision

1. The original G1 gate text remains unchanged and remains an independent
   outstanding condition. This entry does not mark G1 GREEN.

2. A separate acceptance checkpoint, **W10 durable-core acceptance**, covers
   exactly:

   - durable transactional Outbox;
   - message deduplication and redelivery safety;
   - persisted Saga and restart recovery;
   - stable Payment logical identity;
   - exact Driver reservation/release identity;
   - durable compensation and UNKNOWN-outcome handling.

3. What is proven and what is not is stated by executed evidence, not by this
   approval. At the time of recording:

   - proven at real PostgreSQL/RabbitMQ layers: Outbox crash-window,
     duplicate/redelivery, persisted Saga restart, Payment identity,
     exact release fencing, decline compensation, stale/duplicate fencing;
   - unproven: the authorized-cancel Void as one executable
     Trip-outbox → Payment → PaymentVoided → Trip path; a deployed runtime
     with Trip messaging/cleanup/relay active; a positive Start → IN_PROGRESS
     → Complete lifecycle; a real two-device execution.

   The checkpoint is not GREEN merely because this decision is approved. Its
   final acceptance requires the W10 transport/runtime evidence listed in the
   leader directive (release transport, Void broker E2E, integration profile,
   runtime boot) with no fabricated or inferred result.

   > Evidence update (2026-10-28, same recording date): the hardening build
   > executed those W10 slices and recorded the results in
   > `plans/20261028-w10-hardening/reports/W10_HARDENING_REPORT.md`. That
   > evidence closes the staged durable-core checkpoint only; the original G1
   > lifecycle condition and two-device execution remain open.

4. Preserve, without erasure or rewording:

```text
ORIGINAL_G1:
NOT_PROVEN

BASELINE_START_COMPLETE:
NOT_PROVEN

REAL_TWO_DEVICE:
NOT_RUN
```

5. Staged acceptance is an explicit scope/timing exception, not a silent
   weakening of the P0 lifecycle contract. W10 must never be reported as
   “G1 GREEN”, “production-complete”, or “two-device proven”.

6. Production `StartTrip` remains fail-closed with
   `412 PICKUP_VERIFICATION_REQUIRED` until a legitimate server-owned,
   current-assignment PickupChallenge has been verified. Full
   PickupChallenge/PIN authority remains W12 scope. Prohibited without
   exception: hardcoded PIN, fake verification, `pickupVerified=true`
   shortcut, test-only public endpoint, Rider/Driver identity bypass, removal
   of StartTrip authorization, or accepting mobile-only verification as
   server authority. RHI-022/029/030 remain mandatory.

7. W11 Ride Rescue preparation and implementation may proceed only when all
   of the following hold:

   - W10 durable-core acceptance evidence is GREEN at the layers required by
     the leader directive;
   - the release transport is correct (DEC-W10-DRIVER-RELEASE);
   - the W11 Saga/rescue payment contract is documented
     (DEC-W11-RESCUE-PAYMENT);
   - no unresolved HIGH/BLOCKER remains in the shared runtime foundation.

   W11 may implement canonical pre-start Ride Rescue without claiming that
   W12 Pickup PIN or complete physical ride closure already works. W11 main
   integration remains subject to its own independent quality review.

8. Full lifecycle acceptance is deferred to W12. W12 exit must deliver the
   real server-owned PickupChallenge, a positive Start → IN_PROGRESS →
   Complete cross-service proof, and a real two-device execution, and must
   explicitly close the deferred G1 lifecycle condition. W12 owns reopening
   and closing this deferred invariant; it may not inherit a silent GREEN.

9. Reporting must use “W10 durable-core acceptance” and must state the
   original G1 condition as `NOT_PROVEN` until the evidence exists.

---

## DEC-W10-DRIVER-RELEASE — Guarded HTTP is the authoritative release path

```text
ID:
DEC-W10-DRIVER-RELEASE

Status:
APPROVED_BY_TECHNICAL_LEADER

Recorded:
2026-10-28

Scope:
W10 cancellation/compensation release transport
```

### Context

Trip cancellation persisted a durable cleanup intent and also generated an
Outbox command `ReleaseDriver` with routing key `driver.release`. No queue in
`RabbitTopologyV1` binds that key, mandatory publication returns `Unroutable`,
and the existing guarded Driver HTTP release path performs the real release.
The unroutable command could never confirm and retried forever.

### Decision

1. The authoritative release execution path is:

```text
durable Trip cleanup intent
→ Trip cleanup executor
→ authenticated, guarded Driver HTTP release
→ exact Driver-side fence and durable replay receipt
→ retry/reconciliation under the same identity
```

2. No second RabbitMQ release consumer is introduced in W10. No competing
   release authority is created. Driver remains the only writer of its
   reservation state.

3. Trip must stop generating and dispatching the obsolete unroutable
   `driver.release` command. The durable cleanup obligation must remain
   committed atomically with the cancellation/compensation state.

4. The HTTP release remains authenticated as the authorized service, bound to
   the exact DriverId, TripId and ReservationId, fenced against stale/newer
   reservations, idempotent for a genuine replay, fail-closed for a different
   reservation, and recoverable after timeout/UNKNOWN. HTTP must not run
   inside an unnecessarily long PostgreSQL transaction.

5. Legacy `ReleaseDriver` rows:

   - are never marked `PUBLISHED` when they were not published;
   - are never blindly deleted;
   - may be retired from attempted publication only after the matching durable
     `ReleaseReservation` cleanup intent exists;
   - remain quarantined and visible when the durable obligation cannot be
     matched (corrupt lineage);
   - never release anything by themselves; an old cleanup command can never
     free a newer reservation.

6. Publisher confirms remain enabled globally. Unrelated Outbox publications
   continue.

---

## DEC-W10-PAYMENT-VOID — RabbitMQ is the production transport

```text
ID:
DEC-W10-PAYMENT-VOID

Status:
APPROVED_BY_TECHNICAL_LEADER

Recorded:
2026-10-28

Scope:
W10 Payment void transport and evidence
```

### Decision

1. The authoritative production path is:

```text
Trip cancellation/compensation
→ durable VoidPayment intent + Trip Outbox
→ RabbitMQ (ride.commands.v1, payment.VoidPayment)
→ Payment consumer
→ durable Payment Void effect + Payment result Outbox
→ RabbitMQ (ride.events.v1, payment.PaymentVoided)
→ Trip PaymentVoided consumer
→ Saga/cleanup reconciliation
```

2. The Development-only HTTP Void adapter may remain for existing development
   tests. It is not a production transport and must not be used as E2E proof
   of the production path. No unauthenticated production HTTP Void endpoint is
   authorized. No second Payment Void authority is created.

3. The missing proof is one cross-service test with real Trip and Payment
   PostgreSQL, real RabbitMQ, the production messaging handlers/workers and
   actual schema/routing keys. It must assert durable final state, not a
   returned HTTP status:

   - one stable authorization operation key and one stable void operation key;
   - exactly one durable Void effect and one canonical `PaymentVoided` event;
   - publisher confirmation and a Trip receipt;
   - a legal Saga compensation result and confirmed cleanup intent;
   - no duplicate business effect on replay/redelivery;
   - one high-value failure scenario (lost confirmation, redelivery or
     restart) using the existing test infrastructure.

4. Prohibited: fake Payment results, unauthorized Payment mutation,
   Trip-fabricated `PaymentVoided`, a Development-only transport as production
   proof, duplicate operation keys on retry, or claiming full E2E without
   executing the broker path.

---

## DEC-W11-RESCUE-PAYMENT — Same Trip, same charge

```text
ID:
DEC-W11-RESCUE-PAYMENT

Status:
APPROVED_DESIGN_DIRECTION

Recorded:
2026-10-28

Scope:
W11 Ride Rescue future implementation contract (no W11 code in W10 hardening)
```

### Core business rule

Ride Rescue preserves:

```text
Same TripId.
Same frozen FareSnapshot.
Same logical charge.
Maximum one rescue under current canonical scope.
New MatchingRound after conclusive old cleanup.
New Driver/Reservation assignment lineage.
```

Changing Driver does not automatically create another Payment authorization or
another charge.

### Payment policy

- If the same Trip's authorization succeeded and remains valid, reuse it.
- If authorization is pending or UNKNOWN, reconcile the same logical operation
  identity. Do not mint a new Authorize operation because `matchingRound`
  changed.
- If authorization was voided, definitively invalidated, captured in an
  incompatible state, or cannot be safely reconciled, fail closed under the
  existing legal transition/cancellation policy.
- Never silently resurrect a voided authorization.
- No automatic re-authorization in W11 without a separately approved business
  contract.
- Void is tied to a genuine terminal cancellation/compensation decision, not
  merely to replacing Driver A with Driver B.

### Saga architecture

- Retain one Trip-level Saga coordinator. Do not create a second Saga engine.
- Separate Trip-level Payment identity from matching-round/assignment-level
  reservation identity.
- A planned, small durable extension is an assignment-lineage child record
  keyed by `(TripId, MatchingRound, ReservationId)`, holding the Driver,
  generation state (`CURRENT`/`SUPERSEDED`), source versions, the exact
  cleanup identity and timestamps. The existing Saga keeps its immutable
  initial lineage for compatibility; the child record provides the current
  generation and history.
- Preserve stable Trip-scoped Payment keys, `StepVersion` concurrency,
  persisted Outbox, exact cleanup identities, restart recovery and old-event
  fencing.
- Never blindly mutate the original lineage fields or lose old cleanup
  history.

### Required progression

```text
DRIVER_ACCEPTED / READY_TO_START
→ ReportUnableToPickup (authenticated current Driver, current Reservation)
→ verify current Driver and Reservation
→ RECOVERING (rescueCount + 1; P0 maximum one)
→ durable old-reservation release
→ UNKNOWN outcome remains RECOVERING
→ reconcile exact old reservation
→ conclusive release
→ MatchingRound + 1
→ MATCHING
→ replacement assignment (DRIVER_RESERVED / acceptance flow)
→ reuse or reconcile the Trip Payment authorization
→ legal new assignment progression
```

- Old Driver/round events cannot advance the new assignment.
- The original FareSnapshot remains frozen.
- No second `CreateRide`.
- No overlapping current reservations.
- No new matching round before conclusive cleanup.
- `RECOVERING` must be included in recovery scans; a restart resumes the same
  cleanup identity and cannot advance the round early.

### Design deliverable (specification only)

Future W11 implementation must provide:

1. Schema: the assignment-lineage child table; a bounded `rescueCount` (P0
   max 1) on the Trip or Saga; a controlled `MatchingRound` increment; no
   relaxation of the one-Saga-per-Trip uniqueness.
2. Payment: reuse the existing Trip-scoped authorization key; never create a
   round-scoped Authorize key in W11; the existing derived void key remains
   the only void identity.
3. Transitions: pre-start-only `ReportUnableToPickup`; `RECOVERING` cannot
   mint a new round; conclusive cleanup only.
4. Fencing: existing round/source-version/exact-assignment guards remain
   unchanged; superseded assignment events are stale no-ops or conflicts.
5. Recovery: `RECOVERING` included in restart scans; cleanup obligations
   remain durable; no round advance before conclusive reconciliation.
6. Tests at the lowest reliable layers: real-PostgreSQL concurrency for
   rescue-vs-cancel/accept/release races; real cross-service Driver release;
   Payment authorization reuse/reconcile; restart; stale old-event fencing;
   one logical charge and at most one void.

This entry is a specification for later W11 implementation. It authorizes no
W11 application code in the W10 hardening session.

---

## DEC-W11-REPLACEMENT-TRANSPORT — Trip-owned admission and durable Matching intake

```text
ID:
DEC-W11-REPLACEMENT-TRANSPORT

Status:
APPROVED_DESIGN_DIRECTION (W11 production contract)

Recorded:
2026-10-29

Scope:
Production Trip→Matching replacement authority for #92; W11 rescue only
```

### Context

The W11 rescue domain could conclude an old reservation and advance the Trip
round, but production had no `matching.commands.v1` producer, no Matching
consumer host, and no real Trip or Driver authority. Matching's
`ICandidateStartGate` and `IDriverReservationAuthority` were always
`Unavailable*`; replacement intake was a test-only seam. Ordinary Matching
reservation execution is a separate, still-unwired path and is not created by
this decision.

### Decision

1. **Trip is the durable authority.** Concluding a rescue writes exactly one
   `trip_replacement_admissions` row and one deterministic `RideRequested`
   outbox command in the same Trip transaction. The command identity derives
   from `(TripId, superseded ReservationId)`; recovery can only reproduce the
   same logical command. The round does not advance without this admission.

2. **Matching consumes `matching.commands.v1`.** The consumer reconstructs the
   exact superseded attempt from its own durable `RESERVED` row and never
   trusts the envelope as authority. Zero attempts is transient; more than one
   or contradictory lineage is a domain conflict; malformed identity is a
   permanent schema failure.

3. **Authenticated precheck.** Matching calls
   `POST /internal/trip/replacement-authority/check` under the `MatchingService`
   policy. Trip requires the exact admission, live Trip window
   (`MATCHING`, new round, no assignment), confirmed cleanup intent for the
   exact `(Driver, Trip, Reservation, round)`, and an authenticated read-only
   Driver observation of the exact `HistoricallyReleased` timestamp. Trip never
   mutates Driver reservations.

4. **Permission is a bounded precheck, not a distributed lock.** Assignment
   safety remains Matching's durable receipt plus per-Trip advisory lock and
   Trip's OCC plus exact round/reservation fencing. A permission observed before
   a concurrent cancellation cannot by itself create a second assignment.

5. **Explicit revocation and late events.** Cancellation, a replacement
   reservation, and terminal Trip states revoke the admission. The authority
   also re-reads live Trip state on every check, so a late permission, stale
   redelivery or delayed old event is denied rather than inferred.

6. **Default deny on both sides.** Trip maps the endpoint only when
   `ReplacementTransport:Enabled=true`. Matching installs the consumer, HTTP
   adapters and startup validation only when
   `Matching:ReplacementAuthority:Enabled=true`; enabling requires the Matching
   database and authenticated Trip/Driver base URLs and tokens. Missing
   configuration fails startup, not at first message.

7. **Failure semantics.** A denied command is transferred durably to
   `matching.commands.v1.rejected`; transient dependency failures, including
   Trip/Driver timeout, 5xx or auth misconfiguration, retry under the existing
   bounded policy before dead-lettering. Trip answers a retryable dependency
   failure as `503` with `retryable: true`; every non-2xx except `400`, and any
   success body that violates the wire contract, is classified `Unavailable`,
   never as denial. Zero locally observed superseded
   attempts also retries and then lands in `.dead`; more than one is a domain
   conflict. The same message identity replays one durable receipt and never a
   second round. A malformed Trip request is `400` and a permanent schema
   failure, not a normal denial. Transfer headers carry the original transport
   identity plus a bounded `rh-failure-reason` for diagnosis; exception text is
   never copied.

### Deliberate residual

Trip stages the admission and its deterministic outbox command while the
transport switches are off, because the rescue conclusion must remain durable
even if Matching is temporarily disabled. Nothing consumes or publishes while
`Messaging` is off; when Messaging is on but Matching is off, commands remain in
the durable queue until the consumer is enabled. Operators enabling rescue
traffic should enable the Matching consumer first and monitor
`matching.commands.v1` depth.

### Rollback

Disable `Matching:ReplacementAuthority:Enabled` first so the consumer stops,
then disable `ReplacementTransport:Enabled`. Keep `trip_replacement_admissions`,
`trip_outbox`, `matching_inputs` and receipts; re-enabling replays the same
identities. No schema downgrade is required to disable transport. A schema
downgrade still requires the documented full quiesce.

### Out of scope

W12 PickupChallenge, ordinary Matching reservation execution/assignment
transport, Driver event publishing, and any new Payment authorization remain
unchanged. `ORIGINAL_G1` remains `NOT_PROVEN`.

---

## DEC-W12-ORDINARY-MATCHING-TRANSPORT — Ordinary RideRequested production path

```text
ID:
DEC-W12-ORDINARY-MATCHING-TRANSPORT

Status:
APPROVED_BY_TECHNICAL_LEADER

Recorded:
2026-10-29

Scope:
Pre-W12 ordinary matching/reservation production integration; W06–W08 residual
```

### Context

The W11 replacement transport was delivered and closed via #92/#94. Ordinary
`RideRequested` matching remained unwired: CreateRide did not publish it, no
consumer owned ordinary intake, no production code invoked the progressive
execution services, `ICandidateStartGate` and `IDriverReservationAuthority`
were always unavailable, and `MatchingFailed` had only a disposable isolated
sink. This entry authorizes the smallest production integration of the
existing owners; it creates no new business-state owner and no second dispatch
engine.

### Decision

1. **Trip admission is atomic with CreateRide.** The winning CreateRide
   transaction writes exactly one deterministic ordinary `RideRequested`
   outbox row for `(tripId, round 0)` on `ride.requested` with the frozen
   pickup coordinates, Trip aggregate version and a stable causation identity.
   A replay never adds a second row. The row may remain pending while
   messaging is disabled.

2. **Matching owns ordinary intake.** `matching.intake.v1` binds exactly the
   ordinary `ride.requested` key and consumes round zero. Replacement keeps
   `matching.ride-requested` and its authoritative copy in
   `matching.commands.v1`. Durable `matching_receipts` and the
   per-`(tripId, matchingRound)` row decide one logical admission. The
   ordinary consumer acknowledges a misrouted round > 0 without mutation, and
   the replacement consumer acknowledges round 0 without mutation. The
   distinct keys also mean a disabled mode never accumulates the other mode's
   traffic in its queue.

3. **Execution is a restart-safe scan, not a new owner.** A default-off
   Matching worker scans PROCESSING progressive rounds with a durable keyset
   cursor and invokes only the existing `OpenStage`, claim, reservation,
   reconciliation and `CompleteNoDriver` operations. The cursor guarantees a
   permanently waiting round cannot occupy a fixed oldest batch forever and
   starve newer rounds. An IN_FLIGHT/UNKNOWN attempt is reconciled before any
   successor; conclusive REJECTED attempts are the only basis for stage
   advancement; stage 2 exhaustion atomically writes `MatchingFailed`.
   Replacement rounds admitted under `DEC-W11-REPLACEMENT-TRANSPORT` use the
   same runner when ordinary matching is enabled; a replacement-only
   deployment still stops after durable intake.

4. **Candidate-start permission is an authenticated Trip read.**
   `POST /internal/trip/candidate-start/check` under the `MatchingService`
   policy returns permitted only for the live Trip round in `MATCHING` with no
   assignment, plus an active non-revoked replacement admission for round > 0.
   It is a bounded precheck, not a distributed lock; Trip still fences every
   late assignment and executes exact cleanup.

5. **Driver reservation is an authenticated service command.**
   `POST /internal/driver/reservations/reserve` under `MatchingService` invokes
   the existing guarded `ReserveDriverService`; Driver remains the only writer
   of reservation state. Matching verifies the exact `(driverId, tripId,
   reservationId)`, observed version and rejection reason in every reply; an
   unbound or malformed success is contract drift, never evidence.

6. **Matching terminal events use a production Outbox relay.**
   `MatchingFailed` is claimed from `matching_outbox` under the existing lease
   policy and published to `ride.events.v1` with `matching.failed`; only a
   publisher confirm settles the row. The isolated test sink remains
   test-only and cannot share delivery acknowledgements with the production
   relay.

7. **Default deny and startup validation.** Ordinary matching, its brokers and
   both authority clients are installed only when
   `Matching:Ordinary:Enabled=true`, `Messaging:Enabled=true`, the Matching
   database and authenticated Trip/Driver URLs are present. Trip stages the
   admission only when `MatchingAdmission:Enabled=true`, and Driver accepts
   the reserve command only with `MatchingReservation:Enabled=true`; both
   require `ServiceIdentity:MatchingServiceSubject` at startup. Missing
   configuration fails startup. Matching marks `/health/ready` degraded after
   an authority `401`/`403`/transport failure, so a credential mismatch cannot
   remain silently green. No Rider/Driver principal can invoke an internal
   authority route; wrong role or subject is `403`.

### Required behavior mapping

- no duplicate logical admission: intake receipt + logical-round constraint;
- stable Trip/round identity: Trip-owned round and deterministic command;
- current-round fencing: round/attempt ledger and Trip round equality;
- guarded Driver reservation: Driver OCC/history and exact response binding;
- no duplicate Trip assignment: Driver uniqueness + Trip OCC + receipted fact;
- no second CreateRide/Payment charge: unchanged existing authorities;
- crash recovery: durable intake, claim, attempt reconciliation and outbox;
- UNKNOWN: retained until exact reconciliation, never converted to success.

### Out of scope

W12 PickupChallenge/PIN, Start/Complete positive lifecycle, Payment capture,
Driver offer/reject UX, notification delivery, two-device execution,
production credential provisioning and performance. `ORIGINAL_G1` remains
`NOT_PROVEN`; `REAL_TWO_DEVICE` remains `NOT_RUN`.

### Deployment / rollback

The ordinary admission starts with CreateRide while
`MatchingAdmission:Enabled=true`. Trips created before this change or while
the admission flag is disabled have no `RideRequested` row and are not
backfilled automatically; they must be explicitly reconciled or cancelled
rather than treated as matched. The new `matching.intake.v1` binding uses
`ride.requested`; a fresh topology declaration creates it. No schema
migration is added.

Disable `Matching:Ordinary:Enabled` first to stop intake/execution, then
disable `Messaging:Enabled` on Matching to stop terminal publication. Retain
`matching_inputs`, rounds, attempts, receipts and outbox rows; re-enabling
replays the same identities. No schema downgrade is required.

### Deferred follow-ups

- Trip cancellation before reservation does not yet terminalize or suppress a
  Matching round scan; safety is preserved by the candidate-start gate, but
  the round remains PROCESSING (#95).
- Driver release/rejection after a reservation does not yet re-enter matching
  for the same Trip; the Trip may return to MATCHING with a RESERVED Matching
  round (#96).
- `MatchingProgressed` is not emitted; Rider stage/status progress remains a
  separate M1 residual (#97).
These are tracked as dedicated follow-up issues; they do not relax the safety
path delivered here.

> Resolution update (2026-10-29): all three follow-ups are delivered by
> `DEC-W12-MATCHING-FOLLOWUPS`. The text above records the state at the time
> this decision was recorded.

---

## DEC-W12-MATCHING-FOLLOWUPS — Cancellation, re-entry and progress facts

```text
ID:
DEC-W12-MATCHING-FOLLOWUPS

Status:
APPROVED_BY_TECHNICAL_LEADER

Recorded:
2026-10-29

Scope:
#95/#96/#97 ordinary-matching follow-ups; no new business-state owner
```

### Decision

1. **Trip cancellation is durable evidence in every pre-start state.**
   `CancelTripHandler` writes exactly one deterministic
   `MatchingCancellationRequested` outbox row in the same Trip transaction as
   `CANCELLED`, including when a reservation already exists; Matching treats a
   terminal `RESERVED` round as a no-op, so a lost local `RESERVED` commit is
   still repaired. It is published on `ride.matching-cancelled` and consumed
   from Matching's dedicated `matching.cancellation.v1` queue, so neither
   request-mode queue accumulates another mode's traffic. Because no global
   ordering exists, a cancellation that reaches Matching before the round
   intake leaves a durable `matching_cancellations` tombstone under the same
   per-Trip advisory lock; intake creates the round terminal in that case and
   the executor never sees it as `PROCESSING`. Matching records the Trip source
   version and reaches `CANCELLED` only when no `IN_FLIGHT`/`UNKNOWN` attempt
   remains. An active attempt is reconciled first; uncertainty is never erased
   to satisfy cancellation. A terminal round is excluded from the recovery
   scan; replay and restart preserve it.

2. **Pre-acceptance release opens a canonical new round.** A conclusive
   `DriverReservationReleased` for the exact current `DRIVER_RESERVED`
   assignment and `RescueCount == 0` advances `MatchingRound` by one, clears
   matching progress and stages one ordinary `RideRequested` on
   `ride.requested` with `SourceReservationId` equal to the released winner.
   Ordinary intake accepts a round `N > 0` only when the immediately preceding
   progressive round is `RESERVED` with that exact winning reservation, or when
   that round is still `PROCESSING` with the exact released attempt and is
   superseded/cancelled in the same intake transaction. A prior round not yet
   visible is retried, never dead-lettered; a mismatched or missing released
   attempt is rejected. Because Driver outbox order is not guaranteed, a
   release delivered before its reserve is recognized by exact
   driver/reservation/round receipt evidence: the Trip records the reservation
   and immediately concludes the same release, so it never remains `MATCHING`
   with a terminal Matching round. The same-round-continuation alternative is
   rejected because `RESERVED` is terminal in §3.7; reusing it would be a
   forbidden terminal-to-`PROCESSING` transition. A released rescue replacement
   (`RescueCount > 0`) terminalizes `CANCELLED(RESCUE_NO_DRIVER)` instead of
   starting an unbounded second rescue; a release arriving before its reserve
   is consumed as a no-op and the later exact reserve applies the same terminal
   conclusion, with Matching cancellation staged in that transaction.
   Exact-assignment fences still reject stale or foreign release facts. A
   `DriverReserved` for a superseded round or a different current assignment
   cannot advance the Trip, but it stages an exact `ReleaseReservation`
   obligation; a stale no-op alone would leave the Driver reserved forever.

3. **Progress is an informational Matching fact.** Stage `OPEN`, `EXHAUSTED`,
   `UNKNOWN` and winner `RESERVED` rows are written to `matching_outbox` in the
   same transaction as the durable stage/round change. The production relay
   publishes them with `matching.progressed`; the isolated sink remains
   test-only. Trip accepts progress only for its current round, ignores
   stale/duplicate versions, and never derives assignment or business truth
   from progress. `MatchingFailed` remains the terminal fact and `DriverReserved`
   remains the assignment authority.

4. **Schema consequences.** The per-round outbox index becomes non-unique
   because a round now owns several progress facts plus its terminal outcome.
   `matching_rounds.status` accepts `CANCELLED` with null result/winner/driver.
   Stage status vocabulary is unchanged; a cancelled round does not invent a
   stage result.

### Out of scope

W12 PickupChallenge/PIN, positive Start/Complete lifecycle, Payment capture,
Driver offer/reject UX, notification delivery, two-device execution and
production credentials. `ORIGINAL_G1` remains `NOT_PROVEN`;
`REAL_TWO_DEVICE` remains `NOT_RUN`.

### Evidence

- `Matching.Tests`: cancellation terminalization/uncertainty, cancellation
  before intake, rematch supersede/pending/mismatched-lineage, progress outbox
  transactionality, relay eligibility and reservation-cancellation ordering.
- `Trip.Tests`: cancellation evidence staging only before reservation, canonical
  re-entry including release-before-reserve, stale-release fencing and
  informational reserved progress.
- `DriverMatching.Integration`: real PostgreSQL/RabbitMQ cancellation across a
  Matching restart; pre-acceptance release → round 1 → a second authenticated
  Driver reservation; production progress relay confirms.

---

## DEC-W10-ANDROID-EVIDENCE — Accurate naming, unchanged behavior

```text
ID:
DEC-W10-ANDROID-EVIDENCE

Status:
APPROVED_BY_TECHNICAL_LEADER

Recorded:
2026-10-28

Scope:
W10 Android evidence naming only
```

`TwoDeviceRideLifecycleRegressionTest` is a single-JVM in-memory Rider/Driver
ViewModel convergence test, not a two-device or backend-integrated execution.
It is renamed to `RiderDriverViewModelLifecycleConvergenceTest`; every
assertion is retained. Canonical D-W10-11 stays:

```text
TWO_DEVICE_EXECUTED:
NO

REASON:
No actual two-device backend-integrated test was performed.
```

A future true two-device test requires two independent Android runtimes and
real authenticated backend communication. Android JVM tests remain useful at
their actual layer. No mock two-device runner and no W12 Pickup PIN work is
introduced by this decision.

---

## DEC-W10-CI-GOVERNANCE — Restore execution, then enforce

```text
ID:
DEC-W10-CI-GOVERNANCE

Status:
APPROVED_BY_TECHNICAL_LEADER

Recorded:
2026-10-28

Scope:
CI/governance proposal only; no repository setting was changed
```

### Observed state (2026-10-28)

- PR #88: MERGED; 0 reviews; all three checks (`backend/foundation`,
  `android/foundation`, `platform/validate`) FAILURE in about 2 seconds with
  zero steps executed.
- Failure annotation: recent account payments failed or the spending limit
  must be increased (GitHub Actions billing).
- `main` is not branch-protected (HTTP 404); rulesets are empty; the
  repository has zero self-hosted runners.

This is an account-billing/setup failure, not an application test failure. A
local GREEN run is not a substitute for remote required checks.

### Restoration steps (owner: account admin)

1. GitHub Settings → Billing & plans: resolve the failed payment method or
   raise/clear the spending limit.
2. Verify with a draft PR touching `backend/**` and `android/**` that each job
   executes steps (not zero) before relying on the checks.
3. Optional fallback: register a self-hosted runner through an
   infrastructure/security decision; never point untrusted PRs at a
   privileged runner.
4. Do not repeatedly rerun blocked workflows; each attempt fails at setup.
5. Do not disable checks, fabricate a run, change billing, or make the
   repository public in this session.

### Branch-protection proposal (not applied)

- Require a pull request before merging; at least one approval, plus the
  second reviewer required by docs/04 §12 for Trip FSM/Saga, Payment
  idempotency, Rescue and PickupChallenge.
- Dismiss stale approvals on new commits; require approval of the most recent
  reviewable push.
- Require status checks `backend/foundation`, `android/foundation`,
  `platform/validate`; require the branch to be up to date / exact-head.
- Require conversation resolution.
- Block force pushes and branch deletion; apply the ruleset to administrators
  with a recorded emergency-bypass procedure.
- Keep contribution history linear and attributable where supported. Preserve
  merge commits when squashing would erase member authorship; do not require
  squash and never rewrite original member commits.
- No merge while a required check is pending or failing, and no artificial
  co-authors or AI/agent attribution trailers.
