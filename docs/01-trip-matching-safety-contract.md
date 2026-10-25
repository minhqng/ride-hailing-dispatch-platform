# RIDE-HAILING MOBILE — TRIP & MATCHING SAFETY CONTRACT

> **Document:** `docs/01-trip-matching-safety-contract.md`  
> **Type:** Domain + Correctness + API/Data Safety Contract / Internal RFC  
> **Status:** **PROPOSED FREEZE v1.1 — REVIEW CANDIDATE**  
> **Baseline date:** 2026-09-26  
> **Parent:** `00-product-scope-flows.md`  
> **Downstream:** `02-architecture-engineering.md`, `03-verification-demo.md`, `04-team-execution-plan.md`  
> **Source of truth for:** domain identities, authority boundaries, Driver/Trip/Matching/Payment/PickupChallenge state semantics, invariants `RHI-*`, liveness obligations `RHL-*`, progressive-stage safety, Ride Rescue correctness, Pickup PIN correctness, idempotency, stale/duplicate/out-of-order handling, cancellation, reconciliation and retry/error semantics  
> **Not source of truth for:** Gradle/library versions, Compose layout, exact endpoint path/DTO, exact SQL/DDL, exact RabbitMQ topology/routing key, exact Redis key format, exact ranking coefficient, CI command or test implementation  
> **Change policy:** changing a stable identity, authority owner, terminal state, reservation/fencing rule, stage transition, Ride Rescue rule, pickup verification rule, point-of-no-return or any `RHI-*`/`RHL-*` requires a reviewed Decision Log update before or together with implementation.

> **Normative language.** `MUST/BẮT BUỘC`, `MUST NOT/KHÔNG ĐƯỢC`, `SHOULD/NÊN`, `MAY/CÓ THỂ` are internal engineering requirements.

> **Standalone specification rule.** This file specifies the correctness contract of the Mobile system itself. It does not encode whether an implementation artifact was reused, adapted or created in another course/repository. Execution provenance belongs to Doc 04.

> **Primary safety thesis.** The system does **not** assume exactly-once network delivery, globally ordered events, fresh caches, immortal processes or atomic cross-service calls. Correctness is obtained from  
> **explicit authority + stable logical identity + local atomicity + guarded transitions + idempotency + fencing + durable workflow progress + reconciliation + authoritative refetch + eventual cleanup.**

---

# 0. Contract model

## 0.1 What “correct” means

A happy-path ride is necessary but insufficient.

The implementation is correct only if the same domain properties still hold when:

- two or more commands race;
- multiple Riders compete for the same Driver;
- Driver goes offline while Matching attempts reservation;
- a network timeout hides the remote result;
- a message is delivered twice;
- events arrive out of order;
- an old location sample arrives after a new sample;
- a service commits and crashes before acknowledgement/publication bookkeeping;
- Rider cancels while reservation is in flight;
- an accepted Driver becomes unavailable before pickup;
- an old Driver acts after Ride Rescue;
- a Pickup PIN is wrong, expired, replayed or superseded;
- Android process memory disappears;
- a notification/realtime signal is delayed or lost.

The correctness target is **one legal convergent business state**, not one perfect synchronous timeline.

## 0.2 Safety versus liveness

This contract distinguishes:

**Safety — “bad state never becomes valid.”**

Examples:

- one Driver is not actively reserved for two Trips;
- one Trip does not hold two active assignments;
- an old release cannot free a newer reservation;
- stale event cannot reopen a terminal Trip.

**Liveness — “pending work eventually reaches a visible conclusion if required dependencies recover.”**

Examples:

- an UNKNOWN reservation is eventually reconciled;
- a cancelled Trip eventually cleans its exact reservation;
- a persisted Saga/outbox step eventually progresses, compensates or becomes observable review/failure;
- a process-recreated Android client eventually converges to current authoritative Trip state.

Safety must not be traded away to improve liveness.

## 0.3 Authority rule

For any transition:

> **The service that owns the invariant is the final authority for that transition.**

A caller may request; a signal may suggest; a read model may help discover; only the owner can commit the authoritative state.

## 0.4 Local atomicity rule

A correctness-critical local mutation must either:

- commit all local fields/guards/effects required by that service's invariant, or
- commit none of them.

Cross-service business state is **not** one ACID transaction.

## 0.5 Remote-call rule

A remote request and a local transaction are never assumed to be atomic.

If a caller loses the response to a side-effecting request, the caller MUST NOT infer that the remote side effect failed.

```text
timeout / connection loss
        ≠
proof of remote failure
```

The state is **UNKNOWN** until the existing logical operation is reconciled.

## 0.6 Messaging rule

Asynchronous transport is treated as at-least-once in practice:

- duplicate publication/delivery is expected;
- acknowledgement can be lost;
- processing order can differ from publication order;
- consumer restart can cause redelivery;
- publisher confirmation and consumer acknowledgement protect different failure windows.

Business correctness therefore lives above transport.

---

# 1. Ubiquitous language and identity

## 1.1 Domain vocabulary

| Term | Meaning | Authority |
|---|---|---|
| **Trip** | one logical ride lifecycle | Trip Service |
| **Driver** | supply actor with availability/reservation/trip state | Driver Service |
| **FareSnapshot** | frozen fare parameters/value for the Trip | Trip policy |
| **MatchingRound** | one durable allocation round for `(tripId, round)` | Matching Service |
| **MatchingStage** | S0/S1/S2 search stage inside a round | Matching Service |
| **MatchingAttempt** | one candidate Driver attempt with one stable `reservationId` | Matching progress; Driver owns reservation result |
| **Candidate** | Driver eligible for discovery/ranking; not yet assigned | Matching read model |
| **Reservation** | temporary exclusive Driver→Trip binding | Driver Service |
| **Offer** | current Driver-facing opportunity associated with the active assignment workflow | Trip/Driver workflow |
| **Assignment** | Trip's current accepted/reserved Driver context | Trip stores reference; Driver owns reservation truth |
| **Ride Rescue** | pre-start recovery that supersedes one assignment and opens a newer round for the same Trip | Trip orchestrates; Driver/Matching keep own authority |
| **PickupChallenge** | short-lived one-time PIN verification context bound to current assignment | Trip Service |
| **PaymentOperation** | logical authorize/capture/void effect | Payment Service |
| **LocationProjection** | derived candidate state/location used for discovery | Matching read model |
| **Recovery marker** | Android-local stable resource identity used to refetch | Android, never business authority |
| **UNKNOWN** | caller lacks proof of remote success/failure | workflow state, not an exception synonym |
| **Reconciliation** | determine outcome of the **existing** logical operation | owning workflow/service |

## 1.2 Identity model

These identities are deliberately different.

| Identity | Scope | Reused on retry? | Why it exists |
|---|---|---:|---|
| `tripId` | one logical ride | yes | stable ride identity |
| CreateRide idempotency key | one logical create operation | yes | prevents duplicate Trip creation |
| `matchingRound` | one allocation round for a Trip | same round only | distinguishes replacement/rematch epochs |
| `reservationId` | one Driver reservation attempt | **yes for same attempt** | fencing + unknown-outcome reconciliation |
| `driverId` | Driver aggregate | n/a | actor/resource identity |
| `messageId` | one logical integration message | yes for re-publication of same message | transport dedup |
| `operationKey` | one logical Payment effect | yes | payment idempotency |
| `pickupChallengeId` | one current pickup challenge | yes for same challenge | challenge identity |
| `correlationId` | long-running flow correlation | yes | diagnostics/business correlation |
| `traceId` | one observed execution trace | propagated when applicable | observability only |
| `statusVersion` / aggregate version | one aggregate state revision | monotonic | stale-write/event guard |
| location sequence/session identity | one telemetry stream order/freshness context | monotonic within stream | stale location rejection |

## 1.3 Identity rules

1. `correlationId` MUST NOT substitute for `tripId`, `reservationId`, `messageId` or `operationKey`.
2. Retrying `ReserveDriver` for the same attempt MUST reuse the same `reservationId`.
3. A new `reservationId` means a new logical reservation attempt, not “HTTP retry #2”.
4. CreateRide retry MUST reuse its logical idempotency key.
5. A new MatchingStage is not a new Trip.
6. Ride Rescue MUST keep the same `tripId`.
7. Ride Rescue MAY create a newer `matchingRound` only after old assignment cleanup reaches a conclusive state.
8. `pickupChallengeId` changes when challenge is rotated/replaced; clear PIN is never an identity.
9. Payment retry MUST reuse the same `operationKey` for the same authorize/capture/void effect.
10. A transport retry of the same logical integration message MUST preserve `messageId`.

## 1.4 Current-assignment context

When a command/event depends on “the current Driver”, the conceptual fencing context is:

```text
(tripId, matchingRound, driverId, reservationId)
```

Not every API must expose all four fields, but the owner must have enough state to prove that the command refers to the current assignment.

A bare `driverId` is not sufficient for release/start/rescue correctness.

---

## 1.5 Driver session continuity and explicit recovery

Leader-approved clarification, 2026-10-19: Driver owns the online-session
reference and a strictly increasing server epoch. Authentication identity,
Android callback generation and telemetry sequence are separate identities.
Background/foreground, Activity/process recreation, reconnect and uploader
restart reuse a valid persisted grant; ordinary state/location requests never
establish or replace a session.

An explicit recovery/takeover command must authenticate the Driver owner and
compare the expected current server epoch/version under the Driver PostgreSQL
lock. Concurrent requests with the same expectation have at most one winner.
The winner atomically retires the old epoch and receives a newer server-owned
grant; retired epochs cannot mutate lifecycle or location. Stable request
identity and durable authenticated lookup reconcile a lost takeover response
without repeatedly rotating epochs. A stale retry cannot acquire new authority.

Recovery is permitted in OFFLINE, AVAILABLE, RESERVED and ON_TRIP. It preserves
status, Trip/reservation identity, Matching round and durable recovery evidence;
it neither releases nor accepts/rejects an Offer nor restarts a Trip. The client
must refetch authority after adoption before reservation-sensitive operations.
Missing production authentication must fail closed, never use a development
principal or arbitrary client session ID as a substitute for authorization.

# 2. Authority matrix and trust boundary

## 2.1 Authority matrix

| Data / transition | Authority | Caller may request? | May a cache/signal decide it? |
|---|---|---:|---:|
| Rider account/role | Identity | yes | no |
| pickup/dropoff intent | Rider + server validation | yes | no |
| FareSnapshot freeze | Trip policy | indirect | no |
| Driver availability state | Driver Service | yes | no |
| Driver reservation | Driver Service | internal command | **no** |
| Driver current Trip | Driver Service | internal workflow | no |
| location sample acceptance | Driver/location ingest policy | device submits | no |
| candidate projection | Matching projection | no direct client write | derived only |
| candidate ranking order | Matching Service | no authoritative override | no |
| MatchingRound/stage/attempt | Matching Service | workflow only | no |
| Trip state | Trip Service | actor sends command | no |
| current assignment reference | Trip Service + valid Driver reservation evidence | workflow | no |
| Ride Rescue transition | Trip Service | current Driver/server policy triggers | no |
| pickup verification | Trip Service | assigned Driver submits PIN | no |
| Payment logical result | Payment Service | Saga/workflow requests | no |
| Notification delivery | Notification | signal only | no |
| Android screen/navigation state | Android | yes | local only |

## 2.2 Untrusted mobile inputs/signals

Treat as untrusted until the owning authority validates:

- `tripId` from route/deeplink;
- `driverId` in UI state;
- notification payload fields;
- realtime payload;
- map markers;
- client clock;
- offer countdown;
- GPS coordinates/timestamp;
- locally restored boolean flags;
- cached assignment/payment state;
- screen navigation arguments.

## 2.3 Authorization rule

The server MUST derive actor identity/role from authenticated context.

Bad:

```json
{
  "riderId": "someone-else",
  "tripId": "..."
}
```

and trusting body `riderId`.

Good:

```text
authenticated subject
  ↓
derive Rider/Driver identity
  ↓
authorize resource ownership/current assignment
  ↓
evaluate state transition
```

## 2.4 Cross-service data ownership

One service MUST NOT directly mutate another service's authoritative database.

Examples:

- Matching cannot update Driver DB to `RESERVED`.
- Trip cannot force Driver `AVAILABLE`.
- Payment cannot set Trip `COMPLETED`.
- Android cannot write Redis candidate membership.

Cross-service work occurs through explicit command/query/event contracts.

---

# 3. State models

## 3.1 Driver aggregate

Conceptual state:

```text
Driver
├─ driverId
├─ userId
├─ activeVehicleId
├─ status
│  ├─ OFFLINE
│  ├─ AVAILABLE
│  ├─ RESERVED
│  └─ ON_TRIP
├─ version
├─ reservationId?
├─ reservedTripId?
└─ activeTripId?
```

### Legal baseline transitions

```text
OFFLINE
  └─ GoOnline(valid policy) → AVAILABLE

AVAILABLE
  ├─ GoOffline → OFFLINE
  └─ ReserveDriver → RESERVED

RESERVED
  ├─ guarded ReleaseDriver → AVAILABLE or OFFLINE according to policy
  └─ MarkOnTrip(exact reservation) → ON_TRIP

ON_TRIP
  └─ CompleteDriverTrip(exact active Trip) → AVAILABLE or OFFLINE according to policy
```

Forbidden examples:

- OFFLINE → RESERVED without a legal online/eligibility path;
- RESERVED(A) → release using stale reservation B/A mismatch;
- ON_TRIP → RESERVED for a second Trip;
- force-setting AVAILABLE from an old event.

## 3.2 Trip aggregate

Conceptual state:

```text
Trip
├─ tripId
├─ riderId
├─ state
│  ├─ MATCHING
│  ├─ DRIVER_RESERVED
│  ├─ DRIVER_ACCEPTED
│  ├─ READY_TO_START
│  ├─ RECOVERING
│  ├─ IN_PROGRESS
│  ├─ COMPLETED
│  ├─ CANCELLED
│  └─ MATCH_FAILED
├─ matchingRound
├─ assignedDriverId?
├─ reservationId?
├─ pickupVerificationState
├─ rescueCount
├─ fareSnapshot
├─ paymentSummary
└─ version/timestamps
```

### Legal baseline transitions

```text
CreateRide
  ↓
MATCHING

MATCHING
  ├─ current round reserves Driver → DRIVER_RESERVED
  ├─ current round NO_DRIVER → MATCH_FAILED
  └─ legal Rider cancel → CANCELLED

DRIVER_RESERVED
  ├─ Driver accepts → DRIVER_ACCEPTED
  ├─ reject/expiry + cleanup → MATCHING
  └─ legal cancel + cleanup → CANCELLED

DRIVER_ACCEPTED
  ├─ payment authorization succeeds/policy ready → READY_TO_START
  ├─ Driver unable pre-start → RECOVERING
  ├─ auth final failure → CANCELLED + cleanup
  └─ legal cancel policy → CANCELLED + cleanup

READY_TO_START
  ├─ current PickupChallenge verified → verification substate changes
  ├─ StartTrip after all guards → IN_PROGRESS
  ├─ Driver unable pre-start → RECOVERING
  └─ legal cancel policy → CANCELLED + cleanup

RECOVERING
  ├─ old assignment cleanup conclusive → MATCHING with newer matchingRound
  └─ rescue limit/no replacement policy → CANCELLED(RESCUE_NO_DRIVER)

IN_PROGRESS
  └─ CompleteTrip → COMPLETED
```

Terminal:

```text
COMPLETED
CANCELLED
MATCH_FAILED
```

A terminal Trip never returns to an active state.

## 3.3 Physical point of no return

For assignment/cancellation compensation:

> `StartTrip → IN_PROGRESS` is the physical ride pivot.

Before `IN_PROGRESS`, assignment/payment authorization may be compensated according to policy.

After `IN_PROGRESS`:

- the system does not “undo” the physical ride;
- failure handling is forward recovery;
- completion must eventually settle or become observable;
- post-completion Payment capture failure cannot regress the Trip.

This is Saga point-of-no-return semantics, not database rollback.

## 3.4 MatchingRound

```text
MatchingRound
├─ tripId
├─ matchingRound
├─ inputIdentity
├─ status
│  ├─ PROCESSING
│  ├─ RESERVED
│  ├─ NO_DRIVER
│  ├─ CANCELLED
│  └─ FAILED
├─ currentStage: S0 | S1 | S2
├─ rankingConfigVersion
├─ cancelRequested
├─ selectedDriverId?
├─ reservationId?
├─ resultIdentity?
└─ version/timestamps
```

Conceptual uniqueness:

```text
one logical round per (tripId, matchingRound)
one logical processing result per input identity
```

## 3.5 MatchingStage snapshot

A stage must have enough durable identity/config context to prevent restart from silently turning “the same stage” into a different search.

Conceptual:

```text
MatchingStageSnapshot
├─ tripId
├─ matchingRound
├─ stageNo
├─ radius / search policy identity
├─ candidateBudget
├─ rankingConfigVersion
├─ snapshotCreatedAt
├─ projection watermark/version hint?
├─ status: OPEN | EXHAUSTED | RESERVED | CANCELLED
└─ candidateCount
```

Exact persistence shape belongs to Doc 02.

## 3.6 MatchingAttempt

```text
MatchingAttempt
├─ tripId
├─ matchingRound
├─ stageNo
├─ ordinal
├─ driverId
├─ reservationId
├─ score explanation/snapshot
├─ state
│  ├─ READY
│  ├─ IN_FLIGHT
│  ├─ UNKNOWN
│  ├─ REJECTED
│  └─ RESERVED
└─ lastOutcome/error class?
```

Rules:

- one attempt has one stable `reservationId`;
- UNKNOWN is a real state, not “temporary failed”;
- same Driver is not retried under a fresh reservation identity in the same round after conclusive rejection merely to game progression;
- stage advances only after current attempts are conclusive.

## 3.7 Matching stage transition

```text
S0 OPEN
  ├─ reservation wins → round RESERVED
  └─ all attempts conclusive → S0 EXHAUSTED → S1

S1 OPEN
  ├─ reservation wins → round RESERVED
  └─ all attempts conclusive → S1 EXHAUSTED → S2

S2 OPEN
  ├─ reservation wins → round RESERVED
  └─ all attempts conclusive → round NO_DRIVER
```

Forbidden:

```text
S0 has UNKNOWN attempt → S1
S1 → S0
S0 → S2 without explicit policy change
terminal round → PROCESSING
```

## 3.8 PickupChallenge

```text
PickupChallenge
├─ pickupChallengeId
├─ tripId
├─ matchingRound
├─ reservationId
├─ assignedDriverId
├─ secret verifier / protected representation
├─ state
│  ├─ ACTIVE
│  ├─ VERIFIED
│  ├─ REVOKED
│  └─ EXPIRED
├─ attempt metadata
└─ expiresAt
```

Rules:

- bound to the **current** assignment;
- one-time/expiring;
- clear PIN is not a durable account credential;
- successful re-submit of the same already-verified current challenge may return canonical success;
- wrong/expired/revoked/superseded challenge cannot set current pickup verified;
- Rescue revokes current challenge before the new assignment becomes active;
- clear PIN MUST NOT appear in notification payload, generic logs, trace baggage or analytics.

## 3.9 Payment state

Conceptual P0 Payment state:

```text
NOT_STARTED
  ↓
AUTHORIZING
  ├─ success → AUTHORIZED
  ├─ final decline → AUTH_FAILED
  └─ unknown/transient → pending/reconcile according to implementation

AUTHORIZED
  ├─ pre-start compensation → VOIDED
  └─ Trip COMPLETED → CAPTURING

CAPTURING
  ├─ success → CAPTURED
  └─ unknown/transient → CAPTURE_PENDING

CAPTURE_PENDING
  ├─ reconcile/retry → CAPTURED
  └─ bounded policy exhausted → REQUIRES_REVIEW
```

The physical Trip remains `COMPLETED` even when Payment becomes `CAPTURE_PENDING` or `REQUIRES_REVIEW`.

## 3.10 Android recovery state

Android may persist only a **recovery reference**, conceptually:

```text
RecoveryMarker
├─ authenticated account/session scope
├─ role
├─ activeTripId?
├─ current screen/resource reference?
└─ non-sensitive UI preference?
```

It MUST NOT persist authoritative booleans such as:

```text
driverAssigned = true
pickupVerified = true
tripCompleted = true
paymentCaptured = true
driverAvailable = true
```

After process recreation, the client restores navigation/resource identity and refetches canonical state.

---

# 4. Canonical invariant catalog

`RHI` = Ride-Hailing Invariant.

## 4.1 Assignment and state invariants

| ID | Invariant |
|---|---|
| **RHI-001** | One Driver has at most one active reservation/trip. |
| **RHI-002** | Only legal Driver transitions are accepted; only an eligible `AVAILABLE` Driver can be newly reserved. |
| **RHI-003** | One Trip has at most one active assignment/reservation. |
| **RHI-004** | Trip terminal states `CANCELLED`, `MATCH_FAILED`, `COMPLETED` never transition back to active states. |
| **RHI-005** | Release/compensation is fenced by the exact current `tripId + reservationId`; stale cleanup cannot release a newer reservation. |
| **RHI-006** | Retrying the same logical CreateRide/Accept/Start/Complete/Payment operation creates at most one logical business effect. |

## 4.2 Matching invariants

| ID | Invariant |
|---|---|
| **RHI-007** | Candidate discovery/ranking uses derived data; final assignment always passes through Driver authority. |
| **RHI-008** | A MatchingAttempt in `IN_FLIGHT`/`UNKNOWN` MUST reconcile the same `reservationId` before another candidate is attempted. |
| **RHI-009** | The same `(tripId, matchingRound)` cannot produce contradictory terminal matching outcomes. |
| **RHI-010** | Trip accepts a matching result only when the result belongs to the current `matchingRound` and current Trip state permits it. |
| **RHI-011** | An older Driver aggregate version cannot overwrite a newer Driver state projection. |
| **RHI-012** | An older location freshness identity/tuple cannot become the newest accepted candidate location or re-add an otherwise stale/ineligible Driver. |
| **RHI-013** | Progressive stage is monotonic within a round: `S0 → S1 → S2`; no backward/implicit skip transition. |
| **RHI-014** | A stage may advance only when all persisted attempts in the current stage are conclusive. |
| **RHI-015** | For the same versioned input snapshot/config, candidate ranking order is deterministic with a stable tie-break. |
| **RHI-016** | Ranking score may prioritize candidates but cannot bypass eligibility or authoritative reservation constraints. |
| **RHI-017** | A candidate conclusively rejected in a round is not retried under a fresh reservation identity merely to repeat the same logical attempt. |

## 4.3 Cancellation, mobile and time invariants

| ID | Invariant |
|---|---|
| **RHI-018** | Rider cancellation racing with reserve leaves Trip terminal and eventually cleans the exact committed/current reservation. |
| **RHI-019** | Android, FCM, realtime, deeplink and map state cannot directly set authoritative assignment, Trip terminal state, pickup verification or Payment success. |
| **RHI-020** | Android process recreation preserves/reloads stable ride identity and converges by authoritative refetch; process death does not create a second logical Trip. |
| **RHI-021** | Offer expiry/countdown is server-authoritative; local clock/countdown cannot mutate Trip/reservation state. |

## 4.4 Trip/payment invariants

| ID | Invariant |
|---|---|
| **RHI-022** | StartTrip requires the current accepted assignment, required Payment authorization policy and successful current PickupChallenge verification. |
| **RHI-023** | `COMPLETED` is terminal for the physical ride; later Payment capture failure cannot roll back the Trip. |
| **RHI-024** | Notification/realtime delivery failure cannot roll back or mutate Trip/Driver/Payment state. |
| **RHI-025** | A local service transaction MUST NOT commit a partial mutation that violates its owned invariant. |

## 4.5 Ride Rescue invariants

| ID | Invariant |
|---|---|
| **RHI-026** | Ride Rescue preserves the same `tripId` and frozen FareSnapshot; replacement allocation is a newer MatchingRound, not a new Trip. |
| **RHI-027** | Rescue MUST NOT open/commit a replacement assignment until the superseded reservation is conclusively released or reconciled. |
| **RHI-028** | Late accept/start/reservation evidence from a superseded Driver/round cannot advance the Trip after Rescue moves authority to a newer assignment context. |

## 4.6 Pickup verification invariants

| ID | Invariant |
|---|---|
| **RHI-029** | PickupChallenge is server-authoritative, one-time/expiring and bound to current `tripId + assignment/reservation`; clear PIN is not a long-lived credential and is not logged/signalled generically. |
| **RHI-030** | Wrong, expired, replayed, revoked or superseded PickupChallenge cannot satisfy StartTrip for the current assignment. |

## 4.7 Baseline rider invariant

| ID | Invariant |
|---|---|
| **RHI-031** | Under P0 policy, one Rider has at most one active non-terminal Trip; duplicate/unknown CreateRide handling MUST NOT create a second active ride. |

---

# 5. Liveness obligations

`RHL` = Ride-Hailing Liveness.

These are conditional liveness claims: they assume required dependencies eventually recover and bounded policies allow progress.

| ID | Obligation |
|---|---|
| **RHL-001** | A persisted MatchingAttempt eventually becomes conclusive (`RESERVED` or non-winning terminal outcome) or the round becomes visibly failed/cancelled. |
| **RHL-002** | A cancelled pre-start Trip with an exact Driver reservation eventually releases that reservation or exposes an observable cleanup failure requiring review. |
| **RHL-003** | A `RECOVERING` Ride Rescue eventually either opens the next matching round after exact cleanup or terminates with an explicit rescue failure/cancellation outcome. |
| **RHL-004** | Persisted Saga/outbox/payment work eventually succeeds, compensates, retries forward, or becomes a visible terminal review/error state; it does not disappear silently. |
| **RHL-005** | After Android process recreation and valid reauthentication, a valid recovery marker eventually converges to the current authoritative active Trip or confirms that no active Trip exists. |
| **RHL-006** | A notification/realtime outage does not permanently block state convergence because canonical refetch/polling remains available. |

Liveness MUST NOT be implemented by violating a safety invariant.

Example:

Bad:

```text
reserve response times out
→ try another Driver immediately
```

This improves apparent liveness but can violate `RHI-001/RHI-003`.

Correct:

```text
reserve response times out
→ attempt UNKNOWN
→ reconcile same reservationId
→ only then continue
```

---

# 6. Correctness recipes

## 6.1 CreateRide

```text
Authenticated Rider
  ↓
derive Rider identity from auth context
  ↓
validate pickup/dropoff + P0 one-active-Trip policy
  ↓
lookup/claim CreateRide idempotency identity
  ↓
create Trip + frozen initial semantics
  ↓
commit
  ↓
return canonical tripId/snapshot
```

Retry behavior:

- same logical idempotency key + same logical request → same canonical Trip/result;
- conflicting payload under same key → canonical conflict/error;
- network timeout → `RECONCILE_EXISTING` / active-trip lookup, not generate a second create identity.

Protects:

`RHI-006`, `RHI-031`.

## 6.2 Matching stage creation

```text
load current MatchingRound
  ↓
verify round PROCESSING + current stage can legally open
  ↓
query derived eligible projection using stage policy
  ↓
create deterministic ordered candidate snapshot
  ↓
persist stage snapshot/attempt identities
  ↓
only then cross Driver reservation boundary
```

Reason:

If process dies after querying Redis but before remembering which candidates/identities were being tried, restart can silently execute a different logical stage.

Protects:

`RHI-009`, `RHI-013`, `RHI-014`, `RHI-015`.

## 6.3 Reserve candidate

Before network call:

```text
Matching local transaction
  ↓
claim exact attempt
  ↓
state = IN_FLIGHT
  ↓
persist stable reservationId
  ↓
commit
```

Then:

```text
ReserveDriver(driverId, tripId, reservationId, expected Driver guard)
```

Possible result:

### SUCCESS

Driver authority atomically verifies:

- status is eligible `AVAILABLE`;
- no active conflicting reservation/trip;
- expected state/version/guard as designed;
- logical reservation identity does not conflict.

Then commits `RESERVED`.

Matching records that **same** attempt as `RESERVED`.

### DOMAIN CONFLICT

Driver is no longer eligible/current.

Attempt becomes conclusive non-winning result.

Matching may continue.

### TRANSIENT BEFORE EFFECT

Retry may be allowed by implementation policy using the same `reservationId`.

### UNKNOWN

Attempt becomes/continues `UNKNOWN`.

Matching MUST NOT try the next candidate.

Protects:

`RHI-001`, `RHI-003`, `RHI-008`.

## 6.4 Reconcile unknown reservation

Question:

> “What happened to reservation attempt R?”

Not:

> “May I try a new Driver?”

Conceptual reconciliation:

```text
QueryReservationOutcome(tripId, driverId, reservationId)
```

Possible result:

```text
EXISTS_CURRENT_FOR_THIS_ATTEMPT
NOT_COMMITTED / definitively absent under contract
SUPERSEDED / conflict
STILL_UNKNOWN / dependency unavailable
```

Only a conclusive outcome allows Matching to advance.

### Definitive negative reservation evidence

Leader-approved clarification, 2026-10-19: a terminal rejection requires Driver
authority proof that the exact attempt did not commit and cannot commit later.
Bind the existing DriverId, TripId, ReservationId and applicable immutable
version/fence; Matching retains its existing round/attempt binding. Persist a
definitive non-committing decision durably and ensure every later replay checks
its fence before a fresh reservation. Do not fabricate a reserved/released fact
for an operation that never reserved. Current or historical positive ownership
must not be overwritten by a concurrent negative decision.

Only that conclusive evidence permits Matching to persist its terminal loser
and pass existing next-candidate/round gates. A single NotFound/NotObserved,
elapsed timeout, uncertain transaction or lost response is not such evidence.
Retain UNKNOWN and exact identity until bounded reconciliation finds proof or
escalates for review. Driver writes only Driver authority; Matching writes only
its attempt authority. Crash/restart and repeated requests preserve decisions.

## 6.5 GoOffline versus Reserve

Both commands compete over `AVAILABLE`.

Legal outcomes:

```text
GoOffline commits first
  → Driver OFFLINE
  → ReserveDriver conflicts

ReserveDriver commits first
  → Driver RESERVED
  → GoOffline conflicts/current-state rejection
```

Illegal:

- both succeed;
- later command blindly overwrites earlier commit.

Protects `RHI-001`, `RHI-002`.

## 6.6 Driver Accept

Driver opens offer using a resource identity, then backend refetches current state.

```text
AcceptOffer(tripId, current assignment identity)
  ↓
authorize actor = current assigned Driver
  ↓
Trip state permits accept
  ↓
reservation/round still current
  ↓
offer not expired by server policy
  ↓
DRIVER_ACCEPTED
```

Duplicate accept of the same current accepted state returns canonical current success/no-op.

Stale accept from superseded assignment is rejected.

## 6.7 Reject / server expiry

Reject/expiry is not:

```text
Android → Driver.status = AVAILABLE
```

Correct conceptual flow:

```text
Trip/workflow records reject/expiry outcome
  ↓
guarded ReleaseDriver(tripId, reservationId)
  ↓
Driver releases only exact current reservation
  ↓
workflow opens next matching progress only after cleanup contract allows it
```

If release outcome is UNKNOWN, progression waits/reconciles.

## 6.8 Cancel versus reserve

Danger window:

```text
Matching sent ReserveDriver(R1)
            │
            ├──────── Rider CancelTrip
            │
Driver may commit R1
```

Rules:

1. legal Trip cancellation commits `CANCELLED`;
2. `CANCELLED` is terminal;
3. Matching stops opening new attempts;
4. in-flight/UNKNOWN attempt is reconciled;
5. late `RESERVED` evidence becomes cleanup input, not Trip reactivation;
6. release uses exact `reservationId`;
7. stale cleanup must not release a later unrelated reservation.

Protects `RHI-004`, `RHI-005`, `RHI-018`.

## 6.9 Ride Rescue

Trigger allowed only before `IN_PROGRESS`, normally from `DRIVER_ACCEPTED` or `READY_TO_START`.

```text
ReportUnableToPickup(tripId, current reservation identity)
  ↓
Trip verifies:
  actor/policy
  current assignment
  pre-start state
  rescueCount < P0 limit
  ↓
Trip → RECOVERING
  ↓
current PickupChallenge → REVOKED
  ↓
persist cleanup intent/workflow
  ↓
ReleaseDriver(exact reservation)
```

If release outcome UNKNOWN:

```text
remain RECOVERING
reconcile same reservation
do not open next MatchingRound
```

When conclusive:

```text
old assignment superseded/cleared
matchingRound += 1
Trip → MATCHING
new round begins
```

Replacement success:

```text
new Driver/reservation becomes current
new PickupChallenge created
```

Rules:

- same `tripId`;
- FareSnapshot unchanged in P0;
- max one rescue cycle in P0;
- no duplicate Payment authorization logical effect;
- a successful Trip-level authorization remains valid for the same Trip/Fare through rescue;
  while the replacement round is in `MATCHING` with no assignment, persist that authorization
  and reuse it when a replacement Driver accepts;
- old Driver/round/challenge cannot act as current;
- if no replacement according to policy → explicit `CANCELLED(RESCUE_NO_DRIVER)`.

Protects `RHI-003`, `RHI-005`, `RHI-026..030`.

## 6.10 Verify Pickup PIN

```text
VerifyPickupPin(tripId, pickupChallengeId, pin, current assignment context)
  ↓
authorize actor = current assigned Driver
  ↓
Trip state permits verification
  ↓
challenge belongs to current assignment
  ↓
challenge ACTIVE and not expired
  ↓
verify secret
  ↓
challenge VERIFIED
  ↓
Trip current pickup verification satisfied
```

Wrong/expired/replayed/revoked/superseded:

```text
no Trip advancement
canonical error
bounded attempt policy
no secret in logs
```

Duplicate verification of the same already-verified current challenge may return canonical success.

## 6.11 StartTrip

Preconditions:

```text
Trip == READY_TO_START
current assignment identity matches
actor == assigned Driver
required Payment authorization satisfied
current PickupChallenge == VERIFIED
```

Then:

```text
Trip → IN_PROGRESS
Driver transition to ON_TRIP through exact guarded workflow
```

If Trip already `IN_PROGRESS` for the same current assignment, a duplicate StartTrip is canonical/idempotent; it must not issue an unrelated second side effect.

Protects `RHI-006`, `RHI-022`.

## 6.12 CompleteTrip

```text
Trip == IN_PROGRESS
  ↓
CompleteTrip
  ↓
Trip → COMPLETED + completion timestamp
  ↓
persist downstream completion intents
  ↓
Payment capture
Driver completion
Notification
```

`COMPLETED` remains terminal even when:

- Payment capture is pending;
- notification fails;
- Driver completion message is delayed;
- duplicate completion is received.

Protects `RHI-004`, `RHI-023`, `RHI-024`.

## 6.13 Payment unknown outcome

Same principle as reservation.

```text
AuthorizePayment(operationKey K)
  ↓
provider/logical effect may commit
  ↓
response lost
```

Caller sees UNKNOWN, not FAILED.

Retry/reconcile:

```text
same operationKey K
```

Never:

```text
K2 because “K timed out”
```

Protects `RHI-006`, `RHI-022`, `RHI-023`.

## 6.14 Projection reorder guard

### Driver state projection

Conceptual:

```text
if incomingDriverVersion <= storedDriverVersion:
    no-op
else:
    update derived Driver state
    recompute candidate eligibility atomically with relevant projection fields
```

### Location projection

Conceptual accepted-order rule:

```text
if incoming sample is not newer under
(session identity, sequence/time policy):
    no-op
else:
    update latest location metadata
    recompute GEO membership/eligibility consistently
```

The exact Redis implementation belongs to Doc 02.

Protects `RHI-011`, `RHI-012`.

## 6.15 Duplicate/out-of-order integration message

Conceptual consumer rule:

```text
BEGIN local transaction

if message identity already processed:
    no-op
else:
    load local authority
    validate current state/version/round/reservation
    apply only legal transition
    record message as processed
    persist local outgoing intent if required

COMMIT
ACK
```

A message that is valid historically but stale now becomes a no-op/conflict, not a state regression.

## 6.16 Android process recreation

```text
process destroyed
  ↓
in-memory ViewModel/state lost
  ↓
restore minimal route/recovery identity
  ↓
reauthorize account/session
  ↓
GET active Trip/resource
  ↓
render canonical state
```

If backend says no active Trip, client clears stale marker.

A stale local marker does not grant access to another user's Trip.

Protects `RHI-019`, `RHI-020`.

---

# 7. Progressive ranking correctness contract

## 7.1 Eligibility precedes ranking

Ranking can only score candidates already satisfying policy.

Conceptual eligibility:

```text
derivedStatus == AVAILABLE
AND location freshness acceptable
AND stage geometry/radius matches
AND required vehicle/capability matches
AND candidate not conclusively rejected in current round
```

A high score cannot make an ineligible Driver reservable.

## 7.2 Determinism

For fixed:

- candidate snapshot;
- ranking configuration version;
- normalization rules;
- stage policy;
- tie-break rule;

the ordered output MUST be reproducible.

Example conceptual score:

```text
score =
    wDistance  * distanceNorm
  + wEta       * etaProxyNorm
  + wFreshness * freshnessPenalty
  - wIdle      * idleBoost
```

This equation is illustrative; exact weights belong to versioned config, not this contract.

## 7.3 Stable tie-break

If total score is equal within the project's chosen representation, tie-break MUST be deterministic.

Example:

```text
driverId ASC
```

or another frozen stable key.

## 7.4 Candidate snapshot rule

The stage's ordered candidate/attempt identity is persisted before remote reservation attempts.

Purpose:

- restart cannot silently reshuffle the same in-progress stage from a newer Redis view;
- evidence can replay/explain the attempt order;
- unknown attempt identity survives process loss.

## 7.5 Fairness boundary

P0 MAY include a bounded idle-time/fairness component.

P0 MUST NOT claim marketplace fairness or driver-income optimization from a simple score.

Sensitive/demographic data is not a P0 ranking input.

## 7.6 Staleness boundary

Redis/GEO projection can be stale.

Correct consequence:

```text
stale candidate discovered
→ Driver authority rejects reservation
→ attempt conclusive
→ Matching continues
```

Incorrect consequence:

```text
Redis says AVAILABLE
→ assignment considered valid without Driver authority
```

---

# 8. Retry, error and reconciliation contract

## 8.1 Retry classification

A retry decision is based on **failure semantics**, not `catch(Exception)`.

| Class | Meaning | Directive |
|---|---|---|
| Validation | request invalid before legal effect | `DO_NOT_RETRY` until input changes |
| Auth/permission | actor/session not allowed | `REAUTH_OR_USER_ACTION` |
| Domain conflict | current state makes command illegal | `REFRESH_RESOURCE` / stop |
| Transient + safe retry | operation explicitly supports same-identity retry | `RETRY_SAME_COMMAND` |
| Unknown outcome | remote side effect may have happened | `RECONCILE_EXISTING` |
| Terminal business | legal final outcome | `SHOW_TERMINAL_RESULT` |
| Signal failure | notification/realtime missing | `REFETCH_RESOURCE` |
| Poison/schema | asynchronous payload unsupported/invalid | finite handling → observable error/DLQ |

## 8.2 Canonical RetryDirective

Conceptual enum:

```text
DO_NOT_RETRY
RETRY_SAME_COMMAND
RECONCILE_EXISTING
REFRESH_RESOURCE
REAUTH_OR_USER_ACTION
SHOW_TERMINAL_RESULT
```

The exact API enum belongs to executable contracts.

## 8.3 Error envelope

Conceptual:

```json
{
  "code": "RESERVATION_OUTCOME_UNKNOWN",
  "message": "Reservation outcome requires reconciliation",
  "retryDirective": "RECONCILE_EXISTING",
  "resourceId": "trip-...",
  "correlationId": "..."
}
```

Rules:

- error `message` is not parsed as logic;
- `code` is stable enough for client behavior;
- retry directive cannot authorize generation of a new business identity;
- internal exception details/secrets are not returned.

## 8.4 One retry owner per dependency boundary

Avoid retry multiplication.

Bad:

```text
broker retries 3x
× HTTP client retries 3x
× workflow retries 3x
= 27 possible attempts
```

Instead:

- transport layer owns delivery retry;
- dependency client may have a small explicit resilience policy where safe;
- Saga/workflow owns business progression/reconciliation;
- side-effecting retry reuses stable logical identity.

## 8.5 Timeout UX rule

When result is UNKNOWN:

Bad:

> “Thất bại, thử tạo chuyến mới.”

Good:

> “Kết nối bị gián đoạn. Đang kiểm tra trạng thái chuyến hiện tại.”

The UI should not induce duplicate business operations.

---

# 9. Messaging, Outbox and durability semantics

Exact topology belongs to Doc 02. These semantics are correctness requirements.

## 9.1 State + event dual-write

Forbidden correctness model:

```text
commit business DB
then best-effort publish
```

because a crash can permanently lose the message.

For an authoritative transition that requires an integration message:

> local business state + durable outgoing intent must be committed in the same local atomic boundary.

A relay may publish later.

## 9.2 Publication result

Publisher success is not inferred from “bytes written to socket.”

For required durable messaging, publication follows the project broker-confirm contract.

If:

```text
broker accepted message
publisher loses confirmation / crashes
```

the relay may publish the same logical `messageId` again.

Consumer idempotency makes this safe.

## 9.3 Consumer acknowledgement

A consumer MUST NOT acknowledge a critical message before its local durable business effect/dedup record commits.

Failure window:

```text
consumer commits DB effect
  ↓
crashes before ACK
  ↓
message redelivered
  ↓
same messageId dedup
  ↓
no second business effect
  ↓
ACK
```

## 9.4 Exactly-once claim boundary

The project does not claim exactly-once transport.

It claims bounded business properties such as:

```text
BusinessEffect(logicalIdentity) <= 1
```

within explicitly defined operations.

## 9.5 No global ordering

Consumers cannot assume all messages for all services arrive globally ordered.

They use:

- aggregate state;
- version;
- round;
- reservation identity;
- challenge identity;
- message dedup;
- legal transition rules.

---

# 10. Time and location semantics

## 10.1 Server/business time

Persist canonical timestamps in UTC.

API timestamp representation should be unambiguous (for example ISO-8601).

## 10.2 Client clock

Client clock is presentation/input metadata, not final business authority.

Local countdown may display remaining offer time but cannot expire server state.

## 10.3 Location freshness

Location input contains enough metadata for server policy to distinguish newer from stale/duplicate samples.

Conceptual fields may include:

- `capturedAt`;
- `deviceSessionId`;
- sequence number;
- `messageId`.

Server may reject or normalize unreasonable timestamps.

## 10.4 State and location are separate dimensions

A Driver is candidate-eligible only when:

```text
derived state is AVAILABLE
AND location is sufficiently fresh
```

A new location sample does not resurrect an OFFLINE/RESERVED Driver.

A newer Driver state event without a fresh location does not manufacture a fresh position.

## 10.5 Atomic projection consistency requirement

When the Matching projection updates metadata and GEO membership for one logical state/location update, readers must not observe a correctness-relevant half-update that makes an otherwise ineligible Driver eligible.

Doc 02 chooses the concrete mechanism. A short atomic Redis Function is one supported design because Redis documents function execution as atomic; it must remain short because such execution blocks Redis while running.

---

# 11. Security and privacy contract

## 11.1 Principle of least authority

Android sends intent; server validates.

Internal services use only privileges needed for their data/commands.

Cross-service direct DB access is forbidden.

## 11.2 Location privacy

- collect precise Driver location only under online/active policy;
- no silent offline background tracking;
- Rider receives only location necessary for assigned/live trip experience;
- generic logs/traces do not store full raw location history by default;
- debug evidence should mask/remove unnecessary coordinates.

## 11.3 Pickup PIN

Clear PIN MUST NOT be placed in:

- FCM payload;
- trace baggage;
- structured generic logs;
- analytics;
- public/share link;
- committed screenshots/evidence without masking.

## 11.4 Recovery marker authorization

A local `activeTripId` is not an authorization token.

On restore:

```text
authenticate
→ authorize requested resource
→ return current state or access denied/not found
```

## 11.5 Safety Center isolation

If P1 Safety Center exists:

- share/SOS is an auxiliary side effect;
- failure does not cancel Trip;
- failure does not release Driver;
- failure does not mutate Payment;
- public share data must be scoped/minimal/expiring according to implementation.

---

# 12. Observability identity contract

Observability explains behavior; it is not business recovery state.

## 12.1 Safe correlation fields

Structured evidence SHOULD include safe versions of:

- `service.name`;
- `service.instance.id`;
- environment;
- `traceId` / `spanId`;
- `correlationId`;
- `messageId` where applicable;
- `tripId`;
- `matchingRound`;
- stage;
- masked/safe `reservationId`;
- operation outcome/error class;
- redelivery/retry indicator;
- aggregate version when useful.

Do not include:

- token/password;
- clear Pickup PIN;
- raw payment secrets;
- unnecessary precise location;
- sensitive user data in generic baggage.

## 12.2 Identity separation

```text
traceId      = observed execution trace
correlationId= long-running flow correlation
messageId    = logical integration message
operationKey = logical business side effect
reservationId= reservation/fencing identity
```

They are not interchangeable.

## 12.3 Ranking observability

Debug/test evidence SHOULD be able to reconstruct:

- rankingConfigVersion;
- stage;
- candidate count;
- ordered candidate IDs;
- score components or reason codes;
- reservation attempt identity/outcome;
- whether projection input was stale/rejected.

Normal end-user UI does not need internal scores.

---

# 13. Concurrency and failure matrix

| Scenario | Dangerous naive behavior | Required outcome |
|---|---|---|
| two Riders reserve same Driver | both read AVAILABLE and both assign | one authoritative reservation wins |
| GoOffline vs Reserve | last write wins | one legal transition wins; other conflicts |
| reserve timeout after commit | try next Driver | reconcile same `reservationId` |
| old release arrives late | releases current/new reservation | exact fencing makes stale release no-op |
| duplicate CreateRide | two Trips | same logical key → one active Trip/result |
| duplicate Accept/Start/Complete | duplicate workflow effects | canonical idempotent result |
| Rider Cancel vs reserve | cancelled Trip gets reactivated | Trip stays terminal; exact eventual cleanup |
| process dies during Matching | recompute same stage differently | recover persisted round/attempt identities |
| old Redis state event | Driver projection regresses | version guard no-op |
| old location arrives | stale marker becomes newest | freshness/order guard no-op |
| broker redelivery | duplicate business effect | dedup + legal-state guard |
| out-of-order integration event | blindly set old status | reject/no-op based on current state/version |
| notification lost | app never converges | refetch/poll recovers |
| Rider app killed | new ride created | same active Trip refetched |
| Driver app killed | local state becomes authority | backend Driver/Trip state refetched |
| Ride Rescue while old cleanup unknown | second assignment opens | remain `RECOVERING` |
| old Driver accepts after Rescue | old assignment regains Trip | stale/superseded rejection |
| old PIN after Rescue | starts replacement Trip | challenge revoked/superseded |
| payment capture fails post-completion | Trip rolled back | Trip remains COMPLETED; Payment forward recovery |
| service restart with pending workflow | work forgotten | durable state resumes or becomes observable terminal/review |

---

# 14. Required proof obligations

Doc 03 owns exact test IDs and implementation. This contract states the minimum proof boundary.

## 14.1 Driver exclusivity

Must be proven at **real persistence/service boundary**, not only unit/UI level.

Evidence must show:

- N contenders;
- one current Driver;
- final authoritative Driver state;
- number of valid active reservations ≤ 1;
- losing attempts have legal conclusive outcomes.

## 14.2 Stale compensation fencing

Must show:

```text
reservation A exists
A is replaced/released
reservation B becomes current
late release(A) arrives
B survives
```

## 14.3 UNKNOWN reservation

Must deliberately create a window where remote success is possible but caller does not receive conclusive success.

Required:

- same `reservationId` survives;
- no next candidate starts while outcome unknown;
- reconciliation resolves to the correct final state.

## 14.4 Outbox/delivery redelivery

Must show both sides:

- committed local intent is not silently lost after producer crash;
- consumer commit-before-ACK can redeliver without a second effect.

## 14.5 Cancel-vs-reserve

Must synchronize the race intentionally rather than rely only on random timing.

Final assertions:

- Trip terminal;
- no active leaked reservation after recovery;
- no terminal state regression.

## 14.6 Ride Rescue

Must show:

- same `tripId`;
- same FareSnapshot;
- old reservation cleanup before new assignment;
- newer matchingRound;
- old Driver stale action rejected;
- current PickupChallenge rotated;
- at most one active assignment.

## 14.7 PickupChallenge

Must prove:

- correct current PIN succeeds;
- wrong PIN fails;
- expired PIN fails;
- replay/superseded challenge fails;
- old challenge after Rescue fails;
- StartTrip fails until current verification succeeds.

## 14.8 Android process death

Must use process recreation/destruction evidence beyond simple screen rotation.

Required:

- active Trip identity recovered;
- canonical backend state refetched;
- no duplicate command/business effect;
- stale local marker handled safely.

## 14.9 Projection reorder

Must inject reversed/stale Driver state/location updates and assert projection never regresses into an unsafe candidate state.

---

# 15. Definition of Ready for correctness work

Before implementing a critical command/flow, answer:

1. What is the authoritative aggregate/service?
2. What invariant can this change violate?
3. What is the stable logical identity?
4. Which identity is reused on retry?
5. What if the response is lost after remote commit?
6. Is the outcome `FAILED`, `CONFLICT`, `UNKNOWN` or `TERMINAL`?
7. What state/version/reservation/round guard is checked?
8. What does duplicate delivery do?
9. What does an old/out-of-order event do?
10. What cleanup/compensation is required?
11. What is the point of no return?
12. Can Android process death occur between user action and observed result?
13. What authoritative query restores the state?
14. What proof must exist in Doc 03?

If these are unclear, the task is not Ready.

---

# 16. Definition of Done for a correctness change

A critical change is Done only when:

- parent contract does not drift silently;
- legal/illegal state transitions are tested;
- stable identity behavior is defined;
- idempotency/duplicate behavior is tested where relevant;
- real persistence/service concurrency is tested where the invariant lives;
- UNKNOWN outcome path is covered for side-effecting remote calls where applicable;
- stale/out-of-order behavior is covered for async/projection changes;
- exact cleanup/fencing is covered when reservation/assignment changes;
- process-death recovery is covered for long-lived mobile flow where applicable;
- logs/trace fields remain safe;
- second reviewer understands the failure window;
- Doc 03 evidence mapping is updated;
- no Critical/High known invariant defect remains.

---

# 17. Review mandate

Mandatory second review for changes touching:

- Driver reservation/release;
- Trip state transitions;
- terminal-state rules;
- MatchingRound/Stage/Attempt;
- ranking eligibility/config semantics;
- retry/idempotency identities;
- UNKNOWN reconciliation;
- Transactional Outbox/dedup/ACK points;
- cancellation compensation;
- Ride Rescue;
- PickupChallenge;
- Payment point-of-no-return behavior;
- Android recovery identity/authoritative refetch;
- location freshness/projection ordering.

The reviewer must ask **which invariant is protected**, not only whether code compiles.

---

# 18. Defense-ready reasoning

## “Is Matching exactly once?”

No.

Network calls/messages can duplicate, timeout or redeliver. The system targets one valid assignment effect using stable attempt identity, Driver authority, guarded reservation, durable Matching progress, idempotency and reconciliation.

## “Why not trust Redis AVAILABLE?”

Redis is a derived candidate projection. It may be stale. Stale discovery is allowed to reduce efficiency; final reservation still passes Driver authority.

## “Why persist MatchingAttempt before reserve?”

Because a process can die after remote reservation succeeds. The system needs the same `reservationId` after restart to reconcile that exact attempt instead of guessing or trying another Driver.

## “Why is timeout UNKNOWN?”

Because the request may have committed remotely even if the caller did not receive the response. Retry must reuse the same logical identity or reconcile existing state.

## “Why not use a distributed lock/Redis lock for Driver correctness?”

The Driver authority owns the invariant. Database state/version/conditional mutation and reservation fencing provide the final correctness boundary; Redis candidate state is not allowed to become that authority.

## “What does Saga compensate?”

A Saga does not rewind the universe. It issues new business actions that semantically compensate earlier committed steps before the point of no return. After the physical trip starts/completes, recovery is forward, not rollback.

## “Why can Payment fail after Trip completes?”

The physical ride already happened. Capture becomes pending/review/retry; `COMPLETED` must not regress.

## “Why is Ride Rescue not just rematch()?”

The old Driver is already an accepted/current assignment. Rescue must first supersede and conclusively clean the exact reservation, revoke old pickup context, then open a newer MatchingRound for the **same** Trip.

## “Why bind Pickup PIN to reservation?”

Because after assignment replacement, the old Driver/PIN must not remain able to start the Trip. Binding challenge to current assignment converts a simple PIN UX into a real stale/replay safety boundary.

## “Why not store whole Trip locally for offline-first?”

The project is not offline-first. Local business truth would create split-brain authority. Android stores enough identity/UI state to restore and then refetches the server owner.

## “How do you prove no double assignment?”

Not with a disabled button or screenshot. Use concurrent requests at the authoritative persistence boundary and assert the final Driver/Trip state and active-reservation cardinality.

---

# 19. Decision register

| ID | Decision | Correctness consequence |
|---|---|---|
| **C-D01** | Driver Service owns reservation | Matching/Redis cannot claim assignment |
| **C-D02** | Trip owns lifecycle/assignment reference | stale event cannot blindly set Trip |
| **C-D03** | Redis is derived | stale projection degrades selection, not safety |
| **C-D04** | stable `reservationId` per attempt | unknown outcome can reconcile exact attempt |
| **C-D05** | durable MatchingRound/Attempt | restart does not forget remote-call lineage |
| **C-D06** | progressive stages are monotonic | no skipping around unresolved work |
| **C-D07** | deterministic ranking snapshot | result is replayable/explainable |
| **C-D08** | timeout can be UNKNOWN | no unsafe alternate side effect |
| **C-D09** | exact fenced release | stale compensation cannot corrupt newer state |
| **C-D10** | at-least-once expected | dedup/idempotent consumer is mandatory |
| **C-D11** | state + required outgoing intent are locally atomic | closes DB/publish dual-write loss window |
| **C-D12** | consumer ACK after durable effect | commit-before-ACK crash redelivers safely |
| **C-D13** | no global ordering | state/version/identity guard every async transition |
| **C-D14** | StartTrip is physical pivot | post-start failure uses forward recovery |
| **C-D15** | Ride Rescue keeps Trip/Fare | replacement is assignment recovery |
| **C-D16** | one Rescue cycle P0 | bounded workflow while preserving signature depth |
| **C-D17** | PickupChallenge bound to current assignment | old Driver/PIN cannot start replacement ride |
| **C-D18** | notification/realtime are signals | missed signal cannot corrupt truth |
| **C-D19** | Android stores recovery identity, not truth | process death avoids split-brain state |
| **C-D20** | one active Trip/Rider in P0 | simpler mobile/product lifecycle and duplicate-create proof |

---

# 20. External validation references

These references validate mechanism/domain assumptions. They do not override this contract.

## Distributed correctness

1. RabbitMQ 4.3 — **Consumer Acknowledgements and Publisher Confirms**  
   https://www.rabbitmq.com/docs/confirms  
   Validates that publisher confirms and consumer acknowledgements protect different distributed delivery boundaries and that both matter for data safety.

2. RabbitMQ — **Quorum Queues**  
   https://www.rabbitmq.com/docs/quorum-queues  
   Validates publisher-confirm/manual-ACK expectations for replicated critical queues; exact HA profile is defined in Doc 02/03.

3. Microsoft Azure Architecture Center — **Saga distributed transactions pattern**  
   https://learn.microsoft.com/en-us/azure/architecture/patterns/saga  
   Validates local transactions, compensation, orchestration and point-of-no-return/retryable transaction reasoning.

4. Microsoft Azure Architecture Center — **Compensating Transaction pattern**  
   https://learn.microsoft.com/en-us/azure/architecture/patterns/compensating-transaction  
   Validates that compensation is application-specific, eventually consistent, can itself fail and should be resumable/idempotent.

5. Stripe API — **Idempotent requests**  
   https://docs.stripe.com/api/idempotent_requests  
   Public production example of stable idempotency keys enabling safe retry after connection failure.

## Ride-hailing concurrency/domain relevance

6. Uber Engineering — **Fulfillment Platform Re-architecture**  
   https://www.uber.com/us/en/blog/fulfillment-platform-rearchitecture/  
   Publicly documents ride-hailing concurrent read-modify-write cases such as Driver going offline while matching tries to link a trip offer.

## Projection/location primitives

7. Redis — **GEOSEARCH**  
   https://redis.io/docs/latest/commands/geosearch/  
   Validates radius/box geospatial candidate query capability.

8. Redis — **Functions**  
   https://redis.io/docs/latest/develop/programmability/functions-intro/  
   Validates that short server-side functions execute atomically; Doc 02 decides whether/how to use this for projection guards.

## Mobile process recovery

9. Android Developers — **Save UI states**  
   https://developer.android.com/topic/libraries/architecture/saving-states  
   Validates that ViewModel survives configuration changes but not system-initiated process death, and that saved/persistent state has different roles.

---

# 21. Freeze checklist for Doc 01

Before promoting this document to **ACCEPTED/FROZEN**:

- [ ] Doc 00 P0/P1 scope is consistent with all states and invariants here.
- [ ] No P0 flow in Doc 00 lacks an authority owner.
- [ ] `RHI-001..031` are contiguous and uniquely owned/provable.
- [ ] `RHL-001..006` have a corresponding verification strategy in Doc 03.
- [ ] Driver FSM agrees with actual Driver domain design.
- [ ] Trip FSM includes `RECOVERING` and current PickupChallenge semantics.
- [ ] MatchingRound/Attempt semantics preserve same `reservationId` through UNKNOWN.
- [ ] Progressive-stage rule contains no hidden “skip unresolved” path.
- [ ] Ride Rescue never creates a second Trip/Fare.
- [ ] Old Driver/round/challenge stale actions are explicitly rejected/no-op.
- [ ] Payment point-of-no-return semantics agree with Trip completion.
- [ ] Notification/realtime cannot mutate business authority.
- [ ] Android process-death contract stores identity, not business truth.
- [ ] Doc 02 implements every contract without introducing a competing authority.
- [ ] Doc 03 proves each critical invariant at the correct boundary.
- [ ] No text claims exactly-once transport or global message ordering.
- [ ] No clear Pickup PIN/secret/precise-location logging is required by evidence design.
- [ ] Cross-course reuse/provenance is absent from the correctness narrative and belongs only to Doc 04.

> **North star:** every critical command must answer four questions:  
> **Who owns the truth? What stable identity survives retry? What happens if the outcome is unknown? Which invariant proves the final state is safe?**
