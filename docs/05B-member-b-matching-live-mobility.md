# RIDE-HAILING MOBILE — MEMBER B EXECUTION PLAYBOOK
## Driver Authority · Matching · Redis GEO · OCC · UNKNOWN Reconciliation · Progressive Allocation · Live Mobility · Performance

> **Document:** `docs/05B-member-b-matching-live-mobility.md`  
> **Type:** Individual Execution Playbook / 16-week chronological delivery guide  
> **Status:** **PROPOSED FREEZE v1.0 — REVIEW CANDIDATE**  
> **Baseline date:** 2026-09-26  
> **Member:** **B**  
> **Primary shared-core role:** Driver Service · Vehicle/Location · Driver FSM · reservation/OCC/fencing · Redis GEO projection · MatchingRound/Stage/Attempt · candidate selection · UNKNOWN reconciliation · concurrency/performance evidence  
> **Primary Mobile role:** Progressive Matching · Matching Search UX contract · matching diagnostics · live Driver/mobility data contract · stale/fresh location behavior · Mobile-facing matching/performance evidence  
> **Planning horizon:** 16 weeks  
> **Physical planning envelope:** **~178 focused hours total**  
> **Existing DS03-aligned core envelope:** ~148 h  
> **Incremental Mobile-specific envelope:** ~30 h  
> **Normative hierarchy:** `00 → 01 → 02 → 03 → 04 → 05B`  
> **Execution rule:** this file refines sequence, task size, learning notes, proof obligations and handoffs. It MUST NOT redefine product semantics, authority, invariant meaning or architecture owned by Docs 00–04.

> **Core principle for Member B:**  
> **Matching is allowed to be stale, approximate and eventually consistent during candidate discovery; Driver authority is not. B's job is to make candidate selection fast and explainable while proving that concurrency, stale Redis state, timeout, retry, delayed compensation and service restart cannot create an illegal Driver/Trip assignment.**

---

# 0. How to use this playbook

Each week B should be able to answer five things before coding:

1. **What is the canonical physical work already shared with DS03?**
2. **What exact Mobile delta, if any, must be added?**
3. **Which authority/invariant is at risk?**
4. **What real boundary must be tested?**
5. **What artifact proves completion?**

Every week therefore follows:

```text
objective
→ theory / mental model
→ issue pack
→ implementation order
→ failure cases
→ tests
→ evidence
→ cross-team review
→ exit criteria
```

This document is deliberately more granular than Docs 00–04 so the leader can track it directly and B can execute without inventing hidden subtasks.

---

# 1. Member B role contract

## 1.1 What B owns

| Area | B owns | B must not silently own |
|---|---|---|
| Driver domain | Driver/Vehicle, OFFLINE/AVAILABLE/RESERVED/ON_TRIP, version, reservation identity, current Trip binding | Trip lifecycle authority |
| Reservation | conditional/OCC reserve, idempotent same-attempt retry, exact guarded release | Matching-side assumption that Redis can reserve |
| Location | validation, freshness identity, latest accepted server input, location event contract | Android FGS/platform implementation |
| Redis projection | derived Driver state + GEO membership + freshness/version guard | authoritative Driver state |
| Matching | MatchingRound, Stage, Attempt, deterministic candidate selection/ranking, terminal result | Driver DB writes |
| UNKNOWN | timeout/reconcile same `reservationId` | “timeout means failed” |
| Concurrency | same-driver contention, GoOffline-vs-Reserve, stale release, duplicate matching execution | weakening final-state proof |
| Performance | workload design, Matching scale, contention curve, arrival-rate experiment, raw result analysis | claiming production scale |
| Mobile | Progressive Matching product semantics, live mobility/matching diagnostics contract | Android platform/navigation ownership |
| Review | Trip assignment with A; MQ/retry with C; Driver Android/location with D | owning other members' implementation |

## 1.2 B's most important invariants

Primary:

```text
RHI-001  One Driver <= one active reservation/trip
RHI-002  Only legal Driver availability transitions
RHI-003  One Trip <= one active assignment (shared defense with A)
RHI-005  exact fenced release; stale release cannot free newer reservation
RHI-007  candidate discovery never bypasses Driver authority
RHI-008  UNKNOWN attempt reconciles same reservation before next candidate
RHI-009  one MatchingRound cannot produce contradictory terminal outcomes
RHI-010  Trip accepts result only for current matchingRound
RHI-011  old Driver version cannot regress Redis projection
RHI-012  old location cannot become newest accepted candidate state
RHI-013  stage monotonic S0→S1→S2
RHI-014  stage advances only after all current attempts are conclusive
RHI-015  same snapshot/config => deterministic order
RHI-016  ranking cannot bypass eligibility
RHI-017  conclusively rejected candidate not retried with fresh identity in same round
RHI-018  cancel-vs-reserve eventual exact cleanup (shared with A)
RHI-027  Rescue replacement cannot start until old cleanup conclusive
RHI-028  old Driver/round cannot advance Trip after Rescue
```

B must also understand:

```text
RHI-020 process recovery
RHI-021 server-authoritative offer expiry
RHI-022 StartTrip current-assignment guard
RHI-029/RHI-030 PickupChallenge current-assignment binding
```

because D/A/C rely on B's current-assignment semantics.

## 1.3 B's liveness responsibilities

```text
RHL-001 MatchingAttempt eventually becomes conclusive or visible terminal/error
RHL-002 cancelled Trip reservation eventually cleans
RHL-003 Rescue eventually rematches or terminates
RHL-004 shared workflow does not disappear silently
RHL-006 notification/realtime outage does not prevent canonical convergence
```

---

# 2. Mental models B must master

## 2.1 Authority vs read model

Let:

```text
A(t) = Driver/PostgreSQL authoritative state
R(t) = Redis/Matching projection
```

The project explicitly allows:

```text
R(t) != A(t)
```

for some interval.

That mismatch is acceptable **only because**:

```text
candidate discovery
→ authoritative ReserveDriver
```

still protects the invariant.

Stale Redis may cause:

```text
extra conflict
extra latency
wasted candidate attempt
```

It must not cause:

```text
double assignment
```

This is the central argument B must be able to defend.

## 2.2 Why SELECT-then-UPDATE is dangerous

Naive:

```text
T1 SELECT status = AVAILABLE
T2 SELECT status = AVAILABLE

T1 UPDATE status = RESERVED
T2 UPDATE status = RESERVED
```

If both writes are unconditional, the system may lose one write or silently overwrite identity.

Correctness should be reduced to one guarded persistence decision:

```sql
UPDATE ...
WHERE driver_id = @id
  AND status = 'AVAILABLE'
  AND version = @expectedVersion;
```

Interpret:

```text
affected_rows = 1 → this operation won
affected_rows = 0 → state changed / conflict / stale version
```

PostgreSQL unique/partial unique constraints can provide additional database-level defense, but they do not replace domain/OCC semantics.

## 2.3 Fencing

A release command must identify the reservation it owns.

Bad:

```text
ReleaseDriver(driverId)
```

Good:

```text
ReleaseDriver(driverId, tripId, reservationId)
```

If Driver is now reserved under `reservationId = RB`, then delayed release for `RA` is rejected/no-op.

That is the stale-compensation protection B must prove.

## 2.4 UNKNOWN remote outcome

Matching sends:

```text
ReserveDriver(D7, T1, R1)
```

Then connection times out.

Possible realities:

```text
request never arrived
request arrived and rolled back
request committed but response was lost
response is merely late
```

Therefore:

```text
TIMEOUT != FAILED
TIMEOUT = UNKNOWN
```

Matching must retain:

```text
driverId D7
tripId T1
reservationId R1
attempt state UNKNOWN
```

and reconcile **R1** before trying D8.

## 2.5 MatchingRound as durable workflow state

A purely stateless matching handler is unsafe under process restart.

Matching should know:

```text
tripId
matchingRound
current stage
candidate snapshot
attempt identities
attempt outcomes
selected Driver if any
terminal result
```

A restart should resume the same logical work, not re-run “whatever Redis says now” and accidentally create a second reservation.

## 2.6 Eligibility before ranking

Ranking answers:

> Which eligible Driver should we try first?

It must never answer:

> Is an otherwise ineligible Driver legal?

Pipeline:

```text
discover
→ filter
→ rank
→ attempt
→ authority
```

Not:

```text
score every marker
→ highest score wins automatically
```

## 2.7 Performance experiment ≠ benchmark screenshot

A defensible experiment has:

```text
question
workload model
controlled variables
environment
dataset
run count
raw output
correctness assertions
measured result
limitations
```

For externally offered request rate, an open arrival-rate model is useful because iterations begin independently of response duration, reducing coordinated omission. k6 documents `constant-arrival-rate` for exactly this purpose. citeturn613572search0turn613572search1

---

# 3. B's working method

## 3.1 Learning loop

For every new mechanism:

```text
1. READ DOC 00–04 CONTRACT
2. READ ONE PRIMARY TECH SOURCE
3. WRITE FIVE-LINE MECHANISM NOTE
4. BUILD MINIMAL REAL-DEPENDENCY SPIKE
5. BREAK IT DELIBERATELY
6. TURN FAILURE INTO AUTOMATED TEST
7. SAVE RAW EVIDENCE
8. GET SECOND REVIEW
```

Five-line note:

```text
Problem:
Authority:
Algorithm:
Failure outcome:
Proof:
```

Research timebox:

```text
45–90 min normal topic
<= 2 h difficult concurrency/perf topic before design sync
```

Do not spend W1–W8 researching:

- H3 vs S2;
- Elasticsearch;
- ML/RL;
- PostGIS routing;
- Redlock alternatives;
- Kafka;
- commercial dispatch engines.

## 3.2 WIP

Maximum:

```text
2 engineering issues In Progress
```

One experiment issue may coexist with one coding issue.

## 3.3 Issue naming

Examples:

```text
B-W04-02 [SHARED-CORE] Implement atomic Redis projection guard
B-W06-03 [SHARED-CORE] Prove same-driver contention N=100
B-W08-M01 [MOBILE-EXTEND] Implement S0/S1/S2 stage policy
B-W11-M02 [MOBILE-EXTEND] Implement Rescue replacement-round guard
B-W13-M01 [MOBILE] Compare nearest-only vs Progressive Matching
```

## 3.4 Every issue body

```text
Why:
Mode:
Canonical docs:
Affected RHI/RHL/ARCH:
Authority:
Read model:
Stable identity:
Inputs:
Algorithm:
Concurrency behavior:
Timeout/UNKNOWN behavior:
Tests:
Metrics:
Evidence:
Estimate:
Reviewer:
Blocked by:
DoD:
```

## 3.5 Evidence folders

```text
evidence/member-b/
├─ w04-location-projection/
├─ w05-matching/
├─ w06-contention/
├─ w07-unknown-fencing/
├─ w08-progressive/
├─ w09-driver-outbox/
├─ w11-faults-rescue/
├─ w13-performance/
└─ final/
```

---

# 4. Capacity map

| Week | Planned physical hours | Main mode |
|---:|---:|---|
| W1 | 8 | SHARED-CORE |
| W2 | 9 | SHARED-CORE |
| W3 | 8 | SHARED-CORE |
| W4 | 11 | SHARED-CORE + Mobile integration |
| W5 | 12 | SHARED-CORE + Mobile matching |
| W6 | 14 | SHARED-CORE |
| W7 | 14 | SHARED-CORE |
| W8 | 11 | SHARED-CORE + MOBILE-EXTEND |
| W9 | 10 | SHARED-CORE |
| W10 | 10 | SHARED-CORE |
| W11 | 14 | SHARED-CORE + MOBILE-EXTEND |
| W12 | 11 | SHARED-CORE + Mobile diagnostics |
| W13 | 16 | Performance + Mobile experiment |
| W14 | 9 | DS validation + Mobile hardening |
| W15 | 10 | report/evidence |
| W16 | 11 | final/demo/defense |
| **Total** | **178 h** | ~148 h DS/shared + ~30 h Mobile-specific |

---

# 5. Week 1 — Master Driver authority and stale-read reasoning
**Planned: 8 h**  
**Mode: SHARED-CORE**

## 5.1 Objective

Before coding, B must be able to explain why Redis can be stale while the system remains correct.

## 5.2 Required reading

Project:

```text
00:
Progressive Matching
Driver/location flow
Ride Rescue
Mobile live-trip semantics

01:
Driver FSM
MatchingRound/Attempt
RHI-001/002/003/005/007..017/018/027/028

02:
Driver Service
Redis projection
Matching execution
HTTP resilience

03:
CON-01/02/05
REL-01/02/10/11/12/13/17/18
PERF-01..08

04:
B role
Shared Core execution
D handoff
```

External:

- PostgreSQL concurrency/locking/unique constraints;
- Redis GEOSEARCH;
- Redis Functions atomicity;
- .NET HTTP resilience concepts.

## 5.3 Issue pack

### B-W01-01 `[SHARED-CORE]` Build Driver authority matrix · 1.5 h

Rows:

```text
GoOnline
GoOffline
UpdateLocation
ReserveDriver
ReleaseDriver
MarkTripStarted
MarkTripCompleted
```

For each:

```text
legal source state
required identity
state mutation
version effect
event/outgoing intent
duplicate behavior
conflict behavior
```

### B-W01-02 Build stale-read matrix · 1.5 h

Scenarios:

```text
Redis AVAILABLE / DB OFFLINE
Redis AVAILABLE / DB RESERVED
Redis OFFLINE / DB AVAILABLE
fresh map point / old Driver state
new Driver state / stale location
```

For each answer:

```text
efficiency impact?
safety impact?
which authority resolves?
```

### B-W01-03 Build reservation identity sheet · 1 h

Explain:

```text
driverId
tripId
matchingRound
reservationId
expectedVersion
```

and which one is reused on retry.

### B-W01-04 Build B GitHub tracking view · 1 h

Fields:

- week;
- mode;
- RHI;
- test;
- experiment;
- estimate/actual;
- reviewer.

### B-W01-05 Team authority walkthrough · 1.5 h

Ask A:

- what makes assignment current?
- how does Trip reject stale round?

Ask C:

- which retries may happen outside Matching?
- how could retry multiplication occur?

Ask D:

- which Driver Android states need canonical backend fields?

### B-W01-M01 `[MOBILE preparation]` Matching/Search state draft · 1.5 h

Draft Android-visible states:

```text
Searching S0
Expanding S1
FinalExpansion S2
Unknown/Rechecking
DriverFound
NoDriver
RecoveringAssignment
```

No code required yet.

## 5.4 Theory checkpoint

B answers:

1. Why is Redis not source of truth?
2. What does a stale Redis candidate cost?
3. Why is `reservationId` needed if Trip has `tripId`?
4. Why cannot Matching write Driver DB directly?
5. Why is “nearest Driver” not the same as “assigned Driver”?

## 5.5 Exit

GREEN:

- authority/read-model matrix reviewed;
- no one treats map/Redis as assignment truth.

---

# 6. Week 2 — Freeze Driver/Matching contracts
**Planned: 9 h**  
**Mode: SHARED-CORE**

## 6.1 Objective

Define enough contract detail that A/D/C can integrate without guessing race behavior.

## 6.2 Issue pack

### B-W02-01 Freeze Driver command semantics · 1.5 h

Define:

```text
GoOnline
GoOffline
ReserveDriver
ReleaseDriver
MarkTripStarted
MarkTripCompleted
```

For each:

- actor/internal caller;
- current-state guard;
- exact identity;
- result type;
- idempotent replay behavior.

### B-W02-02 Freeze location contract · 1 h

Fields:

```text
messageId
driverId derived from auth
deviceSessionId
sequenceNo
capturedAt
lat
lon
accuracy?
```

Clarify longitude/latitude adapter ordering.

### B-W02-03 Freeze reservation result vocabulary · 1.5 h

Need explicit distinction:

```text
SUCCESS_CURRENT
ALREADY_OWNED_BY_SAME_RESERVATION
CONFLICT_NOT_AVAILABLE
CONFLICT_OTHER_RESERVATION
INVALID
UNKNOWN_AT_CALLER
```

UNKNOWN is not a Driver domain response; it is the caller's uncertainty.

### B-W02-04 Freeze reconciliation query/result · 1 h

At least distinguish:

```text
OWNED_BY_THIS_RESERVATION
NOT_COMMITTED/AVAILABLE
RESERVED_BY_OTHER
OFFLINE
ON_TRIP
NOT_FOUND
```

### B-W02-05 Freeze MatchingRound identity · 1 h

Fields:

```text
tripId
matchingRound
inputMessageId
status
currentStage
rankingConfigVersion
```

### B-W02-06 Freeze MatchingAttempt identity · 1 h

Fields:

```text
stage
ordinal
driverId
reservationId
state
last outcome
```

### B-W02-07 Freeze HTTP resilience responsibility · 1 h

Document:

- attempt timeout;
- total timeout;
- retry owner;
- no hedging for side-effecting reserve;
- circuit breaker semantics;
- reconciliation path.

Microsoft's current .NET resilience stack exposes retry, timeout, circuit breaker, rate/concurrency limiting and hedging; B must choose selectively rather than inherit defaults blindly. citeturn527655search2turn527655search5

### B-W02-08 Review with A/C/D · 1 h

A:

- matchingRound/assignment.

C:

- retry/message duplication.

D:

- Driver state/location/offer fields.

## 6.3 Exit

No downstream component needs a hidden assumption such as “timeout == failure.”

---

# 7. Week 3 — Create Driver/Matching skeleton and real-dependency harness
**Planned: 8 h**  
**Mode: SHARED-CORE**

## 7.1 Objective

Build service and test boundaries before business complexity.

## 7.2 Issue pack

### B-W03-01 Create DriverService project/database boundary · 1.5 h

Shape:

```text
Api
Application
Domain
Infrastructure
Messaging
Observability
```

### B-W03-02 Create MatchingService + matching DB boundary · 1.5 h

Matching gets:

- its own matching DB;
- Redis;
- Driver API client.

Matching gets **no Driver DB credentials**.

### B-W03-03 PostgreSQL integration fixture · 1 h

Real PostgreSQL container for:

- conditional update;
- unique/partial unique constraint.

### B-W03-04 Redis integration fixture · 1 h

Prove:

```text
GEOADD
GEOSEARCH
metadata read
cleanup
```

Redis documents `GEOSEARCH` for radius/box geospatial member lookup. citeturn613572search5

### B-W03-05 Deterministic seed utility · 1 h

Seed:

```text
D1 near
D2 medium
D3 far
fresh/stale toggles
status toggles
```

### B-W03-06 Health/config validation · 1 h

### B-W03-07 Verify CI/Compose with C · 0.5 h

### B-W03-M01 `[MOBILE]` Publish Driver/Matching fixture contracts · 0.5 h

D can develop Android against final-shaped fixtures without fake business semantics.

## 7.3 Exit

Fresh clone:

```text
Driver DB migrate
Matching DB migrate
Redis GEO smoke
Driver/Matching health green
```

---

# 8. Week 4 — Driver FSM, location ingestion and atomic Redis projection
**Planned: 11 h**  
**Mode: SHARED-CORE + Mobile integration**

## 8.1 Objective

Make Driver a real authority and location a safe derived projection.

## 8.2 Theory

Two separate sequences:

```text
Driver state version
```

and:

```text
location freshness/order
```

must not be conflated.

A new location sample cannot make:

```text
RESERVED → AVAILABLE
```

and a newer state event cannot manufacture a fresh coordinate.

## 8.3 Issue pack

### B-W04-01 Implement Driver aggregate/FSM · 2 h

States:

```text
OFFLINE
AVAILABLE
RESERVED
ON_TRIP
```

Tests:

- legal transitions;
- illegal transitions;
- version increments.

### B-W04-02 Implement GoOnline preconditions · 1 h

Need project-defined valid/fresh location rule.

Do not silently invent production policy.

### B-W04-03 Implement location validation · 1 h

Validate:

```text
lat [-90,90]
lon [-180,180]
finite
capturedAt policy
sequence/session identity
```

### B-W04-04 Implement location event identity/dedup · 0.75 h

Duplicate `messageId` safe.

### B-W04-05 Implement Redis projection metadata · 1 h

Fields:

```text
derivedStatus
aggregateVersion
capturedAt
deviceSessionId
sequenceNo
lastLocationMessageId
```

### B-W04-06 Implement atomic Redis Function · 1.5 h

One short atomic function:

```text
check version/freshness
→ update metadata
→ GEOADD or ZREM
```

No client-side sequence:

```text
HGET
HSET
GEOADD
```

that permits correctness-relevant half update.

### B-W04-07 Projection reorder tests · 1 h

State:

```text
v9 RESERVED
then v8 AVAILABLE
→ stays RESERVED
```

Location:

```text
seq20
then seq19
→ stays seq20
```

### B-W04-M01 `[MOBILE]` Driver state/location contract review with D · 1 h

D needs:

- online status;
- authoritative state;
- location accepted/rejected status;
- recovery guidance.

### B-W04-M02 `[MOBILE]` Live-map safe DTO/projection · 0.75 h

Only safe fields needed for Rider/Driver map.

No assignment authority from map.

## 8.4 Evidence

- Redis before/after;
- final Driver DB state;
- GEO membership.

## 8.5 Exit

`RHI-011/012` baseline green.

---

# 9. Week 5 — Deterministic candidate pipeline
**Planned: 12 h**  
**Mode: SHARED-CORE + Mobile Matching**

## 9.1 Objective

Produce deterministic candidate ordering from potentially stale Redis without crossing reservation boundary yet.

## 9.2 Issue pack

### B-W05-01 Implement GEO candidate query · 1.5 h

Inputs:

```text
pickup
stage radius/box
candidate count
```

### B-W05-02 Implement eligibility filter · 1.5 h

Filter before scoring:

```text
derivedStatus == AVAILABLE
fresh location
vehicle/capability compatible
not conclusively tried
within stage geometry
```

### B-W05-03 Implement deterministic ranking v1 · 1.5 h

Baseline:

```text
distance
optional ETA proxy
freshness penalty
bounded idle/fairness boost if already committed
```

Stable tie-break:

```text
driverId
```

### B-W05-04 Implement stage/candidate snapshot model · 1 h

Persist enough identity/config for replay/explanation.

### B-W05-05 Implement bounded attempt model · 1 h

No infinite candidates/round.

### B-W05-06 Ranking unit suite · 1.5 h

Cases:

- same input same order;
- stale near Driver excluded;
- RESERVED excluded;
- tie break stable;
- budget truncation;
- no candidate deterministic.

### B-W05-07 Add Matching metrics baseline · 0.75 h

```text
candidate count
stale excluded
query duration
rank duration
```

### B-W05-M01 `[MOBILE]` Matching summary API/domain model · 1 h

Expose safe:

```text
matchingRound
stage
status
candidateCount? optional
```

Do not expose sensitive/internal scores by default.

### B-W05-M02 `[MOBILE]` Pair with A on Rider Matching UX contract · 1 h

Copy states:

```text
S0 searching
S1 expanding
S2 final search
NoDriver
Unknown/Rechecking
```

### B-W05-M03 `[MOBILE]` Debug ranking explanation model · 0.75 h

Demo/debug only:

```text
driverId
rank
distance
freshness reason
score components if safe
```

## 9.3 Exit

`RHI-015/016` unit proof green.

---

# 10. Week 6 — Authoritative OCC reservation and same-driver contention
**Planned: 14 h**  
**Mode: SHARED-CORE**

## 10.1 Objective

Prove that many contenders can observe the same Driver but only one authoritative reservation commits.

## 10.2 Theory

PostgreSQL provides transaction/concurrency primitives, and unique indexes enforce uniqueness over one or multiple columns. B uses these as persistence defenses, not as substitutes for clear domain semantics. citeturn613572search8turn613572search9

## 10.3 Issue pack

### B-W06-01 Implement guarded ReserveDriver · 2.5 h

Semantics:

```text
Driver AVAILABLE
expected version/current guard
→ RESERVED
reservationId
reservedTripId
version++
```

### B-W06-02 Implement same-reservation idempotent retry · 1.5 h

If:

```text
same driverId + tripId + reservationId already current
```

return canonical success/current.

### B-W06-03 Implement conflicting reservation behavior · 1 h

Other token/trip:

```text
CONFLICT
```

Never overwrite.

### B-W06-04 Add DB defense constraint · 1 h

Where schema allows:

- unique reservation ID;
- active trip uniqueness across Driver rows via partial unique index or equivalent.

### B-W06-05 Build synchronized contention harness · 1.5 h

Use:

```text
Barrier / Task.WhenAll / controlled start
```

Not a sequential loop.

### B-W06-06 Run N=10 contention · 0.75 h

### B-W06-07 Run N=50 contention · 0.75 h

### B-W06-08 Run N=100 contention · 1 h

For each assert from DB:

```text
current reservation count = 1
one winning token
no duplicate active trip ownership
```

### B-W06-09 Repeatability pass · 1 h

At least several controlled runs.

### B-W06-10 A review of Trip-side result · 0.75 h

A verifies winning/losing Trip semantics.

### B-W06-11 Evidence pack · 0.75 h

Include raw final-state query, not only HTTP responses.

### B-W06-M01 `[MOBILE]` Real assignment fixture for two-device M0 · 0.5 h

Provide D/A deterministic D1 candidate.

## 10.4 Failure traps

Do not:

```text
SELECT then unconditional UPDATE
lock only in application memory
use Redis lock as final authority
count client 200 response as proof
```

## 10.5 Exit

`RHI-001/002/003` persistence-boundary proof green.

---

# 11. Week 7 — GoOffline race, stale release and UNKNOWN reconciliation
**Planned: 14 h**  
**Mode: SHARED-CORE**

## 11.1 Objective

Prove the subtle races that distinguish the system from CRUD microservices.

## 11.2 Issue pack

### B-W07-01 Implement synchronized GoOffline-vs-Reserve test · 2 h

Both begin from same AVAILABLE version.

Legal:

```text
Reserve wins → RESERVED; GoOffline conflicts
or
GoOffline wins → OFFLINE; Reserve conflicts
```

Forbidden:

```text
last writer silently overwrites
```

### B-W07-02 Implement guarded ReleaseDriver · 1.5 h

Guard:

```text
driverId
tripId
reservationId
status RESERVED
```

### B-W07-03 Prove stale release fencing · 2 h

Sequence:

```text
Trip A / RA
release A
Trip B / RB
late release RA
```

Final:

```text
RB still current
```

### B-W07-04 Persist MatchingAttempt before reserve · 1 h

State:

```text
IN_FLIGHT
reservationId
```

before network call.

### B-W07-05 Add `UNKNOWN` attempt state · 0.75 h

### B-W07-06 Implement reconciliation client/path · 1.5 h

Same `reservationId`.

### B-W07-07 Add faultpoint after Driver commit before response · 1 h

Testing-only.

### B-W07-08 Prove UNKNOWN blocks next candidate · 1.5 h

Assert:

```text
D1 committed
response lost
D2 not attempted
same R1 reconciled
```

### B-W07-09 Circuit-breaker/retry review · 0.75 h

Remember:

- circuit breaker protects resources;
- does not prove previous side effect absent;
- hedging is forbidden on Reserve.

### B-W07-10 A review · 0.5 h

A validates no second Trip assignment.

### B-W07-11 Evidence pack · 0.5 h

## 11.3 Exit

`RHI-005/008/014` flagship proof green.

---

# 12. Week 8 — Distributed Matching + Progressive S0/S1/S2 + Mobile Search UX
**Planned: 11 h**  
**Mode: SHARED-CORE + MOBILE-EXTEND**

## 12.1 Objective

Move Matching to durable distributed flow while implementing the Mobile signature progressive search policy.

## 12.2 Shared work

### B-W08-01 Consume RideRequested with shared envelope/manual ACK · 1 h

### B-W08-02 Deduplicate input by logical round/input identity · 0.75 h

### B-W08-03 Persist terminal `NO_DRIVER + MatchingFailed Outbox` atomically · 1 h

### B-W08-04 Verify `DriverReserved` producer remains Driver Service · 0.5 h

Matching must not publish Driver authoritative event.

### B-W08-05 Duplicate RideRequested replay test · 1 h

Must load existing MatchingRound, not recompute contradictory work.

## 12.3 Mobile Progressive extension

### B-W08-M01 Define S0/S1/S2 policy config · 1 h

Do not hard-code “magic” values in algorithm.

Config:

```text
radius/search geometry
candidate budget
freshness threshold
rankingConfigVersion
```

### B-W08-M02 Implement stage monotonic transition · 1 h

```text
S0 conclusive → S1
S1 conclusive → S2
S2 conclusive → NO_DRIVER
```

### B-W08-M03 Implement unresolved-attempt gate · 0.75 h

No stage advancement if:

```text
IN_FLIGHT
UNKNOWN
```

exists.

### B-W08-M04 Persist stage snapshot · 0.75 h

Same in-progress stage should not silently re-query into a different logical stage after restart.

### B-W08-M05 Stage determinism tests · 0.75 h

### B-W08-M06 Rider Matching diagnostics contract with A · 0.5 h

### B-W08-M07 Driver offer contract review with D · 0.5 h

## 12.4 Gate M1

Must show:

```text
S0
→ conclusive exhaustion
→ S1
→ Driver reserved
```

and:

```text
S0 UNKNOWN
→ S1 NOT opened
```

## 12.5 Exit

`RHI-009/013/014/015/017` green.

---

# 13. Week 9 — Driver/Matching Outbox integration
**Planned: 10 h**  
**Mode: SHARED-CORE**

## 13.1 Objective

Ensure authoritative Driver transitions and terminal Matching outcomes cannot diverge from required integration events.

## 13.2 Issue pack

### B-W09-01 Add Driver Outbox on authoritative state events · 1.5 h

Examples:

```text
DriverAvailable
DriverOffline
DriverReserved
DriverReservationReleased
DriverTripStarted
DriverTripCompleted
```

Do not emit meaningless event for every field.

### B-W09-02 Reuse A/C canonical Outbox infrastructure · 0.75 h

Do not fork an Outbox framework.

### B-W09-03 Prove Driver state + `DriverReserved` Outbox atomicity · 1.5 h

Crash after commit/before relay.

### B-W09-04 Add Matching Outbox for `MatchingFailed` · 1 h

### B-W09-05 Prove `NO_DRIVER + MatchingFailed Outbox` atomicity · 1 h

### B-W09-06 Replay stability test · 1 h

Duplicate output publication does not restart Matching.

### B-W09-07 Projection convergence after delayed Driver event · 1 h

Redis may remain stale temporarily but final authority stays correct.

### B-W09-08 C review confirm/relay conventions · 0.75 h

### B-W09-M01 Mobile regression smoke · 0.75 h

A/D's Rider/Driver UI still receives valid canonical state after event-path refactor.

### B-W09-09 Evidence pack · 0.75 h

## 13.3 Exit

Shared Outbox semantics reused, not duplicated.

---

# 14. Week 10 — Driver lifecycle closure and exact Saga compensation
**Planned: 10 h**  
**Mode: SHARED-CORE**

## 14.1 Objective

Complete Driver-side lifecycle and make A's Saga compensation exact/idempotent.

## 14.2 Issue pack

### B-W10-01 Implement Driver reject/release semantics · 1 h

Reject releases only current reservation.

### B-W10-02 Implement MarkTripStarted · 1.25 h

Require:

```text
current tripId
current reservationId
RESERVED
```

Then:

```text
ON_TRIP
```

### B-W10-03 Implement MarkTripCompleted · 1 h

Require current `activeTripId`.

### B-W10-04 Stale TripStarted test · 0.75 h

Old reservation cannot start.

### B-W10-05 Compensation release integration with A Saga · 1.25 h

Payment auth failure:

```text
ReleaseDriver(exact reservation)
```

### B-W10-06 Repeated compensation idempotency · 0.75 h

Driver outage may cause Saga retries; repeated exact release must be safe.

### B-W10-07 Driver service-down compensation recovery test · 1 h

### B-W10-M01 `[MOBILE]` Review D Start/Complete UI contract · 1 h

D must not let local state set Driver ON_TRIP.

### B-W10-M02 Live Driver location/trip projection review · 0.75 h

Ensure ON_TRIP tracking can continue without accidentally re-entering GEO candidate pool.

### B-W10-08 Evidence pack · 0.75 h

## 14.3 Exit

Driver side of full ride lifecycle green.

---

# 15. Week 11 — Deterministic fault harness + Ride Rescue support
**Planned: 14 h**  
**Mode: SHARED-CORE + MOBILE-EXTEND**

## 15.1 Objective

Eliminate timing luck from B's core race proofs and extend Matching/Driver for Ride Rescue replacement safely.

## 15.2 Shared deterministic fault work

### B-W11-01 Add TESTING-only faultpoints · 1.5 h

Examples:

```text
Driver.BeforeReserveCommit
Driver.AfterReserveCommitBeforeResponse
Driver.BeforeReleaseCommit
Driver.AfterReleaseCommitBeforeResponse
Matching.AfterCandidateReadBeforeReserve
Matching.AfterReserveTimeoutBeforeReconcile
```

### B-W11-02 Convert contention tests to deterministic barriers · 1 h

### B-W11-03 Convert stale-release test to deterministic sequence · 0.75 h

### B-W11-04 Convert UNKNOWN test to response suppression · 0.75 h

### B-W11-05 Redis reorder random/reverse fixed-seed suite · 1 h

## 15.3 Ride Rescue extension

### B-W11-M01 Review A's Rescue state contract · 0.5 h

Trip owns `RECOVERING`.

B owns Driver cleanup and replacement matching.

### B-W11-M02 Ensure old Release can be reconciled exactly · 1 h

If response lost after release:

- reconciliation must identify that `reservationId` no longer owns Driver;
- no new assignment yet until conclusive.

### B-W11-M03 Implement replacement round creation preconditions · 1 h

Matching accepts new round only after A/Trip workflow legally requests it.

### B-W11-M04 Ensure new round uses new attempt identities · 0.5 h

Same Trip, newer `matchingRound`.

### B-W11-M05 Block old matching round results · 0.75 h

### B-W11-M06 Prove old Driver action cannot become current again · 1 h

Shared with A.

### B-W11-M07 Rescue replacement integration test · 1.25 h

```text
Driver A current
→ exact release
→ round n+1
→ Driver B
```

### B-W11-M08 Rescue release UNKNOWN test · 1.25 h

Assert:

```text
no Driver B reserve before old cleanup conclusive
```

### B-W11-M09 Mobile matching/recovery diagnostics · 0.75 h

Expose safe:

```text
round
stage
recovering
```

for A/D UI/debug.

### B-W11-10 Repeatability pass · 1 h

At least multiple deterministic runs.

## 15.4 Exit

`RHI-027/028` B-owned proof green.

---

# 16. Week 12 — Observability, resilience tuning and Core Gate
**Planned: 11 h**  
**Mode: SHARED-CORE + Mobile diagnostics**

## 16.1 Objective

Make conflicts, stale candidates and unknown outcomes diagnosable without changing semantics.

## 16.2 Issue pack

### B-W12-01 Instrument Driver spans/logs · 1 h

Safe fields:

```text
driverId
tripId
reservationId
expectedVersion
resultingVersion
reserveResult
```

### B-W12-02 Instrument Matching spans/logs · 1 h

```text
tripId
matchingRound
stage
candidateRank
candidateDistance
candidateAge
reservationId
reserveResult
unknownOutcome
reconcileResult
```

### B-W12-03 Add metrics · 1 h

```text
reserve_success_total
reserve_conflict_total
reserve_unknown_total
reserve_reconcile_total
stale_release_rejected_total
matching_duration
matching_candidate_count
matching_attempt_total
matching_stale_candidate_total
matching_no_driver_total
redis_geo_query_duration
```

### B-W12-04 Tune Matching→Driver resilience pipeline · 1.5 h

Use measured behavior, not guesswork.

Review:

- attempt timeout;
- total timeout;
- circuit breaker;
- explicit retry predicate;
- no hedging.

Current .NET resilience packages support these strategies; B's job is to configure only those compatible with same-identity semantics. citeturn527655search0turn527655search2

### B-W12-05 Prove resilience config preserves `reservationId` · 0.75 h

### B-W12-06 Full B regression · 1.5 h

### B-W12-07 Core evidence audit · 1 h

### B-W12-M01 Mobile matching diagnostics polish · 0.75 h

Debug/demo view only:

- stage;
- candidate attempts;
- unknown/reconcile.

### B-W12-M02 Review PickupChallenge stale-assignment guard · 0.75 h

A/C own challenge; B verifies old Driver/reservation cannot satisfy current assignment.

### B-W12-08 Team Core Gate · 0.75 h

## 16.3 Core Gate checklist

```text
[ ] RHI-001
[ ] RHI-002
[ ] RHI-005
[ ] RHI-007
[ ] RHI-008
[ ] RHI-011/012
[ ] RHI-013/014/015
[ ] RHI-027/028
[ ] no direct Matching write to Driver DB
[ ] no Redis authority shortcut
[ ] no High/Critical B-owned defect
```

---

# 17. Week 13 — Performance campaign + Progressive Matching experiment
**Planned: 16 h**  
**Mode: DS performance + Mobile evaluation**

## 17.1 Objective

Produce defensible measured results while keeping correctness assertions active.

## 17.2 Experiment rule

Every experiment file starts with:

```text
Question:
Hypothesis:
Environment:
Dataset:
Independent variable:
Controlled variables:
Metrics:
Correctness assertions:
Run count:
Raw-output path:
Limitations:
```

## 17.3 E01 — Contention curve

### B-W13-01 Run contention levels · 2 h

```text
N = 1, 10, 25, 50, 100
```

Record:

- winners;
- conflicts;
- p50/p95;
- DB final state;
- zero invariant violations.

Conflict is expected control flow, not automatically “error.”

## 17.4 E02 — Controlled arrival-rate API

### B-W13-02 Prepare k6 open-model script · 1 h

Use `constant-arrival-rate` when question is fixed offered load.

k6 documents that open models start new iterations independently of response duration, whereas closed models couple throughput to iteration completion; this distinction matters when a slowing SUT would otherwise reduce offered load. citeturn613572search0turn613572search1

### B-W13-03 Run offered rates · 1.5 h

Suggested measured progression after warm-up:

```text
10
25
50
100 req/s
```

higher only if hardware remains meaningful.

Record:

```text
achieved rate
p50/p95/p99
error rate
dropped_iterations
CPU/memory
DB connections
correctness counters
```

### B-W13-04 Define post-baseline thresholds · 0.5 h

Do not invent SLO first.

k6 thresholds are pass/fail conditions over metrics and are useful after a baseline has established a defensible target. citeturn613572search2

## 17.5 E03 — Async consumer scaling

### B-W13-05 Coordinate C · 1 h

Compare:

```text
1
2
4 consumers
```

Measure:

- throughput;
- queue;
- redelivery;
- DB pressure;
- business duplicates = 0.

## 17.6 E04 — Backlog recovery

### B-W13-06 Coordinate outage/drain · 1 h

Record:

```text
arrival λ
outage T
backlog B
drain/service μ
time-to-recover
```

Approximation:

```text
B ≈ λT
T_drain ≈ B / (μ - λ), for μ > λ
```

Compare measured vs approximation; do not force agreement.

## 17.7 Mobile experiment — nearest-only vs Progressive

### B-W13-M01 Freeze deterministic datasets · 1 h

Driver sizes:

```text
50
100
300
500
```

same geography/status/freshness.

### B-W13-M02 Implement nearest-only baseline A · 0.75 h

Still obey:

- eligibility;
- Driver authority;
- correctness.

### B-W13-M03 Run Progressive policy B · 0.75 h

### B-W13-M04 Compare · 1 h

Metrics:

```text
assignment success
p50/p95 assignment time
attempts/Trip
stage distribution
final distance/ETA proxy
stale excluded
idle/fairness metric if present
```

No universal “winner” claim.

### B-W13-M05 Produce report-ready table/chart data · 1 h

Raw result retained.

## 17.8 Experiment hygiene tasks

### B-W13-07 Run 3–5 measured repeats for major claim · 1 h

### B-W13-08 Save commit/config/hardware metadata · 0.5 h

### B-W13-09 Run invariant auditor after load · 0.5 h

### B-W13-10 A/C interpretation review · 1 h

## 17.9 Exit

One reproducible evidence bundle, not screenshots alone.

---

# 18. Week 14 — RabbitMQ failure validation + Mobile matching hardening
**Planned: 9 h**  
**Mode: DS validation + Mobile hardening**

## 18.1 Objective

Keep Driver/Matching correct while C performs mandatory broker-replication validation; harden Mobile-facing Matching without adding new architecture.

## 18.2 Shared/DS work

### B-W14-01 Support 3-node quorum test · 1 h

Observe:

- Driver/Matching consumers;
- reconnect;
- redelivery;
- final state.

### B-W14-02 Re-run Matching/Driver invariant audit after node loss · 1 h

### B-W14-03 Backlog recovery interpretation · 1 h

### B-W14-04 Verify no broker failure caused fresh reservation identity · 0.75 h

## 18.3 Mobile hardening

### B-W14-M01 Review Rider Matching copy/diagnostics with A · 0.75 h

States must distinguish:

```text
searching
expanding
unknown/rechecking
recovering
no-driver
```

### B-W14-M02 Review live map semantics · 0.75 h

Marker is projection, assignment is canonical snapshot.

### B-W14-M03 Review D Driver online/location behavior · 0.75 h

Android should not show “available” solely from local FGS state.

### B-W14-M04 API36/adaptive Matching screen support · 0.5 h

B only validates data/state semantics; D owns platform layout.

### B-W14-M05 Mobile matching regression · 1 h

### B-W14-M06 Optional bounded P1 only if green · 1.5 h

Choose at most one:

- richer matching diagnostic;
- selective gRPC measurement;
- small live-mobility enhancement.

No ML/H3/Kafka.

## 18.4 Exit

No core feature addition after W14.

---

# 19. Week 15 — Freeze, report and evidence
**Planned: 10 h**

## 19.1 Objective

Turn Driver/Matching work into a reproducible academic result.

## 19.2 Issue pack

### B-W15-01 Feature freeze / remove dead experiment paths · 0.75 h

### B-W15-02 Clean-clone Driver/Matching regression · 1 h

### B-W15-03 Write Driver authority section · 1 h

Explain:

- FSM;
- OCC;
- persistence authority.

### B-W15-04 Write Redis derived-read-model section · 1 h

Explain:

```text
stale projection allowed
safety preserved by authority
```

### B-W15-05 Write reservation/fencing section · 1 h

Include stale-release timeline.

### B-W15-06 Write UNKNOWN reconciliation section · 1 h

### B-W15-07 Write Progressive Matching algorithm section · 1 h

Explicitly:

- deterministic;
- course-scale;
- not production SOTA dispatch.

### B-W15-08 Write performance methodology/results · 1.5 h

Separate:

```text
configured load
observed result
limitation
```

### B-W15-09 Threats-to-validity section · 0.75 h

Examples:

- course hardware;
- synthetic geo data;
- bounded Driver count;
- fixed stage config;
- no marketplace demand model.

### B-W15-10 Evidence manifest audit · 1 h

## 19.3 Reporting language

Use:

> “0 invariant violations observed across X controlled runs.”

Do not use:

> “The algorithm guarantees correctness for all production workloads”

unless the claim is actually formal and proven—which this project does not claim.

---

# 20. Week 16 — Final release and B's defense
**Planned: 11 h**

## 20.1 Objective

B independently demonstrates the strongest Driver/Matching correctness story.

## 20.2 Issue pack

### B-W16-01 Re-run CON-01 on release commit · 1 h

### B-W16-02 Re-run UNKNOWN scenario · 1 h

### B-W16-03 Re-run stale release · 0.75 h

### B-W16-04 Re-run Progressive deterministic fixture · 0.75 h

### B-W16-05 Rehearse live contention demo 3x · 1.5 h

### B-W16-06 Rehearse UNKNOWN demo 3x · 1.5 h

### B-W16-07 Rehearse Mobile Progressive Matching explanation · 1 h

### B-W16-08 Oral defense drill · 1.5 h

### B-W16-09 Verify performance evidence bundle · 0.75 h

### B-W16-10 Final contribution/checkpoint/tag verification · 0.5 h

### B-W16-11 Backup evidence package · 0.75 h

## 20.3 Recommended B live demo

```text
D1 = AVAILABLE
N contenders all target D1
barrier opens
→ one DB winner
→ N-1 conflicts
→ Driver final reservation count = 1
```

Then UNKNOWN:

```text
reserve commits
response suppressed
→ Matching UNKNOWN
→ next Driver not attempted
→ same reservation reconciled
→ one final assignment
```

## 20.4 Questions B must answer

1. Why is Redis not authoritative?
2. Why can Redis be stale safely?
3. What serializes Driver reservation?
4. Why SELECT-then-UPDATE can fail?
5. What does `affected_rows = 0` mean?
6. Why not Redlock for final assignment?
7. What is `reservationId`?
8. Why reuse it after timeout?
9. When can Matching try another Driver?
10. Why persist MatchingAttempt before network call?
11. Why persist stage snapshot?
12. Why is stage monotonic?
13. Why does UNKNOWN block stage advancement?
14. Why can stale location hurt efficiency but not safety?
15. Why tie-break deterministically?
16. What does Progressive Matching improve in this course?
17. Why not ML/RL?
18. What is conflict vs error?
19. Why use open arrival rate?
20. What are `dropped_iterations`?
21. Why use 3–5 runs?
22. What does E01 prove and not prove?
23. How does Ride Rescue interact with reservation fencing?
24. Why must old cleanup finish before replacement round?
25. Why can an old Driver not act after Rescue?

## 20.5 Personal release condition

B is ready when B can:

```text
seed Driver dataset
→ inspect Redis projection
→ run Matching
→ force contention
→ force timeout-after-commit
→ inspect DB final state
→ explain one performance result
```

without A/C taking control.

---

# 21. Cross-team interfaces

## 21.1 B ↔ A — Matching/Driver vs Trip

Before merge:

- [ ] Trip never treats candidate as assignment.
- [ ] Driver authority publishes Driver state event.
- [ ] Matching terminal result belongs to Matching.
- [ ] `(tripId, round)` identity agreed.
- [ ] Trip stores exact Driver + reservation.
- [ ] cancel carries exact reservation lineage.
- [ ] late old round ignored.
- [ ] UNKNOWN cannot create second active assignment.
- [ ] Rescue opens new round only after cleanup.
- [ ] stale old Driver action rejected.

## 21.2 B ↔ C — MQ/resilience/observability

- [ ] Matching consumer follows manual ACK convention.
- [ ] Driver Outbox uses shared relay.
- [ ] retry ownership explicit.
- [ ] broker retry does not multiply HTTP retry.
- [ ] permanent poison follows bounded policy.
- [ ] conflict/unknown metrics differ from 5xx.
- [ ] traces link consumer → reserve → Driver DB.

## 21.3 B ↔ D — Driver Android/location

B provides:

```text
Driver authoritative state
location accept/reject contract
offer/current assignment IDs
server expiry semantics
```

D provides:

```text
permission/FGS state
device session/sequence
platform lifecycle edge cases
```

Checklist:

- [ ] local FGS does not imply AVAILABLE.
- [ ] OFFLINE stops candidate eligibility.
- [ ] map marker does not imply assignment.
- [ ] stale offer action refetches.
- [ ] server owns expiry.
- [ ] process recovery queries canonical Driver/Trip.

---

# 22. B's test ownership map

## Primary

```text
CON-01 many Trips → one Driver
CON-02 GoOffline vs Reserve
CON-05 stale compensation
REL-01 reserve response loss
REL-02 Matching crash after remote reserve
REL-10 Redis state reorder
REL-11 Redis location reorder
REL-12 Redis unavailable
REL-13 Driver network isolation
REL-17 Rescue cleanup UNKNOWN (shared)
REL-18 old Driver after Rescue (shared)
PERF-01 Matching scale
PERF-02 Progressive vs nearest-only
PERF-03 contention curve
PERF-04 API baseline
PERF-05 location ingest
```

## Shared

```text
REL-03 cancel-vs-reserve with A
Outbox proof with A/C
consumer scaling/backlog with C
Driver FGS behavior with D
PickupChallenge stale assignment with A/C
```

---

# 23. Definition of Done

## Driver feature

- [ ] authority is Driver Service;
- [ ] legal-state guard;
- [ ] persistence-level concurrency defense;
- [ ] duplicate behavior;
- [ ] conflict behavior;
- [ ] exact identity;
- [ ] real PostgreSQL test;
- [ ] reviewer.

## Matching feature

- [ ] durable round/stage/attempt identity;
- [ ] deterministic input/output;
- [ ] eligibility before ranking;
- [ ] bounded attempts;
- [ ] authority call;
- [ ] UNKNOWN behavior;
- [ ] restart/replay behavior;
- [ ] evidence.

## Redis projection feature

- [ ] Redis remains derived;
- [ ] state version guard;
- [ ] location order/freshness guard;
- [ ] atomic metadata/GEO mutation;
- [ ] reverse-order test;
- [ ] Redis loss/staleness safety understood.

## Progressive Matching

- [ ] S0/S1/S2 config versioned;
- [ ] monotonic stage;
- [ ] unresolved blocks advancement;
- [ ] snapshot persisted;
- [ ] deterministic ranking;
- [ ] Mobile summary state exposed;
- [ ] M1 demo.

## Performance experiment

- [ ] question written first;
- [ ] environment fixed;
- [ ] workload model justified;
- [ ] dataset fixed;
- [ ] run count specified;
- [ ] raw output saved;
- [ ] correctness audit after run;
- [ ] limitations recorded;
- [ ] no target/measurement confusion.

---

# 24. Common mistakes B must prevent

## Mistake 1 — Redis as authority

Fix:

```text
Redis → candidates
Driver DB → reservation truth
```

## Mistake 2 — SELECT then UPDATE

Fix:

- conditional write/OCC.

## Mistake 3 — release by Driver ID only

Fix:

- exact reservation fencing.

## Mistake 4 — timeout → next Driver

Fix:

- UNKNOWN + same reservation reconcile.

## Mistake 5 — new `reservationId` on retry

Fix:

- same logical attempt = same identity.

## Mistake 6 — recompute in-progress stage after restart

Fix:

- persisted stage/attempt snapshot.

## Mistake 7 — ranking before eligibility

Fix:

- filter first.

## Mistake 8 — parallel reserve “for speed”

Fix:

- serial/conservative baseline until a proven need and safe algorithm exist.

## Mistake 9 — Redis state update and GEO update separately

Fix:

- short atomic function.

## Mistake 10 — fixed sleep race tests

Fix:

- barrier/faultpoint.

## Mistake 11 — load test without correctness assertion

Fix:

- invariant audit always.

## Mistake 12 — one performance run becomes a report claim

Fix:

- repeated measured runs + environment.

## Mistake 13 — conflict counted as generic server error

Fix:

- distinguish business contention outcome from 5xx/system failure.

## Mistake 14 — side-effect hedging

Fix:

- no hedging for reserve/release.

---

# 25. Blocker escalation

Same-day escalation if:

- A changes `matchingRound` semantics;
- Trip accepts Driver result without reservation identity;
- C adds retry layer that can duplicate Reserve attempts;
- D needs local Driver state that contradicts server authority;
- Rescue path cannot prove old cleanup conclusive;
- Redis function cannot atomically maintain eligibility metadata/GEO.

Within 2 days:

- concurrency test flaky;
- real DB behavior differs from unit model;
- unknown-outcome path has no conclusive reconciliation result;
- load generator saturates before useful SUT measurement;
- experiment interpretation disputed.

Blocker template:

```text
Observed:
Expected:
Authority:
RHI:
Minimal reproduction:
Final DB/Redis state:
Gate impact:
Options:
Decision owner:
Deadline:
```

---

# 26. B's personal report/defense pack

By W16 B must have:

1. Driver FSM diagram.
2. Driver authority vs Redis diagram.
3. ReserveDriver conditional-write pseudocode.
4. DB constraint explanation.
5. CON-01 raw result.
6. GoOffline-vs-Reserve result.
7. stale-release result.
8. UNKNOWN sequence diagram.
9. UNKNOWN final-state proof.
10. MatchingRound model.
11. MatchingAttempt state diagram.
12. S0/S1/S2 stage diagram.
13. deterministic ranking fixture.
14. Redis state reorder proof.
15. Redis location reorder proof.
16. Driver Outbox proof.
17. Rescue cleanup/replacement proof.
18. nearest-only vs Progressive result.
19. contention curve.
20. k6 workload methodology.
21. raw performance dataset links.
22. limitations/threats-to-validity note.

---

# 27. External authoritative learning references

These are learning/verification references. Project Docs 00–04 remain authoritative for project-specific semantics.

## PostgreSQL concurrency / uniqueness

- PostgreSQL 18 — SQL / Concurrency Control  
  https://www.postgresql.org/docs/18/sql.html

- PostgreSQL 18 — Unique Indexes  
  https://www.postgresql.org/docs/18/indexes-unique.html

Use to understand:

- transactional concurrency;
- explicit/database-level consistency tools;
- uniqueness as a persistence defense.

PostgreSQL documents that unique indexes reject duplicate indexed values and that unique constraints/primary keys create the corresponding unique index. citeturn613572search9

## Redis GEO / projection

- Redis — GEOSEARCH  
  https://redis.io/docs/latest/commands/geosearch/

- Redis — Functions  
  https://redis.io/docs/latest/develop/programmability/functions-intro/

Use for:

- radius/box candidate lookup;
- short atomic projection update logic.

Do not infer from Redis atomic execution that Redis should become the reservation authority.

## .NET HTTP resilience

- Microsoft Learn — Introduction to resilient app development  
  https://learn.microsoft.com/en-us/dotnet/core/resilience/

- Microsoft Learn — `HttpStandardResilienceOptions`  
  https://learn.microsoft.com/en-us/dotnet/api/microsoft.extensions.http.resilience.httpstandardresilienceoptions?view=net-10.0-pp

Current .NET resilience libraries expose retry, timeout, circuit breaker, rate/concurrency limiting and hedging strategies. B must explicitly constrain them so side-effecting Driver calls preserve one logical identity and do not hedge unsafe operations. citeturn527655search2turn527655search5

## k6 experiment methodology

- Grafana k6 — Open and closed models  
  https://grafana.com/docs/k6/latest/using-k6/scenarios/concepts/open-vs-closed/

- Grafana k6 — Constant arrival rate  
  https://grafana.com/docs/k6/latest/using-k6/scenarios/executors/constant-arrival-rate/

- Grafana k6 — Thresholds  
  https://grafana.com/docs/k6/latest/using-k6/thresholds/

- Grafana k6 — Executors  
  https://grafana.com/docs/k6/latest/using-k6/scenarios/executors/

Use for:

- choosing workload model intentionally;
- fixed offered load;
- pass/fail regression thresholds after baseline;
- avoiding misleading performance claims.

k6 describes arrival-rate executors as open-model executors whose iteration starts are independent of system response time. citeturn613572search0turn613572search1

---

# 28. Week-start one-page checklist

Every Monday:

```text
[ ] Previous gate green?
[ ] Shared physical task vs Mobile delta identified?
[ ] <= 2 implementation issues active?
[ ] Authority named?
[ ] Redis/DB ownership clear?
[ ] reservationId stable?
[ ] MatchingRound/stage identity clear?
[ ] What happens on timeout?
[ ] What happens after restart?
[ ] Which real dependency proves it?
[ ] What evidence file will close issue?
```

While coding:

```text
[ ] filter before rank
[ ] conditional DB mutation
[ ] no Redis authority shortcut
[ ] exact release fencing
[ ] same identity on retry
[ ] persist attempt before remote side effect
[ ] UNKNOWN blocks alternate candidate
[ ] no side-effect hedging
[ ] no fixed sleep test
```

Before closing:

```text
[ ] happy-path test
[ ] conflict test
[ ] duplicate test
[ ] stale test
[ ] timeout/restart test if distributed
[ ] final DB/Redis assertion
[ ] reviewer
[ ] raw evidence
[ ] actual hours
```

---

# 29. Member B north star

When unsure whether Matching/Driver code is correct, ask:

> **If every client and Redis reader saw the same Driver as AVAILABLE, 100 requests raced, one response vanished after commit, an old release arrived late, Redis replayed stale state and the Matching process restarted, could the system still finish with at most one legal current reservation and explain exactly why?**

If the answer is not demonstrably yes, B's work is not done.
