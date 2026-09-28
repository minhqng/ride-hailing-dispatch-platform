# RIDE-HAILING MOBILE — MEMBER A EXECUTION PLAYBOOK
## Rider Journey · Trip Authority · Saga · Outbox · Ride Rescue · Pickup Challenge

> **Document:** `docs/05A-member-a-rider-trip-workflow.md`  
> **Type:** Individual Execution Playbook / 16-week chronological delivery guide  
> **Status:** **PROPOSED FREEZE v1.0 — REVIEW CANDIDATE**  
> **Baseline date:** 2026-09-26  
> **Member:** **A**  
> **Primary shared-core role:** Trip Service · Trip FSM · FareSnapshot · CreateRide idempotency · current assignment reference · Transactional Outbox · persisted Saga · cancellation/compensation  
> **Primary Mobile role:** Rider Booking · Rider Active Trip · Rider Recovery · Ride Rescue state · Pickup PIN display · Activity/Trip Detail integration  
> **Planning horizon:** 16 weeks  
> **Physical planning envelope:** **~175 focused hours total**  
> **Existing DS03-aligned core envelope:** ~145 h  
> **Incremental Mobile-specific envelope:** ~30 h  
> **Normative hierarchy:** `00 → 01 → 02 → 03 → 04 → 05A`  
> **Execution rule:** this playbook may refine sequencing, issue size, learning notes and handoff detail, but it MUST NOT redefine product semantics, invariants or architecture owned by Docs 00–04.

> **Core principle for Member A:**  
> **Trip is not “a row with a status.” Trip is the authority boundary for the logical ride lifecycle. Every command, event, retry, compensation and Mobile state transition must preserve that lifecycle under duplicate delivery, stale information, timeout, process death and restart.**

---

# 0. How to use this playbook

This file is intentionally operational.

At the beginning of each week A should be able to:

1. open the current week;
2. see the exact physical work already shared with DS03;
3. see the Mobile delta and avoid re-implementing the same mechanism twice;
4. copy the issue pack into GitHub;
5. understand the minimum theory needed before coding;
6. know the exact implementation order;
7. know which tests prove the work;
8. know which teammate must review it;
9. know what evidence must be saved;
10. know exactly when the week is GREEN/YELLOW/RED.

This file is **not** a second architecture document. If implementation reveals a semantic contradiction, stop and update the upstream owning document first.

---

# 1. Member A role contract

## 1.1 What A owns

| Area | A owns | A must not silently own |
|---|---|---|
| Trip domain | Trip aggregate, legal transitions, terminal-state monotonicity | Driver availability truth |
| Ride creation | CreateRide idempotency, Trip identity, Rider active-trip policy | Identity provider internals |
| Fare | FareSnapshot freeze and persistence | production surge pricing |
| Assignment reference | current Driver/reservation reference in Trip | deciding whether Driver is actually reservable |
| Cancellation | Trip-side cancel decision and cleanup intent | directly mutating Driver DB |
| Ride Rescue | Trip `RECOVERING` workflow, same-Trip/Fare semantics, old assignment supersession | replacement Driver authority |
| Pickup challenge | challenge lifecycle inside Trip, StartTrip guard | Android PIN entry UX implementation owned primarily by D |
| Saga | persisted workflow, compensation ordering, point of no return | global rollback/2PC |
| Outbox | Trip state + outgoing intent atomicity, relay semantics with C | RabbitMQ topology ownership |
| Rider Mobile vertical | booking/live/recovery/Rescue/PIN display/Activity mapping | Android platform/FGS infrastructure |
| Evidence | Trip/Rider correctness, Saga/Outbox/Rescue proof | primary Matching performance campaign |

## 1.2 A's most important invariants

A is primary or mandatory reviewer for:

```text
RHI-003  One Trip <= one active assignment
RHI-004  Terminal Trip never regresses
RHI-005  stale release cannot free newer reservation
RHI-006  same logical operation <= one logical effect
RHI-018  cancel-vs-reserve terminal + exact cleanup
RHI-020  process recreation converges by same Trip identity
RHI-022  StartTrip requires current assignment + payment + current verified pickup
RHI-023  COMPLETED remains terminal after capture failure
RHI-025  local transaction never commits partial invariant-breaking state
RHI-026  Ride Rescue preserves same tripId + FareSnapshot
RHI-027  no replacement before old assignment cleanup is conclusive
RHI-028  superseded Driver/round cannot advance Trip
RHI-029  PickupChallenge bound to current assignment and kept secret
RHI-030  wrong/expired/replayed/superseded challenge cannot StartTrip
RHI-031  one Rider <= one active Trip in P0
```

A also reviews:

```text
RHI-001 Driver exclusivity            with B
RHI-008 UNKNOWN reservation           with B
RHI-014 unresolved attempt blocks stage advance
Payment operation idempotency         with C
Outbox/ACK/confirm semantics           with C
```

## 1.3 A's liveness responsibilities

A must understand and help prove:

```text
RHL-002 cancelled Trip eventually cleans exact reservation
RHL-003 RECOVERING Rescue eventually rematches or terminates explicitly
RHL-004 Saga/Outbox work eventually progresses/compensates/requires review
RHL-005 Rider process recovery eventually converges to current Trip
```

---

# 2. Mental models A must master before implementation

## 2.1 Aggregate root: why Trip owns transitions

A Trip aggregate exists to keep a set of business facts valid **together**.

Examples that must be impossible:

```text
Trip = COMPLETED
but handler later sets MATCHING

Trip = READY_TO_START
but no current assignment exists

Ride Rescue increments matchingRound
while old reservation cleanup is still UNKNOWN
```

Microsoft's DDD guidance describes the aggregate root as the consistency guardian and the sole normal entry point for state-changing behavior inside the aggregate. That is exactly how Trip should be treated.

Practical consequence:

```text
BAD:
trip.State = TripState.Completed;

GOOD:
trip.Complete(currentDriverId, reservationId, completedAt);
```

The method validates invariants before state mutation.

## 2.2 Local transaction vs distributed workflow

Inside Trip Service:

```text
Trip row
Saga row
Outbox row
```

may be committed in one local PostgreSQL transaction.

But this is **not** atomic with:

```text
Driver Service
Payment Service
RabbitMQ delivery
Android device
```

Therefore:

```text
local atomicity
+
durable intent
+
idempotent remote effect
+
reconciliation/compensation
```

replaces “pretend there is one global transaction.”

## 2.3 Saga is not rollback

A Saga coordinates local transactions.

Before the physical point of no return:

```text
reserve Driver
authorize Payment
```

can have compensating business actions:

```text
ReleaseDriver
VoidAuthorization
CancelTrip
```

After the ride physically starts/completes:

```text
capture failure
```

does **not** rewind the ride.

The correct state may be:

```text
Trip = COMPLETED
Payment = CAPTURE_PENDING
```

This is a valid distributed state, not a contradiction.

## 2.4 UNKNOWN is a domain state

If A sends or waits on a side-effecting remote action and the response disappears:

```text
timeout
```

does not prove:

```text
remote effect did not happen
```

A must ask:

> Which stable identity lets us inspect/reconcile the existing effect?

Examples:

```text
reservationId
operationKey
messageId
tripId
```

Never “fix” timeout by inventing a new logical identity.

## 2.5 Transactional Outbox

Dangerous:

```text
BEGIN
  update Trip
COMMIT

publish event
```

If process dies after COMMIT before publish, the event is lost.

Outbox:

```text
BEGIN
  update Trip
  insert outbox message
COMMIT
```

Then a separate relay publishes.

Publisher confirms make “broker accepted publication” observable, but they do not prevent duplicate publication if confirmation/completion is lost. Consumers still need dedup/idempotency.

## 2.6 Rider Mobile state is a projection, not the Trip itself

Android ViewModel/UDF may expose:

```text
Matching
Assigned
Recovering
ReadyToStart
Completed
```

but those are **rendered interpretations of a canonical Trip snapshot**.

A must never implement:

```text
onNotification("COMPLETED")
    uiState = Completed
```

without canonical refetch.

Correct:

```text
signal(resourceId)
→ repository.fetchTrip(resourceId)
→ map TripSnapshot to RiderUiState
```

Android official architecture guidance recommends UDF: state flows down, user events flow up, ViewModel transforms application data into UI state. A's Rider vertical follows this rule.

---

# 3. A's working method

## 3.1 Weekly learning loop

For unfamiliar work:

```text
1. READ PROJECT CONTRACT
2. READ ONE PRIMARY EXTERNAL SOURCE
3. WRITE 5-LINE MECHANISM NOTE
4. BUILD SMALLEST REAL SPIKE
5. TURN SPIKE INTO TEST
6. SAVE EVIDENCE
7. REVIEW WITH B/C/D
```

The 5-line note:

```text
Problem:
Authority:
Invariant:
Failure window:
Proof:
```

Research timebox:

```text
normal topic: 45–90 min
hard distributed topic: <= 2 h before asking teammate/reviewer
```

Do not spend a day collecting tutorials.

## 3.2 WIP limit

Maximum:

```text
2 In Progress implementation issues
```

A third item may be:

```text
review
documentation
small unblock
```

but not a third large coding task.

## 3.3 Issue naming

Shared work retains the DS physical issue where possible.

Examples:

```text
A-W04-01 [SHARED-CORE] Implement Trip aggregate FSM
A-W09-01 [SHARED-CORE] Add Trip transactional Outbox
A-W11-M01 [MOBILE-EXTEND] Add Ride Rescue RECOVERING transition
A-W12-M01 [MOBILE-EXTEND] Implement PickupChallenge
A-W13-M01 [MOBILE-ONLY] Prove Rider process-death recovery
```

## 3.4 Every issue body

```text
Why:
Mode:
  SHARED-CORE | MOBILE-EXTEND | MOBILE-ONLY

Canonical docs:
Affected RHI/RHL/ARCH:
Authority:
Stable identity:
Preconditions:
Implementation steps:
Duplicate behavior:
Timeout/UNKNOWN behavior:
Failure behavior:
Tests:
Evidence:
Estimate:
Reviewer:
Blocked by:
Definition of Done:
```

## 3.5 Evidence folder

```text
evidence/member-a/
├─ w04-create-ride/
├─ w06-assignment/
├─ w07-cancel-fencing/
├─ w09-outbox/
├─ w10-saga/
├─ w11-rescue/
├─ w12-pickup-challenge/
├─ w13-rider-recovery/
└─ final/
```

Each high-value directory:

```text
README.md
run metadata
test output
DB/final-state assertions
trace/correlation IDs
screenshots only when UI matters
```

---

# 4. Capacity map

| Week | Planned physical hours | Main mode |
|---:|---:|---|
| W1 | 8 | SHARED-CORE |
| W2 | 9 | SHARED-CORE |
| W3 | 8 | SHARED-CORE + tiny Mobile |
| W4 | 12 | SHARED-CORE + Mobile integration |
| W5 | 12 | SHARED-CORE + Rider vertical |
| W6 | 10 | SHARED-CORE + M0 Rider state |
| W7 | 10 | SHARED-CORE + Rider assigned flow |
| W8 | 9 | SHARED-CORE + Progressive UI integration |
| W9 | 12 | SHARED-CORE |
| W10 | 14 | SHARED-CORE |
| W11 | 14 | SHARED-CORE + MOBILE-EXTEND Rescue |
| W12 | 13 | SHARED-CORE + MOBILE-EXTEND PIN |
| W13 | 11 | Mobile resilience + DS support |
| W14 | 9 | Validation/hardening |
| W15 | 12 | Release/report |
| W16 | 12 | Final/demo/defense |
| **Total** | **175 h** | ~145 shared/DS-aligned + ~30 Mobile-specific |

Hours are scope-control estimates, not productivity scores.

---

# 5. Week 1 — Understand Trip authority before coding
**Planned: 8 h**  
**Mode: SHARED-CORE**  
**Primary objective:** A can explain the Trip lifecycle and every authority boundary without opening code.

## 5.1 Required reading

Read project docs first:

```text
00:
product lifecycle
Rider flow
Ride Rescue purpose
Pickup PIN purpose

01:
Trip FSM
RHI-003/004/005/006/018/022/023/026..031
RHL-002/003/004/005

02:
Trip Service ownership
Saga/Outbox boundaries
Android signal/refetch rule

03:
Trip-related proof matrix
CON/REL/MOB scenarios

04:
A role
shared-core model
weekly dependency
```

External theory:

- DDD aggregate root;
- domain invariants;
- why complex business rules belong in the domain model rather than controllers.

## 5.2 Issue pack

### A-W01-01 `[SHARED-CORE]` Extract Trip authority map · 1.5 h

Produce:

```text
Command/Event
→ owning actor/service
→ precondition
→ Trip transition
→ external side effect
```

Minimum rows:

```text
CreateRide
StartMatching
DriverReserved
DriverAccepted
DriverRejected
CancelTrip
PaymentAuthorized
PaymentAuthorizationFailed
VerifyPickupPin
StartTrip
CompleteTrip
ReportUnableToPickup
MatchingFailed
```

**DoD**

- reviewed by B/C;
- no Driver/Payment authority accidentally assigned to Trip.

### A-W01-02 `[SHARED-CORE]` Build Trip transition matrix · 2 h

Rows:

```text
MATCHING
DRIVER_RESERVED
DRIVER_ACCEPTED
READY_TO_START
RECOVERING
IN_PROGRESS
COMPLETED
CANCELLED
MATCH_FAILED
```

Columns:

```text
ReserveResult
Accept
Reject
Cancel
PaymentAuthorized
PaymentFailed
Rescue
PickupVerified
Start
Complete
MatchingFailed
```

Every cell:

```text
ALLOW
IDEMPOTENT NO-OP/CANONICAL SUCCESS
REJECT/CONFLICT
```

Do not leave “depends” without a written condition.

### A-W01-03 `[SHARED-CORE]` Build identity lineage sheet · 1 h

Explain:

```text
tripId
matchingRound
reservationId
operationKey
pickupChallengeId
messageId
correlationId
```

For each:

- who creates it;
- lifetime;
- reused on retry?;
- what stale action it fences.

### A-W01-04 `[SHARED-CORE]` Build personal tracking/evidence view · 1 h

Create:

- Member A GitHub Project filtered view;
- owner/week/mode/invariant fields;
- evidence directory;
- WIP limit = 2.

### A-W01-05 `[SHARED-CORE]` Team authority walkthrough · 1.5 h

Ask B:

- Who proves reserve success?
- Why Redis cannot assign?
- Why ReleaseDriver requires reservationId?
- What happens after reserve timeout?

Ask C:

- Why Payment operationKey differs from messageId?
- Why ACK/confirm are different?
- Why capture failure does not undo Trip?

### A-W01-06 `[MOBILE preparation]` Rider screen-state draft · 1 h

Draft mapping:

```text
TripSnapshot → RiderUiState
```

No code required yet.

States:

```text
Booking
Creating
Matching(stage)
Assigned
Accepted
Recovering
ReadyToStart
InTrip
Completed
Cancelled
MatchFailed
Unknown/Refreshing
```

## 5.3 Week-1 theory checkpoint

A must answer:

1. Why is Trip an aggregate and not a CRUD table?
2. Why can Trip store `reservationId` but not decide Driver availability?
3. Why is `COMPLETED + CAPTURE_PENDING` legal?
4. Why can `RECOVERING` exist only before `IN_PROGRESS`?
5. Why is Android state not authority?

## 5.4 Exit

GREEN when:

- transition matrix reviewed;
- identity lineage reviewed;
- GitHub/evidence structure exists;
- no authority ambiguity remains.

YELLOW:

- one unresolved cross-service semantic.

RED:

- A/B/C disagree on who owns Driver assignment, Payment result or Trip transition.

---

# 6. Week 2 — Freeze contracts and failure semantics
**Planned: 9 h**  
**Mode: SHARED-CORE**

## 6.1 Objective

Turn the Trip model into contracts that backend and Android can integrate against without guessing.

## 6.2 Theory

Key principle:

> A contract must define **duplicate behavior and uncertainty behavior**, not only happy-path fields.

For every side-effecting command ask:

```text
What identifies the logical operation?
What happens if sent twice?
What happens if response is lost?
What current state/version/assignment must still match?
```

## 6.3 Issue pack

### A-W02-01 Freeze CreateRide command semantics · 1.5 h

Specify:

- authenticated Rider identity from token/session;
- pickup/dropoff;
- optional quote/FareSnapshot input policy;
- `Idempotency-Key`;
- one-active-Trip rule;
- duplicate same-key/same-payload behavior;
- same-key/conflicting-payload behavior;
- timeout recovery path.

### A-W02-02 Freeze Trip transition command/result vocabulary · 2 h

At minimum define conceptual contracts for:

```text
CancelRide
RecordDriverReserved
AcceptRide
RejectRide
MarkPaymentAuthorized
MarkPaymentAuthorizationFailed
VerifyPickupPin
StartRide
CompleteRide
ReportUnableToPickup
```

Exact URLs are executable contract later.

### A-W02-03 Freeze event identity/lineage fields · 1.5 h

For integration messages A consumes/produces:

```text
messageId
messageType
schemaVersion
correlationId
causationId?
aggregateId
aggregateVersion
occurredAt
payload
```

A does not own topology, but must define business lineage.

### A-W02-04 Freeze compensation inputs · 1 h

Every release intent must carry enough data to be exact:

```text
tripId
driverId
reservationId
```

Payment compensation:

```text
tripId
operationKey
```

### A-W02-05 Write timeout/unknown decision table · 1 h

Examples:

| Boundary | Timeout means | A's next action |
|---|---|---|
| CreateRide client→Trip | may have created | reconcile active Trip/idempotency key |
| Saga→Payment | operation may have happened | same operationKey / wait event/query |
| Rescue→Driver release | release may have happened | remain RECOVERING + same reservation reconcile |

### A-W02-06 Contract review with B/C/D · 1 h

B validates:

- reservation identities;
- matchingRound.

C validates:

- operationKey;
- message identity.

D validates:

- Android has enough canonical read data to render Rider states.

### A-W02-07 Small serialization/API spike · 1 h

Prove:

- DTO roundtrip;
- enum/state representation;
- error envelope mapping;
- no domain object directly serialized by accident if architecture avoids it.

## 6.4 Exit

GREEN:

- no endpoint/event consumer needs to guess duplicate behavior;
- Android stub can model TripSnapshot.

---

# 7. Week 3 — Create Trip service skeleton and real integration harness
**Planned: 8 h**  
**Mode: SHARED-CORE + ~1 h Mobile integration**

## 7.1 Objective

Create the real Trip persistence/test boundary before business complexity.

## 7.2 Theory

A unit test can prove domain logic.

It cannot prove:

- PostgreSQL uniqueness;
- migration;
- transaction;
- real serialization;
- API/auth middleware.

Use `WebApplicationFactory` for ASP.NET integration testing and real PostgreSQL container where DB behavior is part of the claim.

## 7.3 Issue pack

### A-W03-01 Create Trip Service solution/project shape · 1.5 h

Recommended internal shape:

```text
TripService/
├─ Api/
├─ Application/
├─ Domain/
├─ Infrastructure/
├─ Messaging/
└─ Observability/
```

Rules:

- Domain does not depend on RabbitMQ/EF-specific business logic;
- API does not own transition rules.

### A-W03-02 Create Trip DB ownership/migration · 1.5 h

Create minimal baseline tables only.

Do not prematurely add every future table.

Need:

- Trip table baseline;
- CreateRide idempotency record if separate;
- migration history;
- service DB role.

### A-W03-03 Add Testcontainers PostgreSQL fixture · 1 h

Verify:

```text
fresh container
→ migrate
→ insert/read Trip
→ dispose
```

### A-W03-04 Add `WebApplicationFactory` test host · 1 h

Test:

- health endpoint;
- API host boot;
- test config override;
- auth fixture capability.

### A-W03-05 Add pure domain test project · 1 h

Test harness supports table-driven state transitions.

### A-W03-06 Verify service isolation · 1 h

Trip credential must not require access to Driver/Payment DB.

### A-W03-M01 `[MOBILE]` Publish TripSnapshot test fixture · 1 h

Create a stable sample JSON/fixture for Android Rider development.

States:

- MATCHING;
- DRIVER_ACCEPTED;
- RECOVERING;
- READY_TO_START;
- COMPLETED.

This lets Rider UI progress before every backend feature is complete without inventing semantics.

## 7.4 Exit

Commands:

```text
dotnet test
fresh Trip DB migration
WebApplicationFactory smoke
```

must pass from clean checkout.

---

# 8. Week 4 — Implement Trip aggregate, FareSnapshot and CreateRide
**Planned: 12 h**  
**Mode: SHARED-CORE + Mobile Rider integration**

## 8.1 Objective

Deliver the first production-quality Trip authority.

## 8.2 Theory

### Invariant placement

Input validation:

```text
HTTP shape/format
```

belongs near API/application.

Business invariant:

```text
terminal Trip cannot become active
FareSnapshot cannot mutate after freeze
```

belongs in domain.

Persistence constraint:

```text
idempotency key unique
```

belongs in DB as defense against concurrency.

Correctness is layered.

## 8.3 Issue pack

### A-W04-01 Implement Trip aggregate root · 2.5 h

Private/internal state mutation only.

Methods should express intent:

```text
StartMatching()
RecordReservation(...)
RecordDriverAccepted(...)
ReturnToMatching(...)
MarkPaymentAuthorized(...)
EnterRecovery(...)
VerifyPickup(...)
Start(...)
Complete(...)
Cancel(...)
FailMatching(...)
```

Do not implement every method if dependent semantics are not yet ready; establish the legal structure.

### A-W04-02 Implement terminal monotonicity tests · 1 h

At least:

```text
Completed_CannotCancel
Completed_CannotStartAgain
Cancelled_CannotAcceptDriver
MatchFailed_CannotRecordReservation
```

### A-W04-03 Implement FareSnapshot · 1 h

Decide/freeze:

- amount;
- currency;
- distance/price parameters if needed;
- freeze point.

Test immutable after freeze.

### A-W04-04 Implement CreateRide idempotency persistence · 2 h

Need DB-level concurrency defense.

Cases:

```text
same key + same request
same key + concurrent requests
same key + conflicting request
```

### A-W04-05 Implement CreateRide API · 1.5 h

Flow:

```text
authenticate Rider
validate request
apply one-active-Trip policy
resolve idempotency
create Trip + FareSnapshot
commit
return canonical snapshot
```

### A-W04-06 Integration tests · 1 h

- valid create;
- duplicate create;
- invalid coordinates;
- wrong role;
- same Rider already active.

### A-W04-M01 `[MOBILE]` Rider booking repository integration · 1 h

Android side A owns/implements with D's platform conventions:

```text
CreateRideUseCase
TripRepository.createRide()
```

Stable idempotency key generated once for logical submit.

### A-W04-M02 `[MOBILE]` Rider Create/Unknown UI states · 1 h

States:

```text
Submitting
Created
CheckingExistingTrip
ValidationError
NetworkUnavailable
```

Do not show “create new” after ambiguous timeout.

## 8.4 Required tests

```text
FUN-02
RHI-006
RHI-031
```

## 8.5 Evidence

Save:

- same key → same `tripId`;
- concurrent duplicate count;
- Rider screenshot only as supplementary evidence.

---

# 9. Week 5 — Complete Trip business skeleton + Rider active-flow state
**Planned: 12 h**  
**Mode: SHARED-CORE + MOBILE-ONLY Rider vertical**

## 9.1 Objective

Trip has explicit legal methods through the base lifecycle before asynchronous workflow complexity.

## 9.2 Issue pack

### A-W05-01 Complete Trip legal transition methods · 2.5 h

Implement/test:

```text
StartMatching
RecordDriverReservation
RecordDriverAccepted
RecordDriverRejected
MarkPaymentAuthorized
StartTrip
CompleteTrip
CancelBeforeStart
MarkMatchingFailed
```

### A-W05-02 Assignment identity storage · 1.5 h

Trip current assignment fields:

```text
assignedDriverId
reservationId
matchingRound
```

Rules:

- same assignment replay safe;
- different assignment cannot overwrite current active assignment without legal release/recovery.

### A-W05-03 Stale matching-result guard · 1 h

Old `matchingRound` cannot mutate current Trip.

### A-W05-04 Driver accept/reject domain tests · 1 h

Cases:

- current assigned Driver;
- wrong Driver;
- duplicate current accept;
- stale old reservation;
- terminal Trip.

### A-W05-05 Cancel baseline tests · 1 h

Before full compensation implementation, Trip-side decision must already be correct.

### A-W05-M01 Rider active-trip `UiState` model · 1.5 h

Define pure mapping:

```text
TripSnapshot → RiderActiveTripUiState
```

Include:

```text
Matching
Assigned
Accepted
Recovering
ReadyToStart
InProgress
Terminal
Refreshing
```

### A-W05-M02 Rider Matching/Assigned screens first pass · 1.5 h

A codes business-facing Rider screen/state.

D reviews:

- Compose conventions;
- navigation;
- accessibility baseline.

### A-W05-M03 Recovery marker write after CreateRide · 1 h

Use D/platform DataStore abstraction.

Store:

```text
activeTripId
```

not business booleans.

### A-W05-06 Cross-service skeleton rehearsal · 1 h

With B/C:

```text
Create Trip
→ Matching candidate path
→ assignment evidence
→ Trip snapshot
```

## 9.3 Exit

Rider can create a real Trip and display server-derived active lifecycle.

---

# 10. Week 6 — Make Trip assignment race-safe and reach M0 base
**Planned: 10 h**  
**Mode: SHARED-CORE + Rider integration**

## 10.1 Objective

Align Trip assignment semantics with B's real Driver OCC/reservation implementation.

## 10.2 Theory

Two distinct invariants:

```text
Driver side:
one Driver <= one active reservation

Trip side:
one Trip <= one active assignment
```

Both must hold.

Driver OCC alone does not prove Trip never overwrites itself with stale result.

## 10.3 Issue pack

### A-W06-01 Review B's reserve/OCC contract · 1 h

Checklist:

- reserve authority;
- expected version/conditional update;
- same-reservation retry;
- UNKNOWN result;
- reconciliation;
- exact release.

### A-W06-02 Implement current-round reservation record · 1.5 h

Trip only accepts result when:

```text
state permits
round == current
assignment empty or same exact replay
```

### A-W06-03 Implement stale/different assignment rejection · 1 h

Test:

```text
R1 current
late R0 result
different reservation same Trip
```

### A-W06-04 Add Trip-side single-assignment tests · 1 h

Support `RHI-003`.

### A-W06-05 Review CON-01 final DB state · 1 h

B owns contention harness.

A verifies:

- winning Trip stores only legal assignment;
- losers do not store contradictory assignment.

### A-W06-M01 Rider assigned/live card integration · 1.5 h

Display only canonical:

- Driver safe fields;
- vehicle;
- state.

Never infer assignment from map.

### A-W06-M02 Rider terminal/activity transition baseline · 1 h

Complete basic transition mapping for M0.

### A-W06-M03 Base M0 two-device rehearsal · 2 h

Use D's Driver UI.

Path:

```text
Create
→ candidate/reserve
→ accept
→ readiness/start
→ complete
→ Trip detail
```

PIN can be feature-gated until W12, but no fake permanent local verification should enter final architecture.

## 10.4 Exit

`RHI-003` automated proof green.

---

# 11. Week 7 — Cancellation, fencing and stale-event safety
**Planned: 10 h**  
**Mode: SHARED-CORE + Rider cancel UX**

## 11.1 Objective

Make pre-start cancellation safe before full async workflow.

## 11.2 Theory

Cancellation has two separate facts:

```text
Trip can become terminal locally
```

and

```text
external reservations/payment may need eventual cleanup
```

Do not delay terminal Trip state merely because cleanup is remote unless product semantics explicitly require it.

But do persist enough exact identity to clean safely later.

## 11.3 Issue pack

### A-W07-01 Build cancel decision table · 1 h

For each state:

```text
MATCHING
DRIVER_RESERVED
DRIVER_ACCEPTED
READY_TO_START
RECOVERING
IN_PROGRESS
```

Record:

- cancel legal?;
- final Trip state;
- release needed?;
- payment void needed?;
- cleanup identity.

### A-W07-02 Implement Trip cancel transition · 1.5 h

Pre-start only according to P0 policy.

### A-W07-03 Persist compensation lineage · 1 h

Do not erase `reservationId` before cleanup intent can reference it.

### A-W07-04 Implement stale result after cancel guard · 1 h

Late `DriverReserved`:

- no Trip reactivation;
- becomes cleanup evidence.

### A-W07-05 Co-prove stale release fencing with B · 1.5 h

Scenario:

```text
reservation A
later reservation B
late Release(A)
```

Final:

```text
B survives
```

### A-W07-M01 Rider Cancel UI · 1 h

States:

```text
CancelConfirm
Cancelling
Cancelled
RecoveringCleanup? (if user-visible)
Conflict/AlreadyAdvanced
```

### A-W07-M02 Unknown cancel/refetch behavior · 1 h

If HTTP response disappears:

- refetch same Trip;
- do not create new ride.

### A-W07-06 Evidence package · 1 h

Save final Trip + Driver state together.

## 11.4 Exit

RHI-004/005 baseline green.

---

# 12. Week 8 — Async messaging + Rider Progressive Matching integration
**Planned: 9 h**  
**Mode: SHARED-CORE + Mobile integration**

## 12.1 Objective

Trip begins consuming async integration safely without inventing best-effort publication.

## 12.2 Theory

RabbitMQ has two orthogonal safety signals:

```text
publisher confirm:
publisher ↔ broker

consumer ACK:
consumer ↔ broker
```

For A's consumer:

```text
receive
→ local transaction
→ dedup/current-state check
→ mutate
→ commit
→ ACK
```

## 12.3 Issue pack

### A-W08-01 Add Trip consumer skeleton with manual ACK · 1.5 h

No ACK before durable effect.

### A-W08-02 Implement duplicate/current-state guard · 1 h

At this stage dedup may be completed with C's shared building block, but Trip handler must also be legal-state safe.

### A-W08-03 Add correlation/causation propagation · 0.75 h

Keep business IDs separate from trace context.

### A-W08-04 Add stale async result tests · 1 h

Old round/payment/reservation event becomes no-op/conflict/cleanup, not blind status set.

### A-W08-05 Review C broker contract · 0.75 h

A must be able to explain confirm vs ACK.

### A-W08-M01 Progressive Matching Rider state mapping · 1.5 h

Consume:

```text
matchingRound
stage S0/S1/S2
status
```

Render:

- searching nearby;
- expanding search;
- final expansion;
- recovering unknown state.

Do not expose raw score as required normal UX.

### A-W08-M02 Notification/refetch Rider contract review · 0.75 h

C/D implement platform path.

A validates Trip resource refetch semantics.

### A-W08-M03 M1 Rider rehearsal · 1.75 h

Force deterministic:

```text
S0 exhausted
S1 winner
```

Verify Rider sees progression while assignment remains canonical.

## 12.4 Exit

M1 Rider side green.

---

# 13. Week 9 — Transactional Outbox
**Planned: 12 h**  
**Mode: SHARED-CORE**  
**Protected week: no large Mobile feature**

## 13.1 Objective

Close DB-commit/publish dual-write failure window.

## 13.2 Issue pack

### A-W09-01 Design Outbox schema · 1 h

Fields minimum:

```text
message_id
aggregate_type
aggregate_id
aggregate_version
message_type
schema_version
payload
headers
occurred_at
status
attempt_count
next_attempt_at
published_at
last_error
```

### A-W09-02 Add same-transaction Outbox writer · 2 h

All required Trip integration intents written inside same DB transaction as Trip/Saga mutation.

### A-W09-03 Implement relay claim strategy · 1.5 h

If multiple relay instances:

- avoid two independent message identities;
- PostgreSQL `FOR UPDATE SKIP LOCKED` style claim is acceptable.

### A-W09-04 Integrate publisher confirms with C · 1.5 h

`PUBLISHED` only after required confirmation.

### A-W09-05 Faultpoint: commit before publish · 1 h

Testing only.

### A-W09-06 REL Outbox crash test · 1.5 h

```text
commit Trip + outbox
kill before publish
restart
pending row publishes
```

### A-W09-07 Lost confirm / duplicate publish test · 1 h

Same `messageId`.

Consumer effect remains one.

### A-W09-08 Outbox observability · 0.75 h

Track:

```text
pending count
oldest pending age
attempt count
publish failures
```

### A-W09-09 Peer rerun · 0.75 h

C must rerun without A driving keyboard.

### A-W09-10 Mobile compatibility smoke · 1 h

Verify Rider app still works through shared backend after message-path refactor.

No new Rider feature.

## 13.3 Failure traps

Do not:

```text
mark published before confirm
generate new messageId on relay retry
delete row on first transient error
best-effort publish from handler after COMMIT
```

## 13.4 Exit

`REL-04/05`-equivalent Outbox proofs green.

---

# 14. Week 10 — Persisted Saga + Payment compensation
**Planned: 14 h**  
**Mode: SHARED-CORE**  
**Protected week**

## 14.1 Objective

Make the ride workflow restartable and failure-aware.

## 14.2 Theory

Saga state is itself business recovery state.

If only in memory:

```text
service restart = workflow amnesia
```

Persistent Saga should answer:

```text
What step is pending?
What logical operation ID was used?
What compensation is required?
What happened before crash?
```

## 14.3 Issue pack

### A-W10-01 Design/persist Saga state · 2 h

Baseline:

```text
sagaId
tripId UNIQUE
currentStep
status
stepVersion
pendingOperationKey
deadlineAt
failureCode?
createdAt
updatedAt
```

### A-W10-02 Atomic Saga transition + next Outbox intent · 2 h

Pattern:

```text
BEGIN
validate saga version
mutate Trip/Saga
insert next command/event
COMMIT
```

### A-W10-03 Payment authorization request workflow · 1.5 h

```text
DriverAccepted
→ PAYMENT_AUTH_PENDING
→ Outbox AuthorizePayment(operationKey)
```

### A-W10-04 PaymentAuthorized handler · 1 h

Only legal current state/operation advances:

```text
READY_TO_START
```

### A-W10-05 PaymentAuthorizationFailed compensation · 1.5 h

```text
COMPENSATING
→ ReleaseDriver exact reservation
→ Void if needed
→ CANCELLED when conclusive
```

### A-W10-06 Point-of-no-return logic · 1 h

Test:

```text
Trip COMPLETED
capture fails
Trip remains COMPLETED
```

### A-W10-07 Saga restart test · 1.5 h

Kill while pending.

Restart.

Resume with same operation identities.

### A-W10-08 Cancel + late reserve cleanup branch · 1 h

Coordinate with B.

### A-W10-09 Integration with C Payment events · 1 h

Duplicate/stale event behavior.

### A-W10-10 Rider lifecycle compatibility smoke · 1.5 h

Rider sees:

```text
Accepted
→ payment pending if exposed
→ ReadyToStart
```

without local truth.

## 14.4 Exit gate `G1`

- persisted Saga;
- restart;
- compensation;
- Outbox;
- payment order.

No Ride Rescue implementation starts if these are RED.

---

# 15. Week 11 — Deterministic faults + Ride Rescue
**Planned: 14 h**  
**Mode: SHARED-CORE + MOBILE-EXTEND**

## 15.1 Objective

Add the signature Mobile workflow **without weakening the now-durable shared core**.

## 15.2 Rescue theory

Ride Rescue is not:

```text
driver failed
→ call matching again
```

It is:

```text
current assignment exists
→ old assignment becomes superseded
→ old exact reservation cleanup
→ cleanup outcome may be UNKNOWN
→ only when conclusive, newer matchingRound can open
→ replacement Driver becomes current
```

Three identities matter:

```text
tripId          remains same
matchingRound   increments
reservationId   old vs new
```

## 15.3 Shared fault work

### A-W11-01 Add TESTING-only Trip/Outbox/Saga faultpoints · 1.5 h

Allowed examples:

```text
Trip.AfterBusinessCommitBeforeResponse
Outbox.AfterPublishBeforeMark
Saga.AfterPersistBeforeDispatch
```

### A-W11-02 Automate A-owned fault assertions · 1.5 h

No fixed sleeps.

Use barriers/state polling.

## 15.4 Rescue issue pack

### A-W11-M01 Add `RECOVERING` transition · 1 h

Allowed from:

```text
DRIVER_ACCEPTED
READY_TO_START
```

Not from:

```text
IN_PROGRESS
terminal
```

### A-W11-M02 Add `rescueCount` + P0 limit · 0.5 h

P0 maximum one rescue cycle.

### A-W11-M03 Implement ReportUnableToPickup validation · 1 h

Validate:

- current assigned Driver actor;
- current reservation identity;
- legal pre-start state;
- rescue limit.

### A-W11-M04 Revoke current pickup context on rescue · 0.75 h

Even if PickupChallenge implementation finishes W12, design hook/state must exist now.

### A-W11-M05 Persist exact old cleanup intent · 1 h

Must preserve old:

```text
driverId
reservationId
matchingRound
```

### A-W11-M06 Handle UNKNOWN release outcome · 1 h

Remain:

```text
RECOVERING
```

Do not increment round.

### A-W11-M07 Open newer MatchingRound only after conclusive cleanup · 1 h

Then:

```text
matchingRound++
Trip = MATCHING
```

### A-W11-M08 Stale old assignment guard · 1 h

Old:

- Accept;
- Start;
- matching result

cannot advance current Trip.

### A-W11-M09 Rider Rescue UI state · 1 h

A implements Rider business UI:

```text
“Đang tìm tài xế thay thế”
same Trip
same fare
```

D reviews Compose/platform consistency.

### A-W11-M10 Rescue integration test · 1.25 h

```text
A current
→ report unavailable
→ RECOVERING
→ release
→ new round
→ B current
→ same tripId/fare
```

### A-W11-M11 Rescue UNKNOWN test · 1 h

Suppress Driver release response after effect.

Assert:

- no new round until reconciliation.

### A-W11-M12 Evidence package · 0.5 h

Save:

- old/new reservation IDs;
- matching round;
- fare hash/value;
- final Trip.

## 15.5 Exit

RHI-026/027/028 first proof green.

---

# 16. Week 12 — PickupChallenge + observability + Core Gate
**Planned: 13 h**  
**Mode: SHARED-CORE + MOBILE-EXTEND**

## 16.1 Objective

Turn pickup verification into a current-assignment correctness gate while closing A's core observability/security debt.

## 16.2 Pickup challenge theory

The clear PIN is not the business identity.

Identity is:

```text
pickupChallengeId
```

bound to:

```text
tripId
matchingRound
driverId
reservationId
```

Rescue invalidates the old assignment, therefore the old challenge must no longer be valid.

## 16.3 Issue pack

### A-W12-M01 Model PickupChallenge lifecycle · 1 h

States:

```text
ACTIVE
VERIFIED
REVOKED
EXPIRED
```

### A-W12-M02 Create challenge for current assignment · 1 h

Do not create detached from assignment.

### A-W12-M03 Implement verification handler · 1.5 h

Check:

- actor is current Driver;
- current reservation;
- challenge active;
- expiry;
- verifier/PIN;
- attempt policy.

### A-W12-M04 Duplicate current verification semantics · 0.5 h

Same already-verified current challenge may return canonical success.

### A-W12-M05 Wrong/expired/revoked/superseded tests · 1 h

None satisfies StartTrip.

### A-W12-M06 Bind StartTrip guard to current verification · 1 h

Server remains ultimate guard.

### A-W12-M07 Rider PIN display integration · 1 h

A owns Rider side:

- authenticated fetch/current snapshot;
- accessible PIN display;
- refresh on assignment change;
- old PIN cleared on Rescue.

### A-W12-M08 Privacy review with C · 0.75 h

Ensure clear PIN absent from:

- FCM;
- logs;
- traces;
- analytics;
- screenshots/evidence default.

## 16.4 Shared observability/core work

### A-W12-01 Trip/Saga/Outbox spans/logs · 1.25 h

Useful safe fields:

```text
tripId
tripState
sagaStep
matchingRound
reservationId masked if policy
messageId
operationKey
correlationId
```

### A-W12-02 Metrics · 0.75 h

At least:

```text
trip_created_total
trip_transition_rejected_total
trip_cancelled_total
saga_active_by_step
saga_compensation_total
outbox_pending_count
outbox_oldest_pending_age
rescue_started_total
rescue_completed_total
```

No PIN value.

### A-W12-03 Security/authorization regression · 1 h

Rider cannot mutate Driver actions.

Wrong Driver cannot verify/start.

### A-W12-04 Core evidence audit · 1.25 h

Verify A-owned RHI/RHL mapping.

## 16.5 Core Gate

GREEN only if:

- CreateRide;
- assignment;
- cancel;
- Outbox;
- Saga;
- Rescue;
- PickupChallenge;
- no S0/S1 A-owned defect.

---

# 17. Week 13 — Rider process recovery + resilience proof
**Planned: 11 h**  
**Mode: Mobile resilience + DS performance support**

## 17.1 Objective

Prove that A's Rider journey survives Android process death and that performance testing does not hide correctness.

## 17.2 Theory

Android ViewModel is not durable across system process death.

A's Rider vertical must recover by:

```text
persist activeTripId
→ app process dies
→ relaunch
→ restore session
→ refetch canonical Trip
→ derive correct screen
```

Never persist:

```text
driverAssigned=true
pickupVerified=true
completed=true
```

as authority.

## 17.3 Mobile issue pack

### A-W13-M01 Define Rider recovery routing table · 1 h

Canonical state → route:

```text
MATCHING        → Matching
DRIVER_ACCEPTED → Assigned/Live
RECOVERING      → Rescue
READY_TO_START  → Pickup
IN_PROGRESS     → Live Trip
COMPLETED       → Detail/Receipt
CANCELLED       → Detail/Home
MATCH_FAILED    → Result/Home
```

### A-W13-M02 Process-death case: MATCHING · 1 h

Kill process.

Relaunch.

Same `tripId`.

### A-W13-M03 Process-death case: RECOVERING · 1 h

This is signature.

Ensure old assignment UI does not revive.

### A-W13-M04 Process-death case: READY_TO_START · 1 h

Current PIN/challenge state refetched.

### A-W13-M05 Terminal marker clearing · 0.5 h

On canonical terminal snapshot clear safe recovery marker.

### A-W13-M06 Wrong-account recovery test · 0.5 h

A's stored Trip ID under another account cannot authorize resource.

### A-W13-M07 Notification-loss Rider recovery · 0.5 h

Manual/foreground refresh must converge.

## 17.4 Distributed/performance support

### A-W13-01 Add Trip correctness assertions to load paths · 1 h

Zero:

- duplicate logical Trip;
- terminal regression;
- conflicting assignment.

### A-W13-02 Support B's Matching/perf experiment · 1 h

Capture Trip-side:

- assignment completion;
- no illegal transition;
- stage/round relationship.

### A-W13-03 Backlog/recovery metric review · 1 h

Monitor:

- Saga age;
- Outbox age;
- final invariant audit.

### A-W13-04 Evidence/report notes · 1.5 h

Write measured result vs target distinction.

## 17.5 Exit

`RHI-020/RHL-005` Rider proof green.

---

# 18. Week 14 — Final reliability validation + Rider hardening
**Planned: 9 h**  
**Mode: DS validation support + Mobile hardening**

## 18.1 Objective

Do not add architecture. Prove the shared core survives final validation and polish Rider experience around current contracts.

## 18.2 Shared/DS support

### A-W14-01 Review RabbitMQ quorum failure from Trip producer view · 1 h

A does not own cluster operations.

A verifies:

```text
local Trip/outbox committed
broker node failure
publisher confirm semantics preserved
no false PUBLISHED state
```

### A-W14-02 Re-run Outbox during node loss · 1 h

### A-W14-03 Invariant audit after reconnect/backlog · 1 h

## 18.3 Mobile Rider hardening

### A-W14-M01 Rider API36 layout/accessibility review · 1 h

With D:

- edge-to-edge;
- matching screen controls;
- PIN display;
- Trip detail.

### A-W14-M02 Predictive-back behavior review · 0.75 h

Back navigation must not equal CancelTrip.

### A-W14-M03 Unknown/recovering copy audit · 0.75 h

Differentiate:

```text
failed
checking
recovering
cancelled
```

### A-W14-M04 TalkBack/semantics pass on Rider path · 1 h

### A-W14-M05 Rider regression · 1 h

Full:

```text
Create
Matching
Assigned
Rescue
PIN
InTrip
Complete
Activity
```

### A-W14-M06 Optional performance/profile support · 1.5 h

Only if Core Gate green.

A helps define Rider critical user journey for Macrobenchmark/Baseline Profile.

## 18.4 Exit

No new feature after this week.

---

# 19. Week 15 — Feature freeze, report and evidence
**Planned: 12 h**  
**Mode: packaging/report**

## 19.1 Objective

Convert implementation into reproducible academic material.

## 19.2 Issue pack

### A-W15-01 Feature freeze and dead-path cleanup · 1 h

Remove:

- obsolete experiment code;
- old state names;
- stale feature flags not used in final flow.

### A-W15-02 Full A regression from clean environment · 1.5 h

### A-W15-03 Curate evidence manifest · 1 h

Map:

```text
RHI → test → commit → evidence
```

### A-W15-04 Write Trip FSM report section · 1.5 h

Explain:

- authority;
- legal transitions;
- terminal monotonicity.

### A-W15-05 Write idempotency/assignment section · 1 h

### A-W15-06 Write Transactional Outbox section · 1.5 h

Include crash-window diagram.

### A-W15-07 Write Saga/compensation section · 1.5 h

Include pivot/point-of-no-return.

### A-W15-08 Write Ride Rescue section · 1 h

Show:

```text
same Trip/Fare
old cleanup
new round
replacement
stale old Driver guard
```

### A-W15-09 Write Rider recovery/PIN section · 1 h

### A-W15-10 Final diagram/code consistency check · 1 h

Never report old research architecture if code changed.

## 19.3 Report wording rules

Distinguish:

```text
DESIGNED
IMPLEMENTED
MEASURED
OBSERVED LIMITATION
FUTURE WORK
```

Do not write target latency as achieved measurement.

---

# 20. Week 16 — Release, demo and oral defense
**Planned: 12 h**  
**Mode: final delivery**

## 20.1 Objective

A can operate and explain the Trip/Rider slice without another member rescuing the explanation.

## 20.2 Issue pack

### A-W16-01 Re-run final evidence on release commit · 1.5 h

### A-W16-02 Rehearse main Rider flow 3x · 1.5 h

### A-W16-03 Rehearse Ride Rescue 3x · 1.5 h

### A-W16-04 Rehearse one distributed fault segment · 1.5 h

Recommended A segment:

```text
Payment authorization failure
→ persisted Saga
→ exact reservation compensation
→ final legal state
```

or:

```text
Outbox commit
→ kill before publish
→ restart
→ publish
```

### A-W16-05 Rehearse Rider process-death proof · 1 h

### A-W16-06 Oral defense drill with B/C/D · 2 h

### A-W16-07 Final artifact/contribution verification · 1 h

### A-W16-08 Backup/fallback evidence package · 1 h

### A-W16-09 Final tag/checksum/readme check · 1 h

## 20.3 A must answer from memory

1. Why is Trip the aggregate root?
2. Why can Trip not decide Driver availability?
3. What guarantees one Trip has one assignment?
4. What if `DriverReserved` arrives twice?
5. What if an old round result arrives?
6. What does `reservationId` fence?
7. Why is timeout UNKNOWN?
8. Why does Cancelled Trip sometimes still need cleanup?
9. Why is Outbox needed?
10. Why can Outbox publish duplicate messages?
11. Why ACK after local commit?
12. Why Saga is not rollback?
13. What is the physical point of no return?
14. Why can COMPLETED coexist with CAPTURE_PENDING?
15. What exactly makes Ride Rescue different from “match again”?
16. Why must replacement wait for old cleanup?
17. Why does Rescue keep the same FareSnapshot?
18. Why does the PickupChallenge rotate/revoke?
19. Why can old Driver not Start after Rescue?
20. What survives Android process death?
21. Why is notification not truth?
22. Which final-state assertion proves each flagship scenario?

## 20.4 Final personal release condition

A is ready when A can:

```text
clean setup
→ create ride
→ explain every Trip state
→ show Rescue
→ show PIN gate
→ force one failure
→ show final invariant
→ explain evidence
```

without opening source code for the explanation.

---

# 21. Cross-team review checklists

## 21.1 A ↔ B — Driver/Matching

Before merge involving assignment:

- [ ] Driver Service remains reserve authority.
- [ ] Redis remains read model.
- [ ] `reservationId` stable on retry/reconciliation.
- [ ] UNKNOWN blocks next candidate.
- [ ] release contains exact `tripId + reservationId`.
- [ ] same matching round cannot overwrite newer Trip state.
- [ ] Ride Rescue opens new round only after old cleanup.
- [ ] old Driver action after Rescue fails safely.

## 21.2 A ↔ C — Payment/MQ

- [ ] operationKey stable.
- [ ] timeout does not generate fresh operation.
- [ ] Payment state separate from Trip.
- [ ] Outbox state+intent atomic.
- [ ] publisher confirm handled.
- [ ] ACK after durable effect.
- [ ] duplicate event safe.
- [ ] capture failure after completion is forward recovery.
- [ ] PIN absent from telemetry/signals.

## 21.3 A ↔ D — Rider/Android

- [ ] UI maps canonical state, does not invent status.
- [ ] activeTripId only recovery marker.
- [ ] notification triggers refetch.
- [ ] back navigation is not cancellation.
- [ ] RECOVERING distinct from MATCHING.
- [ ] old PIN clears after assignment change.
- [ ] process death refetches.
- [ ] unknown outcome does not show duplicate-creation CTA.

---

# 22. A's test ownership map

## Primary

```text
FUN-02 Rider quote/CreateRide
FUN-11 Ride Rescue
REL-03 Cancel vs reserve
REL-04 Outbox crash
REL-05 duplicate publish
REL-07 Saga restart
REL-16 capture failure after completion
REL-17 Rescue cleanup UNKNOWN
REL-18 old Driver after Rescue
REL-19 Pickup PIN abuse cases
MOB Rider process death
SEC Rider authorization/recovery-marker checks
```

## Shared

```text
CON-01 with B
RHI-003 with B
Rabbit ACK/confirm proof with C
Payment idempotency with C
API36/accessibility Rider screens with D
```

---

# 23. Personal Definition of Done

## Ordinary Trip feature

Done only when:

- [ ] state owner clear;
- [ ] legal transition implemented in aggregate;
- [ ] illegal transition test exists;
- [ ] persistence migration/test green;
- [ ] duplicate behavior defined;
- [ ] Mobile snapshot mapping updated if externally visible;
- [ ] reviewer approved.

## Distributed Trip feature

Additionally:

- [ ] stable logical identity defined;
- [ ] UNKNOWN behavior defined;
- [ ] restart path considered;
- [ ] one deterministic failure test;
- [ ] final authority assertion;
- [ ] evidence captured;
- [ ] another teammate can rerun.

## Rider Mobile feature

Additionally:

- [ ] UiState derives from canonical snapshot;
- [ ] unknown/loading/error distinct;
- [ ] no local business authority;
- [ ] process-recovery behavior defined;
- [ ] semantics/accessibility baseline;
- [ ] one ViewModel/UI test.

## Ride Rescue

Done only when:

- [ ] same tripId;
- [ ] same FareSnapshot;
- [ ] old challenge revoked;
- [ ] exact reservation cleanup;
- [ ] UNKNOWN cleanup blocks replacement;
- [ ] newer matchingRound;
- [ ] stale old actions rejected;
- [ ] Rider RECOVERING UI;
- [ ] E2E proof.

## PickupChallenge

Done only when:

- [ ] assignment-bound;
- [ ] ACTIVE/VERIFIED/REVOKED/EXPIRED rules;
- [ ] wrong/replay/old challenge tests;
- [ ] StartTrip server guard;
- [ ] PIN secrecy scan;
- [ ] Rider display refresh after Rescue.

---

# 24. Common implementation mistakes A must actively prevent

## Mistake 1 — Handler owns domain state

Bad:

```text
if (...) trip.State = ...
```

Fix:

- aggregate method with invariant.

## Mistake 2 — Best-effort publish after commit

Fix:

- Outbox.

## Mistake 3 — New operation identity after timeout

Fix:

- reconcile same identity.

## Mistake 4 — Clear assignment before preserving cleanup lineage

Fix:

- preserve old reservation context until exact cleanup is durable.

## Mistake 5 — Rescue immediately calls Match

Fix:

- enter RECOVERING;
- cleanup/reconcile;
- only then new round.

## Mistake 6 — Old Driver action checked only by `driverId`

Fix:

- current assignment context/reservation/round.

## Mistake 7 — Client “Start enabled” treated as security

Fix:

- server StartTrip guard.

## Mistake 8 — Persist whole UI/business state locally

Fix:

- persist resource ID + refetch.

## Mistake 9 — Fixed sleeps in race/fault tests

Fix:

- barrier/faultpoint/state await.

## Mistake 10 — Trace used as recovery source

Fix:

- durable Saga/Outbox/DB state is source.

---

# 25. Blocker escalation

Escalate same day if:

- B changes reservation identity/UNKNOWN semantics;
- C changes Payment operation identity;
- message schema changes without contract update;
- Android needs data not present in canonical TripSnapshot;
- Rescue cleanup semantics are ambiguous;
- StartTrip guard cannot determine current assignment.

Escalate within 2 days if:

- integration test flake root cause unknown;
- one core issue exceeds estimate by >50%;
- A/B/C cannot reproduce each other's failure;
- Mobile Rider flow requires duplicate local workaround.

Blocker issue:

```text
Observed:
Expected contract:
Canonical doc:
Affected RHI/RHL:
Gate impact:
Smallest decision needed:
Options:
Owner:
Deadline:
```

---

# 26. Personal report/defense pack

By W16 A should have:

1. Trip FSM diagram.
2. Trip authority table.
3. CreateRide idempotency proof.
4. Single-assignment/stale-round proof.
5. Cancel-vs-reserve proof.
6. Outbox crash timeline.
7. Outbox duplicate publication proof.
8. Saga state diagram.
9. Payment failure compensation proof.
10. point-of-no-return example.
11. Ride Rescue sequence.
12. Rescue UNKNOWN proof.
13. old Driver stale-action proof.
14. PickupChallenge state diagram.
15. old/replay PIN proof.
16. Rider process-death proof.
17. one happy distributed trace.
18. one failure trace.
19. one final invariant-auditor result.
20. explicit limitations.

---

# 27. External authoritative learning references

These are **implementation learning references**. Docs 00–04 remain authoritative for project-specific semantics.

## DDD / Trip aggregate

- Microsoft Learn — Designing a microservice domain model  
  https://learn.microsoft.com/en-us/dotnet/architecture/microservices/microservice-ddd-cqrs-patterns/microservice-domain-model

- Microsoft Learn — Implementing a microservice domain model  
  https://learn.microsoft.com/en-us/dotnet/architecture/microservices/microservice-ddd-cqrs-patterns/net-core-microservice-domain-model

- Microsoft Learn — Domain model validations / invariants  
  https://learn.microsoft.com/en-us/dotnet/architecture/microservices/microservice-ddd-cqrs-patterns/domain-model-layer-validations

**Learn only:** aggregate root, transactional consistency boundary, invariant ownership, domain independence from infrastructure.  
**Do not add:** CQRS/event sourcing just because the chapter discusses them.

## ASP.NET testing

- Microsoft Learn — ASP.NET Core integration tests / `WebApplicationFactory`  
  https://learn.microsoft.com/en-us/aspnet/core/test/integration-tests?view=aspnetcore-10.0

Use for:

- real API host;
- test configuration;
- authentication/integration behavior.

## Saga / compensation

- Azure Architecture Center — Saga pattern  
  https://learn.microsoft.com/en-us/azure/architecture/patterns/saga

- Azure Architecture Center — Compensating Transaction  
  https://learn.microsoft.com/en-us/azure/architecture/patterns/compensating-transaction

Learn:

- local transaction;
- compensable step;
- pivot;
- retryable/forward recovery;
- compensation can itself fail and must be resumable.

## RabbitMQ

- RabbitMQ 4.3 — Consumer Acknowledgements and Publisher Confirms  
  https://www.rabbitmq.com/docs/confirms

A must understand:

```text
publisher confirms != consumer ACK
```

and why both are application-visible safety mechanisms.

## PostgreSQL

- PostgreSQL 18 — Unique Indexes  
  https://www.postgresql.org/docs/18/indexes-unique.html

- PostgreSQL 18 — Partial Indexes  
  https://www.postgresql.org/docs/18/indexes-partial.html

Read only if needed for Trip/active-state defense constraints.

## Android Rider state/recovery

- Android Developers — UI Layer / UDF  
  https://developer.android.com/topic/architecture/ui-layer

- Android Developers — Save UI states  
  https://developer.android.com/topic/libraries/architecture/saving-states

A's key takeaway:

- ViewModel is a state holder for UI/application interaction;
- system process death can remove in-memory state;
- persistent business truth remains server-side;
- local saved state/recovery identity is not authority.

---

# 28. Week-start one-page checklist

Every Monday:

```text
[ ] Previous gate green?
[ ] Carry-over identified?
[ ] Physical task SHARED or Mobile delta?
[ ] <= 2 implementation issues In Progress?
[ ] Canonical docs read?
[ ] Primary external source only if needed?
[ ] Authority named?
[ ] Stable identity named?
[ ] Failure window named?
[ ] Test/evidence named before code?
```

During implementation:

```text
[ ] Domain first for invariant?
[ ] Persistence constraint where concurrency matters?
[ ] Same identity on retry?
[ ] UNKNOWN handled?
[ ] No best-effort required publish?
[ ] No UI/local truth shortcut?
```

Before closing:

```text
[ ] success test
[ ] invalid-state test
[ ] duplicate test where relevant
[ ] failure/restart test where distributed
[ ] final DB/business assertion
[ ] reviewer rerun/review
[ ] evidence saved
[ ] actual hours recorded
```

---

# 29. Member A north star

When unsure whether a change is correct, ask:

> **If an old event arrives late, the HTTP response disappears, the service crashes after commit, the Driver assignment is replaced, or the Rider app process dies, can the system still identify the same logical Trip and reach exactly one legal current state without inventing a second ride or trusting stale local state?**

If the answer is not demonstrably yes, A's work is not complete.
