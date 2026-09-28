# RIDE-HAILING MOBILE — MEMBER C EXECUTION PLAYBOOK
## Payment · RabbitMQ · Outbox Reliability · Dedup/DLQ · Notification/FCM · Pickup-PIN Trust · Observability · Fault/Release Platform

> **Document:** `docs/05C-member-c-trust-closure-platform.md`  
> **Type:** Individual Execution Playbook / 16-week chronological delivery guide  
> **Status:** **PROPOSED FREEZE v1.0 — REVIEW CANDIDATE**  
> **Baseline date:** 2026-09-26  
> **Member:** **C**  
> **Primary shared-core role:** Payment Service · Payment idempotency · RabbitMQ topology/conventions · MessageEnvelope · publisher confirms · manual consumer ACK · dedup · retry/DLQ · shared Outbox relay support · Notification worker · OpenTelemetry · Docker Compose/infra · deterministic fault platform  
> **Primary Mobile role:** Payment/receipt projection · Notification/FCM backend path · PickupChallenge trust/security review · Mobile-facing observability · privacy/log hygiene · release/CI/evidence integration  
> **Planning horizon:** 16 weeks  
> **Physical planning envelope:** **~180 focused hours total**  
> **Existing DS03-aligned core envelope:** ~150 h  
> **Incremental Mobile-specific envelope:** ~30 h  
> **Normative hierarchy:** `00 → 01 → 02 → 03 → 04 → 05C`  
> **Execution rule:** this playbook refines sequencing, task size, learning notes, evidence and handoffs. It MUST NOT redefine product semantics, invariant meaning, authority or architecture owned by Docs 00–04.

> **Core principle for Member C:**  
> **Messaging is not correctness by itself. Payment is not “a mock endpoint.” Notification is not business truth. C's job is to make every cross-service side effect explicit, idempotent, observable and recoverable so that duplicate delivery, lost responses, process crash, broker interruption, poison messages and mobile notification failure cannot create a second logical business effect or corrupt Trip/Driver state.**

---

# 0. How to use this playbook

This file is an execution document.

At the start of every week C should be able to answer:

1. What is the canonical shared DS03 work that is physically implemented once?
2. What additional Mobile-only or Mobile-extension delta exists?
3. What exact delivery/failure window is being closed?
4. Which stable identity makes retry safe?
5. Which component owns the business truth?
6. Which test intentionally breaks the system?
7. Which evidence proves the final state, rather than merely showing plausible logs?

Each week is structured as:

```text
objective
→ minimum theory
→ issue pack
→ implementation order
→ failure windows
→ tests/evidence
→ cross-team review
→ exit criteria
```

Do not replace upstream project contracts with “what the library happens to do.”

---

# 1. Member C role contract

## 1.1 What C owns

| Area | C owns | C must not silently own |
|---|---|---|
| Payment | Payment aggregate/FSM, logical operation idempotency, deterministic provider simulator, authorize/capture/void results | Trip lifecycle |
| RabbitMQ | topology, queue conventions, publisher confirms, manual ACK, delivery/retry/DLQ conventions | business state transitions inside A/B services |
| Message identity | `messageId`, schema/version envelope conventions, correlation/trace propagation | using `correlationId` as business identity |
| Consumer reliability | processed-message dedup pattern, ACK-after-commit template | silently changing aggregate semantics |
| Retry | bounded transport retry/DLQ conventions | side-effect retry that generates a new business identity |
| Outbox platform | shared relay mechanics/publisher-confirm integration | A/B's local authoritative transaction ownership |
| Notification | Notification worker, FCM send, delivery projection/dedup | Trip/Driver/Payment authority |
| Observability | OTel wiring, safe correlation, metrics/log conventions, evidence dashboard | using traces as recovery state |
| Fault tooling | test-only deterministic faultpoint provider/evidence helpers | production chaos endpoint |
| Mobile trust | PIN secrecy/telemetry, FCM signal/refetch contract, payment/receipt projection | PIN current-assignment domain owner (A) |
| Security/infra | env/bootstrap, secret/config checks, DB credential isolation support | full identity platform |
| Release | CI/release/fault evidence integration | owning all team CI semantics alone |

## 1.2 C's most important invariants

Primary/shared:

```text
RHI-006  same logical operation <= one logical effect
RHI-019  Android/FCM/realtime cannot mutate business authority
RHI-022  StartTrip depends on authoritative Payment + current pickup verification
RHI-023  physical COMPLETED remains terminal despite later capture failure
RHI-024  notification failure cannot mutate/rollback business state
RHI-025  local service transaction cannot commit a partial invariant-breaking mutation
RHI-029  PickupChallenge is current-assignment bound and clear PIN is not leaked
RHI-030  stale/wrong/replayed challenge cannot satisfy current StartTrip
```

C must actively review the mechanics supporting:

```text
RHI-005 exact compensation fencing
RHI-008 UNKNOWN reservation
RHI-018 cancellation cleanup
RHI-027 Ride Rescue cleanup-before-replacement
RHI-028 stale old Driver/round rejection
```

because retry/message behavior can accidentally undermine them.

## 1.3 C's liveness responsibilities

```text
RHL-002 exact reservation cleanup eventually progresses or becomes visible failure
RHL-003 Ride Rescue leaves RECOVERING only after durable/conclusive cleanup
RHL-004 Saga/Outbox/Payment work resumes, compensates or becomes reviewable
RHL-006 signal outage does not prevent client convergence
```

## 1.4 C's defense anchors

C must be able to defend four ideas from memory:

1. **Publisher confirm and consumer ACK protect different boundaries.**
2. **At-least-once delivery implies duplicate delivery is normal, so business dedup/idempotency is required.**
3. **Payment timeout can be an unknown remote outcome; stable `operationKey` prevents duplicate logical charge/effect.**
4. **Observability explains a workflow but never substitutes for persisted Saga/Outbox/dedup state.**

---

# 2. Mental models C must master

## 2.1 Publisher confirms vs consumer acknowledgements

RabbitMQ defines these as orthogonal mechanisms.

Publisher side:

```text
producer
→ broker
→ publisher confirm
```

Question answered:

> Did the broker accept the publication according to the queue's durability semantics?

Consumer side:

```text
broker
→ consumer
→ local processing
→ consumer ACK
```

Question answered:

> May the broker consider this delivery successfully processed?

A publisher confirm does not mean a consumer completed processing.

A consumer ACK says nothing about whether the publisher originally saw a confirm.

For critical paths:

```text
publish
→ confirm

consume
→ local durable commit
→ ACK
```

RabbitMQ explicitly documents publisher confirms and consumer acknowledgements as separate, orthogonal data-safety mechanisms.

## 2.2 Why at-least-once means duplicates are expected

Failure window:

```text
consumer receives M
→ commits business effect
→ process dies before ACK
```

RabbitMQ cannot know the commit happened.

It redelivers M.

Correct response is not “RabbitMQ duplicated incorrectly.”

Correct architecture:

```text
messageId M
→ consumer checks local dedup
→ sees already processed
→ no second logical effect
→ ACK
```

Therefore:

```text
at-least-once transport
+
idempotent/deduplicated business handling
=
effectively-once logical effect where defined
```

The project does not claim exactly-once transport.

## 2.3 Transactional Outbox

Danger:

```text
commit business DB
then publish message
```

Crash between the two creates:

```text
business state changed
message permanently missing
```

Outbox:

```text
BEGIN local transaction
  change business state
  insert outgoing intent/message
COMMIT
```

Relay later:

```text
claim row
→ publish
→ wait for confirm
→ mark sent
```

A lost publisher confirmation may cause republish.

That is acceptable because `messageId` is stable and consumers deduplicate.

## 2.4 Payment operation identity

For Payment:

```text
messageId
```

and:

```text
operationKey
```

are different.

`messageId` identifies one integration message.

`operationKey` identifies one logical business side effect:

```text
Authorize Trip T
Capture Trip T
Void authorization for Trip T
```

A retry of the same logical effect reuses `operationKey`.

A re-publication of the same integration message reuses `messageId`.

Stripe's public API documentation is a useful production analogy: idempotency keys let clients safely retry after connection errors without accidentally performing the same create/update operation twice.

## 2.5 UNKNOWN Payment outcome

Simulated provider receives:

```text
Authorize(operationKey K)
```

Effect may happen, response may be lost.

Therefore:

```text
timeout != decline
timeout != no effect
```

C must support:

```text
same K
→ lookup/reconcile existing provider/logical result
```

Never:

```text
timeout
→ generate K2
→ authorize again
```

## 2.6 Retry classification

Not every failure is retryable.

Minimum classes:

```text
VALIDATION/PERMANENT
AUTH/PERMISSION
DOMAIN CONFLICT
TRANSIENT SAFE RETRY
UNKNOWN SIDE-EFFECT OUTCOME
POISON/SCHEMA
DEPENDENCY OUTAGE
```

Question before retry:

> Does repeating this exact logical command with the same identity preserve business semantics?

If not known, do not let generic middleware decide blindly.

## 2.7 Poison message vs transient failure

Transient:

```text
dependency unavailable
```

may succeed later.

Poison/permanent:

```text
unsupported schema
invalid immutable contract
deterministic handler failure
```

will not improve because the broker redelivers it 500 times.

Correct:

```text
bounded retry
→ observable DLQ/error
→ healthy messages keep flowing
```

RabbitMQ 4.3 quorum queues expose poison-message handling and delayed retry capabilities, but C still owns application-level classification and safe redrive policy.

## 2.8 Notification/FCM is signal, not truth

Backend business commit:

```text
Trip becomes DRIVER_ACCEPTED
```

then notification may be sent:

```text
resourceId = tripId
eventType = TRIP_UPDATED
```

Android:

```text
receive signal
→ GET canonical Trip
→ render current state
```

If FCM:

- delays;
- duplicates;
- is missed;
- app is backgrounded;

business truth remains unchanged.

Firebase documents different foreground/background delivery paths and notes that `onMessageReceived` has a short execution window. That makes it unsuitable as a durable workflow engine.

## 2.9 Observability identity vs business identity

Separate:

```text
traceId       = observed execution
correlationId = long-running flow correlation
messageId     = logical integration message
operationKey  = Payment business operation
reservationId = Driver fencing identity
tripId        = ride identity
```

OpenTelemetry messaging conventions describe propagation of message-creation context so producer and consumer traces can correlate. Trace context helps explain a flow; it must not be required to recover it.

---

# 3. C's working method

## 3.1 Learning loop

For any unfamiliar reliability mechanism:

```text
1. READ DOC 00–04
2. NAME THE FAILURE WINDOW
3. READ ONE PRIMARY SOURCE
4. DRAW TIMELINE
5. IMPLEMENT MINIMAL REAL BROKER/DB SPIKE
6. CRASH IT DELIBERATELY
7. ASSERT FINAL BUSINESS STATE
8. SAVE EVIDENCE
9. SECOND REVIEW
```

Five-line note:

```text
Failure window:
Stable identity:
Retry owner:
Durable state:
Proof:
```

Research timebox:

```text
45–90 min normal
<=2 h difficult broker/reliability topic before A/B sync
```

Do not spend early weeks comparing:

- Kafka;
- NATS;
- Pulsar;
- service mesh;
- multiple tracing backends;
- event sourcing platforms;
- cloud notification vendors.

## 3.2 WIP

Maximum:

```text
2 implementation issues In Progress
```

One infra/review issue may coexist.

## 3.3 Issue naming

Examples:

```text
C-W05-01 [SHARED-CORE] Implement duplicate-safe Payment authorize
C-W08-02 [SHARED-CORE] Implement manual-ACK consumer template
C-W09-02 [SHARED-CORE] Prove commit-before-ACK redelivery safety
C-W11-M01 [MOBILE-EXTEND] Add FCM notification adapter
C-W12-M02 [MOBILE-EXTEND] Enforce Pickup PIN telemetry secrecy
C-W13-M01 [MOBILE] Prove notification loss does not block convergence
```

## 3.4 Every issue body

```text
Why:
Mode:
Canonical docs:
Affected RHI/RHL/ARCH:
Business authority:
Logical identity:
Message identity:
Durable boundary:
Retry owner:
Failure window:
Duplicate behavior:
Unknown-outcome behavior:
Security/privacy:
Tests:
Evidence:
Estimate:
Reviewer:
Blocked by:
Definition of Done:
```

## 3.5 Evidence folders

```text
evidence/member-c/
├─ w04-payment/
├─ w06-payment-idempotency/
├─ w07-retry-dlq/
├─ w08-rabbit-core/
├─ w09-dedup/
├─ w10-payment-saga/
├─ w11-fault-notification/
├─ w12-otel-pin-security/
├─ w14-rabbit-ha/
└─ final/
```

---

# 4. Capacity map

| Week | Planned physical hours | Main mode |
|---:|---:|---|
| W1 | 9 | SHARED-CORE |
| W2 | 10 | SHARED-CORE |
| W3 | 9 | SHARED-CORE |
| W4 | 10 | SHARED-CORE |
| W5 | 10 | SHARED-CORE + small Mobile contract |
| W6 | 12 | SHARED-CORE |
| W7 | 12 | SHARED-CORE |
| W8 | 13 | SHARED-CORE |
| W9 | 14 | SHARED-CORE |
| W10 | 15 | SHARED-CORE |
| W11 | 14 | SHARED-CORE + MOBILE-EXTEND |
| W12 | 13 | SHARED-CORE + MOBILE-EXTEND |
| W13 | 11 | DS experiment support + Mobile resilience |
| W14 | 8 | DS HA validation + Mobile hardening |
| W15 | 10 | release/report |
| W16 | 10 | final/demo/defense |
| **Total** | **180 h** | ~150 h shared/DS-aligned + ~30 h Mobile-specific |

---

# 5. Week 1 — Understand delivery safety, Payment semantics and C's boundary
**Planned: 9 h**  
**Mode: SHARED-CORE**

## 5.1 Objective

C can explain:

```text
publisher confirm
consumer ACK
at-least-once
duplicate delivery
Payment FSM
operationKey
UNKNOWN outcome
Saga compensation
observability vs recovery
```

without opening code.

## 5.2 Required project reading

Read:

```text
00:
Payment Simulator
notification/refetch
Pickup PIN
product failure UX

01:
Payment state
RHI-006
RHI-022..025
RHI-029/030
RHL-004/006
messaging/Outbox semantics

02:
RabbitMQ architecture
Outbox
Saga
Notification
Payment
OTel
security/privacy

03:
REL-04/05/06/08/09/14/15/16
SEC-03/04/05
evidence bundle

04:
Member C role
W9/W10 protected core
Mobile trust/closure responsibilities
```

External primary references:

- RabbitMQ confirm/ACK;
- RabbitMQ quorum queue overview;
- Saga/compensation;
- OpenTelemetry messaging propagation.

## 5.3 Issue pack

### C-W01-01 `[SHARED-CORE]` Extract C-owned invariants/failure windows · 1.5 h

Table:

| Scenario | Durable truth | Stable ID | Dangerous window | Expected recovery |
|---|---|---|---|---|
| Payment authorize | Payment DB | operationKey | effect before lost response | same-key reconcile |
| publish | Outbox + broker | messageId | publish before confirm loss | republish same ID |
| consume | consumer DB | messageId | commit before ACK | dedup redelivery |
| notification | business owner DB | resourceId | signal missing | client refetch |
| Saga compensation | Saga + exact business IDs | trip/reservation/operation | dependency outage | persisted retry |

### C-W01-02 Draw publisher crash windows · 1 h

At least:

```text
before publish
after publish before confirm
after confirm before local mark
```

For each:

- can duplicate happen?;
- can message be lost?;
- what identity survives?

### C-W01-03 Draw consumer crash windows · 1 h

```text
before business commit
after business commit before ACK
after ACK
```

### C-W01-04 Build Payment transition matrix · 1.5 h

States:

```text
NOT_STARTED
AUTHORIZING
AUTHORIZED
AUTH_FAILED
VOIDED
CAPTURING
CAPTURED
CAPTURE_PENDING
REQUIRES_REVIEW
```

Commands:

```text
Authorize
Capture
Void
Reconcile
```

Every cell:

```text
ALLOW
IDEMPOTENT EXISTING RESULT
CONFLICT
PENDING/RECONCILE
```

### C-W01-05 Build identity matrix · 1 h

Explain:

```text
operationKey
messageId
correlationId
traceId
tripId
reservationId
```

### C-W01-06 Build C GitHub/evidence view · 1 h

### C-W01-07 Team boundary walkthrough · 1 h

Ask A:

- what does Payment result allow Trip to do?
- what state is pivot?

Ask B:

- which retry belongs in Matching vs broker?
- what does UNKNOWN reserve need?

Ask D:

- what should FCM contain?
- what client state must be refetched?

### C-W01-M01 `[MOBILE preparation]` Trust/closure state draft · 1 h

Mobile-visible:

```text
payment pending
payment authorized
capture pending/review
notification received → refresh
pickup challenge errors
```

## 5.4 Theory checkpoint

C answers:

1. Why can publish-confirm loss cause duplicate publication?
2. Why does ACK-after-commit matter?
3. Why is `messageId` not `operationKey`?
4. Why can Trip remain COMPLETED if capture fails?
5. Why can a trace not resume a Saga?
6. Why must FCM not contain authoritative payment success?

## 5.5 Exit

GREEN when A/B can repeat C's four failure timelines accurately.

---

# 6. Week 2 — Reproducible infrastructure, Rabbit topology and observability bootstrap
**Planned: 10 h**  
**Mode: SHARED-CORE**

## 6.1 Objective

Reach a reproducible infrastructure baseline before business messaging is schedule-critical.

## 6.2 Issue pack

### C-W02-01 Build canonical core Compose profile · 1.5 h

Include:

```text
PostgreSQL
Redis
RabbitMQ
current service skeletons
optional OTel Collector profile
```

Do not add every future tool.

### C-W02-02 Add healthchecks/bootstrap ordering · 1 h

Use health dependencies only where they remove startup races.

Do not assume `container running == dependency ready`.

### C-W02-03 Create `.env.example` + config validation · 0.75 h

No real secret committed.

### C-W02-04 Freeze `MessageEnvelopeV1` · 1.25 h

Conceptual fields:

```text
messageId
messageType
schemaVersion
occurredAt
correlationId
causationId?
aggregateId
aggregateVersion?
payload
```

### C-W02-05 Freeze trace propagation convention · 0.75 h

Trace context in transport metadata/headers.

Business `correlationId` in envelope.

Do not merge them.

### C-W02-06 Build Rabbit topology-as-code skeleton · 1.5 h

Define version-controlled:

```text
exchanges
queues
bindings
retry/dead-letter destinations
durability
critical vs noncritical queue category
```

### C-W02-07 Add OTel .NET bootstrap · 1 h

At least:

- service resource;
- ASP.NET trace;
- outbound HTTP trace;
- one custom span.

### C-W02-08 Prove one sample end-to-end trace · 0.75 h

### C-W02-09 CI smoke/bootstrap script · 0.75 h

### C-W02-10 A/B review · 0.75 h

Ensure envelope fields satisfy Trip/Matching lineage.

## 6.3 Exit `G0`

From clean environment:

```text
compose up
→ dependencies healthy
→ one service request
→ one trace
```

---

# 7. Week 3 — Identity/security baseline and real integration harness
**Planned: 9 h**  
**Mode: SHARED-CORE**

## 7.1 Objective

Prepare real PostgreSQL/RabbitMQ integration fixtures and basic security isolation.

## 7.2 Issue pack

### C-W03-01 Complete auth/role baseline with team · 1.5 h

Enough for:

```text
Rider
Driver
test/admin where explicitly needed
```

No SSO/KYC platform.

### C-W03-02 RabbitMQ disposable integration fixture · 1.5 h

Test starts real broker.

### C-W03-03 PostgreSQL disposable integration fixture · 1 h

C uses Payment DB and shared fixture patterns.

### C-W03-04 Test isolation strategy · 0.75 h

Unique:

- DB/schema;
- queue namespace;
- test run ID where needed.

### C-W03-05 DB credential isolation check · 1 h

At least one wrong-service DB access must fail with real credential.

### C-W03-06 Security negative-test skeleton · 1 h

Cases:

```text
missing token
expired token
tampered token
wrong role
```

### C-W03-07 Secret/config scan baseline · 0.75 h

### C-W03-08 CI real-dependency smoke · 0.75 h

### C-W03-M01 `[MOBILE]` Notification registration contract draft · 0.75 h

Conceptual only:

```text
user/device installation
FCM registration token
role/account association
token refresh
token invalidation
```

No Firebase send integration yet.

## 7.3 Exit

Integration tests use real broker/DB where semantics matter.

---

# 8. Week 4 — Payment FSM, operation storage and Notification worker skeleton
**Planned: 10 h**  
**Mode: SHARED-CORE**

## 8.1 Objective

Payment is a real authoritative aggregate before asynchronous delivery complexity is added.

## 8.2 Payment theory

Payment Simulator is intentionally fake only at provider boundary.

The following are **real system semantics**:

```text
logical operation identity
state transition
idempotency
timeout uncertainty
Saga integration
capture-after-completion forward recovery
```

## 8.3 Issue pack

### C-W04-01 Implement Payment aggregate/FSM · 2 h

No public status setter.

Methods express intent.

### C-W04-02 Payment illegal-transition suite · 1 h

Examples:

```text
Capture before Authorized
Void after Captured
Authorize after terminal incompatible result
```

### C-W04-03 Add `payment_operations` persistence · 1 h

Fields conceptually:

```text
operationKey
tripId
operationType
requestFingerprint
state/result
providerReference?
createdAt
updatedAt
```

Unique `operationKey`.

### C-W04-04 Implement deterministic provider modes · 1.5 h

Testing/dev modes:

```text
SUCCESS
DECLINE
TRANSIENT_503
TIMEOUT_BEFORE_EFFECT
TIMEOUT_AFTER_EFFECT
SLOW_SUCCESS
```

Mode selected explicitly by fixture/config.

No randomness for required proof.

### C-W04-05 Persist provider/logical result · 1 h

Enough to reconcile `TIMEOUT_AFTER_EFFECT`.

### C-W04-06 Create Notification worker skeleton · 1 h

Worker can record:

```text
logical notification identity
resourceId
delivery attempt status
```

No FCM yet.

### C-W04-07 Notification authority test · 0.5 h

Prove worker cannot change Trip/Payment business tables.

### C-W04-M01 Payment snapshot/receipt contract with A/D · 1 h

Safe Mobile fields:

```text
paymentStatus
amount/currency from Trip/Fare snapshot
receipt/result labels
capture pending/review
```

No provider secret.

### C-W04-08 Evidence/review · 1 h

## 8.4 Exit

Payment state semantics testable without RabbitMQ.

---

# 9. Week 5 — Payment idempotency and stable contracts
**Planned: 10 h**  
**Mode: SHARED-CORE + small Mobile contract**

## 9.1 Objective

Prove duplicate logical Payment operations are safe before broker redelivery multiplies them.

## 9.2 Issue pack

### C-W05-01 Implement duplicate-safe Authorize · 1.5 h

Cases:

```text
same key + same request
same key + conflicting request
same key while pending
same key after success
same key after terminal decline
```

### C-W05-02 Add request fingerprint/semantic comparison · 1 h

Prevent same idempotency key from silently meaning a different operation payload.

### C-W05-03 Implement Capture idempotency · 1 h

### C-W05-04 Implement Void idempotency · 1 h

### C-W05-05 Concurrent same-key integration test · 1.5 h

Real PostgreSQL unique constraint.

### C-W05-06 Freeze Payment events · 1 h

Examples conceptually:

```text
PaymentAuthorized
PaymentAuthorizationFailed
PaymentCaptured
PaymentCapturePending
PaymentRequiresReview
PaymentVoided
```

Trip decides its own transitions; Payment event does not directly mutate Trip DB.

### C-W05-07 Freeze `operationKey` derivation/creation responsibility · 0.75 h

Same logical effect must reuse it.

### C-W05-M01 Mobile payment/receipt state mapping · 0.75 h

With A/D.

### C-W05-08 A contract review · 0.75 h

### C-W05-09 Evidence · 0.75 h

## 9.3 Production analogy

Stripe's API documentation describes idempotency keys as a mechanism for safely retrying create/update requests after connection failure without performing the same logical operation twice. The project applies the same principle to its simulated Payment operations, while keeping its own domain semantics.

## 9.4 Exit

`RHI-006` Payment proof exists before messaging.

---

# 10. Week 6 — Payment concurrency and unknown provider outcomes
**Planned: 12 h**  
**Mode: SHARED-CORE**

## 10.1 Objective

Prove Payment idempotency under race and response-loss ambiguity.

## 10.2 Issue pack

### C-W06-01 Build concurrent Authorize harness · 1.5 h

N:

```text
10
50
100
```

all use:

```text
same operationKey
same Trip
same amount/currency
```

### C-W06-02 Assert one logical Payment operation · 1 h

From DB, not only client results.

### C-W06-03 Add TIMEOUT_AFTER_EFFECT fault mode · 1 h

Provider/logical effect persists, response suppressed.

### C-W06-04 Implement reconcile by `operationKey` · 1.5 h

Result:

```text
AUTHORIZED
DECLINED
PENDING
NOT_FOUND/NOT_STARTED
```

according to simulator contract.

### C-W06-05 Prove same-key retry after timeout · 1.5 h

No second logical effect.

### C-W06-06 TIMEOUT_BEFORE_EFFECT test · 0.75 h

Ensure eventual retry can execute same logical operation.

### C-W06-07 Conflicting same-key request test · 0.75 h

Must reject instead of mutating old operation semantics.

### C-W06-08 Metrics baseline · 0.75 h

```text
payment_idempotency_hit_total
payment_unknown_total
payment_reconcile_total
provider_mode outcome
```

### C-W06-09 Review with A/B · 1 h

A:

- Saga operation identity.

B:

- compare Payment UNKNOWN vs reservation UNKNOWN.

### C-W06-M01 Mobile receipt status review · 0.5 h

Ensure UNKNOWN/PENDING isn't rendered as definite failure.

### C-W06-10 Evidence pack · 0.75 h

## 10.3 Exit

100 concurrent same-key calls → one logical operation.

---

# 11. Week 7 — Retry taxonomy, DLQ and poison-message policy
**Planned: 12 h**  
**Mode: SHARED-CORE**

## 11.1 Objective

Freeze bounded retry behavior before RabbitMQ becomes the backbone.

## 11.2 Theory

Three questions are separate:

```text
Should this delivery be retried?
When should it retry?
Who owns retry?
```

A broker can provide redelivery mechanics.

It cannot infer all business semantics.

## 11.3 Issue pack

### C-W07-01 Define canonical error classification · 1.5 h

Table:

| Class | Example | Broker retry? | Business reconcile? | DLQ? |
|---|---|---:|---:|---:|
| transient dependency | temporary DB/service outage | bounded | maybe | after limit |
| permanent schema | unsupported version | no/very limited | no | yes |
| domain conflict | illegal current state | no | refresh/no-op | maybe error record |
| duplicate | same messageId | no | canonical no-op | no |
| unknown side effect | remote call timeout | not solved by blind broker retry | yes same identity | no immediate |
| auth/config | broken credential | bounded operational retry may be harmful | operator fix | observable |

### C-W07-02 Centralize retry policy config · 1 h

Avoid copy-pasted per-consumer magic numbers.

### C-W07-03 Implement bounded delayed retry topology/policy · 1.5 h

Use project-chosen mechanism.

RabbitMQ 4.3 quorum queues support delayed retry, but using the broker feature is optional; semantics remain app-owned.

### C-W07-04 Implement DLQ/error visibility · 1 h

Store enough:

```text
messageId
type
schemaVersion
attempt count
failure class/code
first/last failure time
correlationId
```

No secrets.

### C-W07-05 Safe redrive procedure · 1 h

Rules:

- inspect;
- fix cause;
- preserve message identity where replaying same logical message;
- do not “redrive everything” blindly.

### C-W07-06 Poison message test · 1.5 h

Unsupported schema/permanent handler error.

Assert:

```text
finite attempts
DLQ
healthy message behind it processes
```

### C-W07-07 Hot requeue loop prevention · 0.75 h

No indefinite immediate `requeue=true`.

### C-W07-08 Prefetch baseline · 0.75 h

Small conservative initial value.

Do not optimize throughput yet.

### C-W07-09 Retry/DLQ metrics · 0.75 h

### C-W07-10 A/B review · 1 h

Check retry multiplication.

### C-W07-M01 Mobile notification retry note · 0.25 h

FCM send failure is notification-delivery retry, not Trip retry.

## 11.4 Exit

Poison message cannot starve healthy traffic indefinitely.

---

# 12. Week 8 — RabbitMQ event backbone: confirms, ACK and context propagation
**Planned: 13 h**  
**Mode: SHARED-CORE**

## 12.1 Objective

Reach real broker delivery semantics over one complete asynchronous path.

## 12.2 Issue pack

### C-W08-01 Implement shared publisher abstraction · 1.5 h

Responsibilities:

- stable message identity;
- persistent/durable settings according to queue category;
- publish outcome;
- confirm wait/handling;
- tracing headers.

No business rules.

### C-W08-02 Implement publisher confirm result model · 1 h

Distinguish:

```text
CONFIRMED
NACKED
UNROUTABLE if mandatory policy used
UNKNOWN/CONNECTION_LOSS
```

Do not convert UNKNOWN to “not published.”

### C-W08-03 Implement manual-ACK consumer template · 1.5 h

Flow:

```text
receive
→ create/process trace
→ handler transaction
→ commit
→ ACK
```

Failure before commit:

- no ACK;
- redelivery/retry policy.

### C-W08-04 Disable auto-ACK on critical paths · 0.5 h

### C-W08-05 Integrate `MessageEnvelopeV1` · 0.75 h

### C-W08-06 Implement trace-context propagation · 1 h

OpenTelemetry messaging conventions recommend propagating message creation context so consumer traces can correlate to producers.

### C-W08-07 Real RabbitMQ happy-path integration test · 1 h

Example:

```text
Trip → RideRequested → Matching
```

or:

```text
Trip Saga → AuthorizePayment → Payment
```

### C-W08-08 Publisher confirm test · 1 h

### C-W08-09 Manual ACK timing test · 1 h

Verify no ACK before handler durable completion.

### C-W08-10 Connection-loss handling smoke · 0.75 h

### C-W08-11 Team crash-window walkthrough · 1 h

A/B should explain C's mechanics back.

### C-W08-M01 Notification signal contract review · 0.5 h

Ensure event envelope/business signal distinction.

### C-W08-12 Evidence pack · 0.5 h

## 12.3 Key source fact

RabbitMQ states that publisher confirms and consumer delivery acknowledgements are orthogonal: confirms cover publisher→broker acceptance, while ACKs cover consumer processing acknowledgment.

## 12.4 Exit `G2`

- confirm visible;
- manual ACK visible;
- one real async trace;
- no auto-ACK critical consumer.

---

# 13. Week 9 — Idempotent consumers, crash-before-ACK and duplicate publication
**Planned: 14 h**  
**Mode: SHARED-CORE**

## 13.1 Objective

Turn duplicate delivery into a deterministic no-op at the business layer.

## 13.2 Issue pack

### C-W09-01 Define `processed_messages` local pattern · 1 h

Per consumer/service-owned DB.

Conceptual unique key:

```text
consumer identity + messageId
```

depending on design.

### C-W09-02 Implement dedup + business effect in same local transaction · 2 h

Pattern:

```text
BEGIN
if processed:
    no-op
else:
    apply legal local effect
    insert processed marker
    outbox next intent if required
COMMIT
ACK
```

### C-W09-03 Add `Consumer.AfterBusinessCommitBeforeAck` faultpoint · 1 h

### C-W09-04 Prove commit-before-ACK crash · 2 h

Procedure:

```text
deliver M123
commit business effect + processed M123
hit faultpoint
kill consumer
broker redelivers
dedup no-op
ACK
```

Assert one logical effect.

### C-W09-05 Prove duplicate publish / lost-confirm safety · 1.5 h

Same `messageId`.

Consumer effect once.

### C-W09-06 Re-run poison→DLQ proof · 1 h

### C-W09-07 Review A Trip Outbox relay · 1 h

Questions:

- stable `messageId`?
- mark sent after confirm?
- duplicate publish tolerated?

### C-W09-08 Review B Driver/Matching Outbox · 0.75 h

No custom conflicting relay semantics.

### C-W09-09 Dedup/ACK metrics · 0.75 h

```text
consumer_duplicate_total
consumer_redelivery_total
consumer_process_fail_total
```

### C-W09-10 Team peer rerun · 1 h

A or B runs C's crash test.

### C-W09-M01 Mobile regression signal test · 0.5 h

Duplicate backend notification intent must not produce duplicate business mutation.

### C-W09-11 Evidence pack · 0.5 h

## 13.3 Failure trap

Never:

```text
ACK
→ then commit DB
```

for critical work.

Because crash after ACK/before commit can lose the business effect permanently.

## 13.4 Exit

`REL-06`/dedup proof stable and repeatable.

---

# 14. Week 10 — Integrate Payment with persisted Saga and prove compensation
**Planned: 15 h**  
**Mode: SHARED-CORE**  
**Protected core week**

## 14.1 Objective

Complete C's deepest business/distributed integration with A's persisted Saga.

## 14.2 Happy path

```text
DriverAccepted
→ Trip Saga persists PAYMENT_AUTH_PENDING
→ Trip Outbox AuthorizePayment(K)
→ RabbitMQ
→ Payment consumer dedup
→ Payment AUTHORIZED + Payment Outbox
→ RabbitMQ
→ Trip consumes PaymentAuthorized
→ READY_TO_START
```

## 14.3 Issue pack

### C-W10-01 Implement `AuthorizePayment` consumer · 1.5 h

- dedup message;
- execute/reconcile `operationKey`;
- persist Payment state;
- Outbox result atomically.

### C-W10-02 Implement Payment Outbox result publishing · 1 h

Use shared relay/confirm.

### C-W10-03 Implement Capture command/event path · 1 h

### C-W10-04 Implement Void command/event path · 1 h

### C-W10-05 Final-decline Saga integration · 1.5 h

A handles Trip compensation.

C provides authoritative Payment failure.

### C-W10-06 Prove Driver release after Payment failure · 1.5 h

With A/B.

Final:

```text
Trip legal cancelled/failure state
Driver exact reservation released
Payment terminal result consistent
```

### C-W10-07 Provider transient outage test · 1 h

No duplicate logical operation.

### C-W10-08 Payment service restart test · 1 h

Pending/outbox work resumes.

### C-W10-09 Trip Saga restart compatibility test · 1 h

Event replay/dedup safe.

### C-W10-10 Capture-after-completion failure path · 1 h

Trip remains COMPLETED.

Payment:

```text
CAPTURE_PENDING / REQUIRES_REVIEW
```

### C-W10-11 Duplicate Payment event test · 0.75 h

Trip must not double-transition.

### C-W10-12 Trace full Payment happy/failure path · 1 h

### C-W10-M01 Payment/receipt Mobile projection · 0.75 h

A/D consume safe canonical fields.

### C-W10-M02 Notification trigger contract for Payment/Trip closure · 0.5 h

Signal only.

### C-W10-13 Team review/evidence · 1.5 h

## 14.4 Saga theory

Saga pattern coordinates a sequence of local transactions; compensable steps can have inverse business actions, and pivot/point-of-no-return steps separate compensation from forward recovery.

For this project:

```text
pre-start Payment auth failure
→ compensation possible

post-completion capture failure
→ forward recovery
```

## 14.5 Exit `G1`

A/C can kill/restart Payment/Saga and still reach one legal result.

---

# 15. Week 11 — Deterministic fault platform + Notification/FCM backend
**Planned: 14 h**  
**Mode: SHARED-CORE + MOBILE-EXTEND**

## 15.1 Objective

Replace timing luck with deterministic failure controls and add Mobile notification delivery without making notifications authoritative.

## 15.2 Shared fault platform

### C-W11-01 Implement test-only `FaultPointProvider` · 1.5 h

Requirements:

```text
disabled by default
only test/demo profile
named points
barrier signal
bounded timeout
no remote production enable
```

### C-W11-02 Add consumer commit-before-ACK fault · 0.75 h

### C-W11-03 Add publisher/Outbox confirm-window hooks · 0.75 h

### C-W11-04 Add Payment post-effect response suppression · 0.75 h

### C-W11-05 Add notification forced-failure hook · 0.5 h

### C-W11-06 Evidence collector helper · 1 h

Outputs:

```text
runId
commit
faultpoint
correlationId
messageId
final assertions
artifact paths
```

### C-W11-07 Invariant-auditor integration support · 0.75 h

Read-only test credentials only.

## 15.3 Mobile Notification/FCM extension

### C-W11-M01 Implement device registration persistence/API · 1 h

Need:

```text
account/user
installation/device identity
FCM token
updatedAt
active flag
```

Do not make token a user identity.

### C-W11-M02 Implement FCM adapter behind notification port · 1 h

Notification worker owns delivery attempt.

### C-W11-M03 Define minimum payload · 0.75 h

Allowed:

```text
eventType
resourceType
resourceId
notificationId?
```

Forbidden:

```text
paymentSuccess=true
clear Pickup PIN
authoritative assigned Driver
final mutable business state
```

### C-W11-M04 Token refresh/invalid-token handling · 0.75 h

### C-W11-M05 Delivery dedup/notification identity · 0.5 h

A duplicate signal should not imply duplicate business effect.

### C-W11-M06 Notification failure independence test · 1 h

Force FCM failure.

Assert:

```text
Trip/Driver/Payment authoritative state unchanged
Android canonical refresh can recover later
```

### C-W11-M07 Review D's notification/deeplink intake · 0.75 h

D must refetch.

### C-W11-08 Run each flagship C fault proof repeatedly · 1.25 h

No `sleep(2)` luck.

## 15.4 FCM platform note

Firebase documents that background notification messages can go through the system tray and that `onMessageReceived` has only a short execution window. Therefore Android processing of the signal must remain small/refetch-oriented; durable business work remains server-side.

## 15.5 Exit

Notification is a real Mobile integration but remains a pure signal/delivery concern.

---

# 16. Week 12 — Observability, Pickup-PIN trust hardening and Core Gate
**Planned: 13 h**  
**Mode: SHARED-CORE + MOBILE-EXTEND**

## 16.1 Objective

Make distributed behavior explainable while proving Pickup PIN and telemetry do not leak or bypass current-assignment authority.

## 16.2 Observability issue pack

### C-W12-01 Standardize OTel resource attributes · 0.5 h

```text
service.name
service.instance.id
deployment.environment
```

### C-W12-02 Ensure message creation context propagation · 1 h

Producer→consumer correlation.

OpenTelemetry messaging conventions recommend propagating message creation context because otherwise consumer traces cannot be directly correlated with producer traces.

### C-W12-03 Instrument Payment spans/metrics · 0.75 h

### C-W12-04 Instrument Notification spans/metrics · 0.75 h

### C-W12-05 Complete shared broker metrics · 0.75 h

```text
queue depth
redelivery
retry
DLQ
consumer latency
```

### C-W12-06 Build minimal Grafana/evidence dashboard · 1 h

Only useful panels.

No logo-driven stack duplication.

### C-W12-07 Export happy distributed trace · 0.5 h

### C-W12-08 Export failure/retry/compensation trace · 0.5 h

## 16.3 Pickup-PIN trust/security work

A owns challenge semantics.

C owns cross-cutting secrecy/abuse/telemetry review.

### C-W12-M01 Review PickupChallenge storage/security model · 0.75 h

Check:

- clear PIN not used as primary DB identity;
- protected verifier/representation;
- expiry;
- challenge ID.

### C-W12-M02 Add clear-PIN telemetry prohibition checks · 1 h

Search/test:

```text
backend structured log
trace attributes/baggage
FCM payload
analytics fixture
error body
```

### C-W12-M03 Add PIN attempt/rate-limiting support · 0.75 h

Course-scale bounded wrong attempts/rate policy.

Do not turn into full anti-fraud platform.

### C-W12-M04 Verify Rescue revokes old challenge end-to-end · 0.75 h

With A/B.

### C-W12-M05 Verify stale Driver cannot verify challenge · 0.75 h

### C-W12-M06 FCM PIN-secrecy test · 0.5 h

No clear PIN in notification.

### C-W12-M07 Android log/privacy review with D · 0.5 h

No PIN or unnecessary precise location in logcat evidence.

## 16.4 Shared security/core gate

### C-W12-09 JWT/role negative suite · 0.75 h

### C-W12-10 DB credential isolation rerun · 0.5 h

### C-W12-11 Git/config secret scan · 0.5 h

### C-W12-12 Core release review with A/B/D · 0.75 h

## 16.5 Exit

Core Gate requires:

```text
no clear PIN leak
no Critical/High C-owned defect
Payment idempotency green
ACK/confirm/dedup green
Outbox/Saga integration green
Notification failure independent
```

---

# 17. Week 13 — Experiment support + Mobile trust/closure resilience
**Planned: 11 h**  
**Mode: DS experiment support + Mobile resilience**

## 17.1 Objective

Give B clean broker/recovery data while finishing Mobile trust/closure evidence.

## 17.2 DS/performance support

### C-W13-01 Prepare consumer-count profiles · 1 h

```text
1
2
4
```

8 only if useful.

### C-W13-02 Freeze prefetch/topology per run · 0.5 h

Do not change multiple variables.

### C-W13-03 Export broker/consumer metrics · 1 h

```text
queue depth
processing rate
redelivery
retry
DLQ
consumer utilization if available
```

### C-W13-04 Support controlled outage/backlog run · 1 h

### C-W13-05 Validate no duplicate business effect after load · 0.75 h

### C-W13-06 Preserve raw metrics/run metadata · 0.5 h

B owns performance conclusion.

## 17.3 Mobile resilience

### C-W13-M01 Prove notification loss → canonical convergence · 1 h

Scenario:

```text
business commit
FCM forced failure
app resumes/manual refresh
GET resource
correct state displayed
```

### C-W13-M02 Payment capture failure/receipt state proof · 1 h

Trip remains COMPLETED.

Mobile receipt shows:

```text
payment pending/review
```

not rollback.

### C-W13-M03 PIN privacy evidence scan · 0.75 h

Final expected:

```text
0 clear PIN matches in generic logs/traces/FCM evidence
```

### C-W13-M04 Review Rider/Driver process-recovery signals · 0.75 h

No notification dependence.

### C-W13-M05 Mobile evidence export integration · 0.75 h

### C-W13-M06 Security regression · 0.75 h

### C-W13-07 A/B/D review · 0.75 h

## 17.4 Exit

`RHI-023/024/029` evidence complete.

---

# 18. Week 14 — RabbitMQ quorum/reconnect validation + Mobile hardening
**Planned: 8 h**  
**Mode: DS-ONLY/shared evidence + Mobile hardening**

## 18.1 Objective

Validate broker replication/reconnect honestly, without overclaiming system HA.

## 18.2 Issue pack

### C-W14-01 Boot 3-node RabbitMQ 4.3 HA profile · 1 h

Critical queues as quorum queues according to final topology.

RabbitMQ describes quorum queues as replicated queues designed for data safety/availability; publisher confirms are issued after a quorum has accepted the message, and consumers should use manual acknowledgements for safe processing.

### C-W14-02 Validate publisher behavior with one node killed · 1 h

Record:

- confirm behavior;
- leader/reconnect;
- publish result.

### C-W14-03 Validate consumer behavior during node loss · 0.75 h

### C-W14-04 Restore node and record recovery · 0.5 h

### C-W14-05 Run network/service interruption→reconnect→backlog drain · 1 h

### C-W14-06 Run final invariant auditor · 0.75 h

### C-W14-07 State claim boundary · 0.5 h

Allowed:

> Tested RabbitMQ quorum profile tolerates the demonstrated broker-node failure under recorded conditions.

Forbidden:

> The entire system is highly available.

PostgreSQL/Redis baseline remain explicit failure domains.

## 18.3 Mobile hardening

### C-W14-M01 Notification payload/privacy final review · 0.5 h

### C-W14-M02 Receipt/payment-state copy review with A/D · 0.5 h

### C-W14-M03 Fault/debug endpoint release-profile check · 0.5 h

No unsafe test fault activation.

### C-W14-M04 Optional P1 only if all gates green · 1 h

Choose at most one bounded improvement.

No new infra platform.

## 18.4 Exit

R07/R08-style evidence green and claims remain narrow.

---

# 19. Week 15 — Freeze, evidence consolidation and report contribution
**Planned: 10 h**

## 19.1 Objective

Stop architecture changes and turn C's work into report-ready evidence.

## 19.2 Issue pack

### C-W15-01 Freeze Rabbit/Payment/OTel config · 0.75 h

No package/framework upgrade except release blocker.

### C-W15-02 Clean-clone regression · 1 h

### C-W15-03 Re-run C-owned Payment suite · 0.75 h

### C-W15-04 Re-run broker/dedup/DLQ suite · 0.75 h

### C-W15-05 Export final happy trace · 0.5 h

### C-W15-06 Export final failure trace · 0.5 h

### C-W15-07 Export metrics/dashboard snapshots + raw config · 0.5 h

### C-W15-08 Write Payment/idempotency report section · 1 h

### C-W15-09 Write Rabbit reliability section · 1 h

Figure:

```text
producer → confirm
broker → consumer → ACK
```

### C-W15-10 Write commit-before-ACK timeline · 0.75 h

### C-W15-11 Write retry/DLQ section · 0.75 h

### C-W15-12 Write notification/FCM trust section · 0.75 h

### C-W15-13 Write Pickup-PIN privacy section · 0.5 h

### C-W15-14 Write observability/fault tooling section · 0.5 h

### C-W15-15 Limitations review · 0.5 h

Include:

```text
at-least-once
no global ordering
course broker scale
simulated payment
Rabbit-only HA profile
FCM not guaranteed durable business delivery
```

## 19.3 Report language

Good:

> “The consumer committed the local effect before ACK; after forced process termination RabbitMQ redelivered the same `messageId`, and the dedup record prevented a second business effect.”

Bad:

> “RabbitMQ guarantees exactly once.”

---

# 20. Week 16 — Final release, reliability demo and oral defense
**Planned: 10 h**

## 20.1 Objective

C can boot the environment, run one failure proof and defend delivery semantics without A/B taking over.

## 20.2 Issue pack

### C-W16-01 Clean-clone/bootstrap rehearsal · 1 h

### C-W16-02 Re-run commit-before-ACK proof on release commit · 1 h

### C-W16-03 Re-run Payment unknown/idempotency proof · 0.75 h

### C-W16-04 Re-run FCM failure independence proof · 0.75 h

### C-W16-05 Rehearse reliability demo 3x · 1.5 h

Recommended:

```text
normal delivery
→ consumer commits
→ faultpoint before ACK
→ kill
→ redelivery
→ dedup
→ exactly one logical effect
```

### C-W16-06 Rehearse Saga/Payment failure alternate demo · 1 h

```text
Payment final failure
→ Trip Saga compensates
→ exact Driver release
```

### C-W16-07 Oral defense drill · 1.5 h

### C-W16-08 Verify privacy/secret scan final · 0.5 h

### C-W16-09 Package fallback evidence · 0.75 h

### C-W16-10 Final tag/checksum/contribution table · 0.75 h

## 20.3 Questions C must answer

1. What is the difference between publisher confirm and consumer ACK?
2. Why are they orthogonal?
3. Why does at-least-once imply duplicate delivery?
4. Why does commit-before-ACK cause safe redelivery?
5. Why ACK-before-commit is dangerous?
6. What is `messageId`?
7. What is `operationKey`?
8. Why are they different?
9. What if publisher sends successfully but confirm is lost?
10. Why can Outbox republish safely?
11. Why state + Outbox row must be one local transaction?
12. Why not publish after commit directly?
13. What does Payment timeout mean?
14. Why not create a new Payment operation key?
15. How is `TIMEOUT_AFTER_EFFECT` reconciled?
16. Why does Payment capture failure not un-complete the Trip?
17. What is a poison message?
18. Why bounded retry?
19. Why can infinite requeue hurt healthy traffic?
20. What belongs in DLQ metadata?
21. When is redrive safe?
22. Why is FCM a signal?
23. What if FCM is lost?
24. Why does `onMessageReceived` not own workflow recovery?
25. Why is trace context not business identity?
26. How are producer/consumer traces correlated?
27. What does quorum queue validation prove?
28. What does it not prove?
29. Why must clear PIN stay out of logs/FCM/traces?
30. How does Rescue interact with challenge revocation?

## 20.4 Personal release condition

C is ready when C can:

```text
boot broker/services
→ show normal async path
→ force crash before ACK
→ prove redelivery/dedup
→ force Payment failure/unknown
→ show final state
→ show one trace/metric
→ explain privacy boundary
```

without source-code improvisation.

---

# 21. Cross-team review checklists

## 21.1 C ↔ A — Trip/Saga/Payment

- [ ] Trip owns lifecycle.
- [ ] Payment owns Payment result.
- [ ] same logical Payment effect uses same `operationKey`.
- [ ] Payment message duplicate cannot double-transition Trip.
- [ ] Saga intent persists before asynchronous dispatch.
- [ ] compensation uses exact reservation/operation identities.
- [ ] capture failure after completion is forward recovery.
- [ ] Outbox message ID stable.
- [ ] no clear PIN in Trip/Payment telemetry.

## 21.2 C ↔ B — Matching/Driver/MQ

- [ ] retry ownership explicit.
- [ ] broker retry does not generate a fresh reservation ID.
- [ ] Driver Outbox uses shared confirm semantics.
- [ ] Matching consumer uses manual ACK pattern.
- [ ] conflicts measured separately from 5xx.
- [ ] UNKNOWN reserve not “fixed” by broker redelivery alone.
- [ ] performance runs preserve broker config unless intentionally varied.
- [ ] redelivery/dedup counters available.

## 21.3 C ↔ D — Notification/PIN/Mobile

C provides:

```text
notification payload contract
FCM token registration behavior
Payment/receipt status
PIN secrecy rules
error/retry classifications
```

D provides:

```text
Android FCM/deeplink path
token refresh callback
logcat/device privacy behavior
process/background delivery behavior
```

Checklist:

- [ ] notification → resource refetch.
- [ ] FCM payload contains no authoritative mutable business state.
- [ ] clear PIN never enters FCM.
- [ ] process death does not require notification replay.
- [ ] Android callback does not run long server workflow.
- [ ] Payment pending/review is rendered honestly.
- [ ] stale notification routes to current canonical state.

---

# 22. C's test ownership map

## Primary

```text
Payment idempotency concurrency
Payment TIMEOUT_AFTER_EFFECT
Payment reconcile
Payment capture pending/review
REL-04 Outbox producer crash support with A
REL-05 confirm-loss/duplicate publish
REL-06 commit-before-ACK
REL-08 poison→DLQ
REL-09 notification failure
REL-14 broker node loss
REL-15 outage/backlog drain support
REL-16 post-completion capture failure
SEC-03 Pickup PIN secrecy
SEC-04 token/secret hygiene
SEC-05 fault/debug endpoint gating
```

## Shared

```text
Saga restart with A
Driver/Matching Outbox with B
Ride Rescue notification/recovery signal with A/B
PickupChallenge assignment binding with A/B
FCM client behavior with D
consumer scaling/performance with B
```

---

# 23. Definition of Done

## Payment operation

- [ ] stable `operationKey`;
- [ ] DB uniqueness/defense;
- [ ] same-key same-request behavior;
- [ ] conflicting same-key behavior;
- [ ] concurrent test;
- [ ] timeout/unknown path;
- [ ] reconcile path;
- [ ] one logical effect assertion.

## Producer/Outbox path

- [ ] business state + Outbox local atomicity where owned;
- [ ] stable `messageId`;
- [ ] publisher confirm;
- [ ] confirm loss/duplicate safe;
- [ ] relay restart safe;
- [ ] metric/evidence.

## Consumer

- [ ] manual ACK;
- [ ] local effect/dedup atomic;
- [ ] ACK after durable commit;
- [ ] duplicate safe;
- [ ] stale/domain-state safe;
- [ ] poison handling;
- [ ] crash-before-ACK test.

## Notification

- [ ] signal-only payload;
- [ ] resource ID;
- [ ] delivery failure cannot mutate business state;
- [ ] token lifecycle;
- [ ] duplicate send safe;
- [ ] FCM failure test;
- [ ] D refetch path reviewed.

## Pickup PIN trust work

- [ ] clear PIN absent from generic logs;
- [ ] absent from trace baggage;
- [ ] absent from FCM;
- [ ] bounded wrong attempts;
- [ ] challenge current-assignment review;
- [ ] Rescue old challenge invalidation test.

## Observability

- [ ] safe resource attributes;
- [ ] trace context propagated;
- [ ] business IDs separate from trace IDs;
- [ ] one happy trace;
- [ ] one failure trace;
- [ ] useful metrics;
- [ ] no sensitive leakage.

---

# 24. Common mistakes C must prevent

## Mistake 1 — “RabbitMQ makes it reliable”

Fix:

- define publish, consume, DB and retry failure windows explicitly.

## Mistake 2 — auto-ACK critical consumers

Fix:

- manual ACK after durable effect.

## Mistake 3 — mark Outbox sent before confirm

Fix:

- confirm first.

## Mistake 4 — new `messageId` on same-message relay retry

Fix:

- same logical message keeps ID.

## Mistake 5 — confuse `messageId` with `operationKey`

Fix:

- transport identity vs business-effect identity.

## Mistake 6 — broker retry + HTTP retry + Saga retry all active blindly

Fix:

- one retry owner per boundary.

## Mistake 7 — infinite `requeue=true`

Fix:

- bounded delayed retry + DLQ.

## Mistake 8 — DLQ as garbage can

Fix:

- observable failure metadata + explicit redrive policy.

## Mistake 9 — FCM payload contains `paymentSuccess=true`

Fix:

- resource signal → refetch.

## Mistake 10 — clear PIN in logs for debugging

Fix:

- mask/omit; use challengeId only.

## Mistake 11 — trace ID becomes recovery key

Fix:

- persisted business IDs/Saga/Outbox recover state.

## Mistake 12 — random Payment simulator failures

Fix:

- deterministic modes.

## Mistake 13 — Rabbit quorum test becomes “system HA” claim

Fix:

- narrow broker-profile claim.

## Mistake 14 — add Jaeger + Tempo + another tracing stack

Fix:

- one trace backend sufficient.

---

# 25. Blocker escalation

Escalate same day if:

- A changes Saga operation identity;
- B adds a second implicit retry layer;
- Outbox relay can mark sent without confirm;
- consumer code cannot commit dedup + business effect atomically;
- Payment timeout path requires a fresh operation identity;
- D needs authoritative state from FCM payload;
- clear PIN appears in generic telemetry;
- Mobile notification path becomes required for correctness.

Within 2 days if:

- critical broker test flaky;
- queue topology differs across developer/test environments;
- Rabbit integration cannot reproduce redelivery;
- DLQ/retry causes hot loop;
- trace correlation is inconsistent across message boundary;
- HA profile cannot be reproduced from versioned config.

Blocker template:

```text
Observed:
Expected contract:
Failure window:
Stable identity:
Authority:
RHI/RHL:
Minimal reproduction:
Final state:
Gate impact:
Decision needed:
Owner:
Deadline:
```

---

# 26. C's personal report/defense pack

By W16 C must have:

1. Payment FSM.
2. `operationKey` explanation.
3. concurrent same-key Payment proof.
4. timeout-after-effect proof.
5. publisher-confirm timeline.
6. consumer-ACK timeline.
7. commit-before-ACK proof.
8. duplicate-publish/lost-confirm proof.
9. Outbox sequence.
10. bounded retry/DLQ table.
11. poison-message proof.
12. Saga Payment failure trace.
13. capture-pending-after-completion proof.
14. Notification/FCM signal diagram.
15. FCM failure independence proof.
16. Pickup PIN secrecy scan.
17. happy distributed trace.
18. failure/retry trace.
19. broker metrics/dashboard.
20. Rabbit quorum node-loss evidence.
21. backlog-recovery evidence.
22. claim-boundary/limitations statement.

---

# 27. External authoritative learning references

These references are for implementation learning/validation. Project Docs 00–04 remain authoritative for project-specific semantics.

## RabbitMQ

### Consumer acknowledgements and publisher confirms

https://www.rabbitmq.com/docs/confirms

Learn:

- confirms cover publisher→broker;
- ACKs cover broker→consumer processing;
- they are orthogonal;
- connection/channel loss can trigger redelivery;
- clients must not infer successful publish from a socket write.

### Quorum queues

https://www.rabbitmq.com/docs/quorum-queues

Learn:

- quorum queues replicate using a consensus model;
- confirms are tied to safe quorum acceptance;
- manual consumer acknowledgements are recommended for data safety;
- poison-message/dead-letter/retry behavior still needs explicit application policy.

Do not infer:

> RabbitMQ quorum queues make PostgreSQL/Redis/full application highly available.

## Saga / compensation

### Azure Architecture Center — Saga

https://learn.microsoft.com/en-us/azure/architecture/patterns/saga

Learn:

- sequence of local transactions;
- compensating transactions;
- pivot/point of no return;
- forward recovery after pivot.

### Azure Architecture Center — Transactional Outbox example/pattern

https://learn.microsoft.com/en-us/azure/architecture/databases/guide/transactional-out-box-cosmos

The implementation technology differs, but the core mechanism is relevant:

```text
business state + outgoing event in one local atomic boundary
→ relay later
```

Use project PostgreSQL implementation, not Azure-specific components.

## Payment idempotency analogy

### Stripe API — Idempotent requests

https://docs.stripe.com/api/idempotent_requests

Use only as an industry analogy:

- stable idempotency key;
- safe retry after connection error;
- conflicting reuse should not silently become a different logical operation.

The project remains a simulated Payment Service, not a Stripe integration.

## Firebase Cloud Messaging

### Firebase — Receive messages in Android apps

https://firebase.google.com/docs/cloud-messaging/android/receive-messages

Learn:

- foreground/background delivery differs;
- `onMessageReceived` has a short execution window;
- notification signal is not a durable business workflow.

## OpenTelemetry

### Messaging semantic conventions

https://opentelemetry.io/docs/specs/semconv/messaging/messaging-spans/

Learn:

- producer/consumer messaging spans;
- message creation context propagation;
- transport trace correlation.

Do not put:

```text
Pickup PIN
token
precise location
payment secret
```

into generic trace baggage.

---

# 28. Week-start one-page checklist

Every Monday:

```text
[ ] Previous gate green?
[ ] Shared work vs Mobile delta identified?
[ ] <= 2 implementation issues active?
[ ] What business authority owns the result?
[ ] What is operationKey/messageId?
[ ] What can duplicate?
[ ] What can become UNKNOWN?
[ ] Who owns retry?
[ ] What is durable before ACK?
[ ] What happens if process dies here?
[ ] What evidence closes the issue?
```

During coding:

```text
[ ] no auto-ACK critical path
[ ] no best-effort required publish
[ ] state + outgoing intent atomic where required
[ ] same business identity on retry
[ ] stable message identity on republish
[ ] bounded retry
[ ] no sensitive telemetry
[ ] FCM signal only
[ ] no trace-as-recovery
```

Before closing:

```text
[ ] happy path
[ ] duplicate path
[ ] crash path
[ ] timeout/unknown path where relevant
[ ] poison/permanent failure where relevant
[ ] final DB/business assertion
[ ] reviewer rerun
[ ] evidence saved
[ ] actual hours logged
```

---

# 29. Member C north star

When unsure whether a Payment/messaging/notification change is correct, ask:

> **If the broker accepts a message but the publisher never sees the confirm, the consumer commits but dies before ACK, the same message is delivered twice, Payment performs an effect but its response disappears, the notification is never delivered and the process restarts, can the system still identify the same logical work, avoid a second business effect, recover from durable state and show the user the current canonical result without trusting logs or signals?**

If the answer is not demonstrably yes, C's work is not complete.
