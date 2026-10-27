# Production lifecycle transport and pickup authority

Status: transport recommendation recorded; production Start scope decision required before implementation.

Baseline: `d48ac749c082396ec37d5ef775c1af77e8772def`, tree `a5286557da272d43ba00e57db11e543ebaf0ebff`.

## Outcome and decision criteria

Close W10 acceptance through real runtime code. Preserve Trip FSM/Saga ownership, Driver state ownership, exact assignment lineage, durable operation identity, retry/reconciliation, local transaction atomicity and source-version fencing. Mobile identity comes from authentication. Broker credentials/routing must enforce trusted producers; envelope strings alone do not authenticate a sender. Keep deployment disabled until separately approved. Prefer existing infrastructure and one retry owner per boundary. Code size is not a selection criterion.

## Verified existing infrastructure

- [Architecture §16.1](../../../docs/02-architecture-engineering.md) specifies HTTP for clients/synchronous authority decisions and RabbitMQ for integration commands/events, Payment and recovery-friendly coordination.
- [Trip ingress](../../../backend/src/Services/Trip/Messaging/TripMessageHandler.cs) already validates DriverAccepted envelope/payload identity, exact reservation/round, source versions and durable message receipts. [Trip workflow](../../../backend/src/Services/Trip/Application/TripWorkflow.cs) stages authorization with persisted Saga state through repository SaveChanges. This is a consumer, not evidence of a real acceptance producer.
- [Driver outbox](../../../backend/src/Services/Driver/Infrastructure/Persistence/DriverOutboxWriter.cs) requires an active Driver transaction. [Relay eligibility](../../../backend/src/Services/Driver/Messaging/DriverRelayEligibility.cs) allows Available/Offline/Reserved/ReservationReleased only. No Driver acceptance application service or accepted-state persistence was found. Reservation is not acceptance.
- [Driver lifecycle](../../../backend/src/Services/Driver/Application/DriverTripLifecycleService.cs) has exact assignment/history/version checks and durable command receipts. Its authority interface requires Trip-owned acceptance, authenticated actor, payment and verified pickup; completion requires durable Trip COMPLETED. [Host registration](../../../backend/src/Services/Driver/Program.cs) uses UnknownTripLifecycleAuthority. The primitive is not a working production integration.
- [Trip cleanup registration](../../../backend/src/Services/Trip/Program.cs) and [Driver release route](../../../backend/src/Services/Driver/Api/DriverEndpoints.cs) restrict HTTP cleanup to Development. Trip has no Driver-scoped read/Start/Complete routes.
- [BearerBaseline](../../../backend/src/BuildingBlocks/Security/BearerBaseline.cs) already validates signed HS256 JWTs, issuer, audience, lifetime, algorithm and one nonempty subject. It is not called by Trip or Driver hosts. [Identity](../../../backend/src/Services/Identity/Program.cs) has health/info routes only. [Gateway](../../../backend/src/Gateway/Program.cs) has no business proxy routes. [Android authentication](../../../android/data/src/main/java/dev/ridehailing/mobile/data/auth/DefaultAuthRepository.kt) fails closed. Do not introduce another JWT implementation or mistake validator configuration for credential issuance.
- [Android repository](../../../android/data/src/main/java/dev/ridehailing/mobile/data/trip/RealTripRepository.kt) implements Rider reads; Start/Complete return unavailable. [DriverTrip ViewModel](../../../android/presentation/src/main/java/dev/ridehailing/mobile/presentation/driver/trip/DriverTripViewModel.kt) initializes pickup Unverified. Its only setter is explicitly a testing seam. Wiring new HTTP methods alone cannot produce a legal production Start.

## Alternatives

| Criterion | A: authenticated service HTTP | B: command/event inbox-outbox | C: narrow hybrid |
|---|---|---|---|
| Existing infrastructure | Driver local command/replay and Development cleanup adapters help; requires durable HTTP acceptance delivery | Existing RabbitMQ, receipts, manual ACK, confirmed publication and Payment integration | Reuses both established mechanisms and canonical architecture baseline |
| Canonical compatibility | Can satisfy authority, but every initiating intent must survive restart | Can satisfy authority; async delivery still needs Trip permission and exact assignment fences | HTTP carries synchronous authority requests; durable records/events carry recovery |
| Security | Service policy, validated caller and provisioned credentials needed | Broker ACLs, producer ownership and restricted routes needed; envelope is not a credential | Both controls needed; none are fabricated by this ADR |
| Reliability | Persist immutable request before dispatch; retry/read-back same operation after lost response | Atomic producer commit; consumer transaction/receipt before ACK; duplicate/reorder handling | Same HTTP discipline plus existing outbox/inbox semantics |
| Operations | Adds an HTTP delivery/retry loop for durable acceptance facts | Adds Driver command topology/consumer and async operation query model | Existing broker operations plus narrow guarded HTTP boundaries |
| Recovery | Durable intent, lease and exact request fingerprint required | Lease/redelivery/receipt pattern already present; distinguish MessageId from business OperationId | Durable Trip intent prevents cancellation/alternate work while Driver outcome is unknown |
| Implementation scope | Broadens HTTP recovery beyond current integration convention | Broadens command topology and replaces the synchronous authority seam | Adds only necessary adapters and persisted lifecycle coordination |
| W11 effect | Rescue must understand pending remote commands | Rescue must fence pending commands and old event versions | Rescue must fence pending operation and exact assignment regardless of delivery |
| Testability | Real HTTP plus database faults; application handler tests insufficient | Real broker plus DB/ACK crash tests; direct handler pumping is component proof | Both layers need explicit evidence; no full E2E inference from either alone |
| Duplication | Risks a second durable delivery engine alongside existing outbox | Risks replacing existing HTTP authority primitives with parallel async protocols | Lowest duplication given existing authority interfaces and durable Payment workflow |

Recommendation: C. A and B are viable mechanisms, but are not selected because they duplicate or replace more existing integration machinery. They are not rejected as inherently unsafe. No transport choice can create missing pickup verification authority. No wire contract or production permission is approved by this recommendation alone.

## Proposed contract boundaries after the decision

- Driver acceptance: authenticated assigned Driver intent reaches B; B validates exact Trip/Driver/Reservation/MatchingRound and current version, persists acceptance evidence and its immutable operation fingerprint, advances source revision, and writes DriverAccepted in the same transaction. Never synthesize acceptance from a UI snapshot or equate reservation with acceptance.
- Use actual MessageEnvelopeV1 fields: MessageId, MessageType, SchemaVersion, OccurredAt, CorrelationId, CausationId, AggregateId, AggregateVersion; DriverTransitionPayload carries driverId, tripId, reservationId, matchingRound, releaseReason. Keep the logical acceptance OperationId in durable B evidence, distinct from MessageId. Existing W09 DriverReserved/ReservationReleased routing and shape remain compatible. Extend relay eligibility only with the new validated producer; do not enable the relay.
- Start: authenticated Driver intent enters A. A validates actor/current assignment, Trip version/state, payment and real pickup evidence, then commits an immutable pending operation before calling B. A pending Start must fence cancellation/release and later assignment changes. B validates Trip authority against the complete operation, then locks its own Driver/history and commits with OCC and a durable receipt. A reconciles that exact operation after uncertainty before committing IN_PROGRESS; no false success or new identity. The persisted pending operation is necessary because a permission query alone is not a cross-service transaction fence.
- Complete: A first commits physical COMPLETED and capture/Driver completion obligations atomically. B consumes/reconciles the exact operation against durable Trip completion. Failures leave forward-recovery work, not Trip rollback. Driver may become AVAILABLE only through its own guarded transaction. Trip completion and payment settlement remain separate projections.
- Release: existing exact reservation authority remains B-owned, rejects ON_TRIP and protects newer ownership; A persists and retries the original obligation. Production credentials, policies and reconciliation must replace the Development-only gate without weakening it.
- HTTP errors follow existing envelopes: Applied/Replay 200 with authoritative evidence; validation 400; unauthenticated 401; forbidden 403; foreign/missing resource 404; stale/conflict 409 with refetch; UnknownOutcome 503 with RECONCILE_EXISTING; known unavailable dependency 503 with same-operation retry. Never classify a lost commit response as a known rejection. These are proposed mappings, not implemented routes.
- Driver reads are assignment-scoped from verified subject, never body DriverId. Safe receipt state comes only from persisted A/C evidence: AUTHORIZED, CAPTURE_PENDING, CAPTURED, REQUIRES_REVIEW, or UNAVAILABLE when evidence is absent. Operation keys/provider secrets stay internal.

## Blocking scope conflict

The top-level authority is explicit:

1. [Doc 00 §4.10](../../../docs/00-product-scope-flows.md): Start requires current PickupChallenge verified.
2. [Doc 01 RHI-022 and §6.11](../../../docs/01-trip-matching-safety-contract.md): the current challenge must be VERIFIED before Start.
3. [Doc 05D D-W10-02](../../../docs/05D-member-d-driver-location-android.md): pickup is a placeholder until W12.
4. [Trip.StartTrip](../../../backend/src/Services/Trip/Domain/Trip.cs): comments explicitly defer pickup enforcement to W12; the signature takes no challenge and the implementation checks only state, assignment and payment.
5. [TripStartGuard](../../../android/domain/src/main/kotlin/dev/ridehailing/mobile/domain/trip/TripStartGuard.kt) requires verified pickup, and the production ViewModel cannot obtain it.

The hierarchy resolves the safety requirement: retain verified pickup. It does not authorize pulling the real W12 feature into a narrowly scoped W10 transport repair. The requested successful Driver Start and two-device closure cannot both be demonstrated using an Unverified placeholder. Reusing the testing setter or accepting a client challenge ID as proof would violate the request.

This is a scope/acceptance decision, not an unresolved claim that HTTP versus RabbitMQ determines authority. Neither transport alternative fixes it. Credentials are a separate allowed deployment dependency and are not the reason for this decision barrier.

## Precise leader decision requested

Choose one before runtime mutation:

1. **Recommended: authorize narrow real pickup verification in this repair.** Keep RHI-022. Add A-owned persisted, expiring, assignment-bound challenge creation and verification, authenticated Rider disclosure/Driver submission, retry/replay protection, safe storage and telemetry, D real API wiring, and wrong/expired/replayed/superseded challenge proofs. This advances a W12 capability into W10; it does not authorize Ride Rescue or changes to W12 source branches. Real issuance/device execution remain separate operational dependencies.
2. **Keep the W10 scope and approve incomplete successful-Start acceptance.** Implement the approved lifecycle interfaces with a fail-closed pickup guard; leave production Start and end-to-end baseline closure blocked until real verification arrives. Report partial acceptance, never READY_FOR_FRESH_INDEPENDENT_REVIEW for complete W10 runtime acceptance.

A PIN bypass or fake verified state is not offered. No canonical document or explicit user choice is silently reversed. The authority for this pause is the user's Section 5 architecture stop rule and Section 9 prohibition on a fake pickup challenge, together with the stated document hierarchy; it is not an additional skill approval gate.

## Consequences and resume

No runtime source, schema, security settings, routing, Android behavior, relay configuration or protected branch was changed. Continue from the repair branch after the decision; do not reconstruct the inherited candidate. Preserve all original authors and existing leader corrections. Then refine operation persistence/migrations, implement the proposed boundaries, verify the mandatory scenarios at their real layers, run final gates, and seal a new candidate. A fresh session must independently review it before delivery.

## Approved leader decision — 2026-10-26

The leader explicitly approved Option C (hybrid authenticated idempotent HTTP plus existing durable outbox/inbox) and fail-closed W10 pickup sequencing. This supersedes the pending decision above without deleting its rationale. Full PickupChallenge remains W12; RHI-022/029/030 remain mandatory. W10 production Start must return an explicit precondition failure until real server-owned verified evidence exists. No configuration, mobile boolean, fixture or permissive provider may satisfy that guard. Positive preconditioned component tests do not prove PIN verification or a full physical ride.

Source completion and local infrastructure integration may be reviewed independently of full G1 physical closure, production credential provisioning, relay authorization and real-device execution. Implement the approved transport, exact operations, acceptance producer, scoped reads, safe receipt projection and Android calls now. No further scope approval is needed for that work. Production relay remains disabled.
