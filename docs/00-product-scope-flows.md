# RIDE-HAILING MOBILE — PRODUCT SCOPE & BUSINESS FLOWS

> **Document:** `docs/00-product-scope-flows.md`  
> **Type:** Product Scope + Business Flow Baseline / Internal PRD-RFC  
> **Status:** **PROPOSED FREEZE v1.1 — REVIEW CANDIDATE**  
> **Baseline date:** 2026-09-26  
> **Platform:** Android / Kotlin / Jetpack Compose · one APK · two roles: **Rider + Driver**  
> **Team / horizon:** **4 members · 16 weeks**  
> **System scope:** Android application + API Gateway + Identity + Driver/Vehicle/Location + Trip/Booking/Saga + Matching + Payment Simulator + Notification + PostgreSQL + Redis GEO + RabbitMQ + observability/test infrastructure  
> **Source of truth for:** product thesis, committed scope, actor/authority boundaries, canonical user-visible flows, Progressive Matching product semantics, Ride Rescue, Verified Pickup PIN, failure UX, P0/P1/P2 boundaries, scope cuts and product milestones  
> **Not source of truth for:** exact dependency versions, package/class layout, endpoint paths/DTOs, SQL schema, queue/routing-key names, exact ranking coefficients, CI commands or test implementation  
> **Downstream:** `01-trip-matching-safety-contract.md` → `02-architecture-engineering.md` → `03-verification-demo.md` → `04-team-execution-plan.md`  
> **Change policy:** a change to committed scope, authority, hero flow, Trip/Matching semantics, P0/P1 boundary or product-level invariant requires a reviewed Decision Log entry before or together with implementation.

> **Normative language.** `MUST/BẮT BUỘC`, `MUST NOT/KHÔNG ĐƯỢC`, `SHOULD/NÊN`, `MAY/CÓ THỂ` are internal engineering requirements.

> **Standalone specification rule.** This document specifies the Mobile project as a complete, self-contained system from problem statement to target behavior. It does not encode implementation provenance or cross-course reuse history. Reuse, sequencing and per-member execution belong to `04-team-execution-plan.md`; the architecture/report must remain understandable without that execution history.

> **Product thesis.** The project does **not** maximize Grab/Uber feature breadth. It optimizes the intersection  
> **Mobile Depth × Two-sided Interaction × Explainable Allocation × Distributed Correctness × Demonstrability**.  
> A successful demo must show not only that a ride can be booked, but that the same logical ride remains coherent when drivers move, requests race, matching expands, a remote outcome becomes uncertain, events arrive late/duplicate, an assigned driver fails before pickup, and an Android process is destroyed.

---

# 0. Executive baseline

## 0.1 One-sentence system definition

> **A two-sided Android ride-hailing application in which Rider and Driver complete a realistic ride lifecycle through progressive driver allocation, recoverable assignment, verified pickup and server-authoritative state, while the system remains explainably correct under concurrency, stale location, duplicate delivery, timeout/unknown outcomes, service interruption and Android process death.**

## 0.2 Why this is not a CRUD “Grab clone”

A shallow student ride-hailing project often stops at:

`pickup → destination → create booking → choose/random driver → show map → completed`

That proves UI plumbing, not ride-hailing orchestration.

This project deliberately includes failure and coordination boundaries that occur naturally in a two-sided mobility system:

- Driver location is moving telemetry and can become stale.
- Several riders can concurrently compete for the same available driver.
- Candidate discovery is not the same as authoritative reservation.
- A reserve request can time out **after** the Driver service committed.
- Driver offer reject/expiry requires exact reservation cleanup.
- Rider cancellation can race with an in-flight reservation.
- A driver who already accepted may become unable to pick up.
- An old driver/assignment must not regain authority after replacement.
- Pickup identity can require a trip-scoped verification step.
- Notifications/realtime signals can be late, missing or duplicated.
- Android activities/processes are ephemeral and may be recreated.
- A physical trip completion cannot be “rolled back” because a later payment capture fails.

The project therefore treats **correct state ownership and recovery** as product behavior, not backend-only implementation detail.

## 0.3 Sweet-spot statement

The project is intentionally positioned between two bad extremes:

| Extreme | Why rejected |
|---|---|
| **Too shallow:** CRUD booking + random/nearest driver + static map | insufficient mobile/distributed depth; little to prove under race/failure |
| **Too broad:** production clone with surge, pooling, KYC, real payment, full navigation, fraud, ML dispatch, CRM | impossible to finish and verify well in 4 members / 16 weeks |
| **Chosen sweet spot** | one complete two-sided ride lifecycle with a small set of high-ROI capabilities that are visible on mobile and deep in system semantics |

The selected signature is:

> **Progressive Matching + Ride Rescue + Verified Pickup PIN + Foreground Driver Location + Process Recovery + Distributed Failure Proof**

Each signature feature must buy more than visual novelty: it must create a meaningful state transition, concurrency/recovery question, measurable behavior or mobile-platform challenge.

---

# 1. Research-backed product positioning

## 1.1 Commercial ride-hailing core versus course-scale target

Commercial ride-hailing products commonly expose a recognizable core journey:

1. passenger specifies pickup/destination;
2. price/estimate is shown;
3. system allocates a suitable driver;
4. rider sees driver/vehicle and pickup progress;
5. driver and rider coordinate pickup;
6. trip starts, progresses and completes;
7. payment/receipt/history close the lifecycle;
8. safety and support functions surround the trip.

The project preserves this **domain identity**. It intentionally does not preserve commercial breadth such as promotions, loyalty, multiple marketplace verticals, production navigation, fraud ML, dynamic marketplace pricing or full safety operations.

Public product/engineering references support this separation:

- Uber documents upfront pricing before ride request and a ride lifecycle centered on pickup, trip and payment.
- Uber's Verify Your Ride / Ride PIN requires an in-person code before a driver can start applicable trips.
- Grab describes matching as a marketplace allocation problem rather than a nearest-driver lookup.
- Grab's August 2026 explanation states that its production allocation evaluates **40+ real-time factors**, including ETA, preferences, fraud prevention, vehicle suitability and regional constraints.
- Uber Engineering publicly describes concurrent read-modify-write conflicts such as a driver going offline while matching tries to link a new trip.

**Project consequence:** production allocation is used as a realism benchmark, not as a scope target. P0 uses a deterministic, staged, explainable policy because it is testable, reproducible and sufficient to expose the important distributed boundaries.

## 1.2 Product differentiation

The project differentiates itself from a generic clone through five visible claims:

| Claim | Visible to reviewer | Technical depth underneath |
|---|---|---|
| **Two-sided real interaction** | Rider and Driver operate from separate sessions/devices | authority separation, offers, location, lifecycle guards |
| **Explainable Progressive Matching** | Rider sees search progression; Driver receives actual offers | GEO read model, freshness, deterministic ranking, durable attempts |
| **Ride Rescue** | same ride recovers from an accepted driver becoming unavailable | fenced cleanup, superseded assignment, new matching round, Saga/workflow |
| **Verified Pickup PIN** | Rider shows PIN; Driver must verify before StartTrip | assignment-bound challenge, replay/expiry/replacement protection |
| **Resilience as UX** | app/network/service interruption does not create a second ride or corrupt state | idempotency, unknown-outcome reconciliation, authoritative refetch, process recovery |

## 1.3 Product research questions

The report and evaluation can be organized around these questions:

**RQ1 — Mobile orchestration**  
How can one Android application support two distinct Rider/Driver journeys, long-lived location/trip sessions and process recreation without storing server business truth locally?

**RQ2 — Allocation**  
How can a course-scale matching policy be progressive and explainable while preserving deterministic behavior and not confusing stale candidate discovery with assignment authority?

**RQ3 — Distributed correctness**  
How can the system preserve exclusive Driver assignment and single Trip assignment when requests race, messages duplicate/reorder and a network timeout makes the remote result unknown?

**RQ4 — Recovery**  
How can an already-assigned ride recover to a replacement Driver without creating a second Trip, changing the frozen fare or allowing stale old-driver actions?

**RQ5 — Trust at pickup**  
How can pickup verification remain simple enough for a mobile course project while still being bound to the current assignment and resistant to stale/replayed credentials?

**RQ6 — Demonstrability**  
Can the design produce short, deterministic scenarios in which reviewers can observe both product behavior and the invariant that protects it?

## 1.4 Quality goals

| ID | Goal | Product-level acceptance signal |
|---|---|---|
| **Q1 — Functional completeness** | one realistic ride can be completed end-to-end | Rider request → Driver → verified pickup → completion → receipt/history |
| **Q2 — Mobile depth** | Android lifecycle/location/permissions/state restoration are real concerns, not decorative UI | Driver foreground location, role graphs, process death/refetch, notification/deeplink |
| **Q3 — Assignment correctness** | concurrency never creates two valid active owners | one Driver ≤ one active trip; one Trip ≤ one active assignment |
| **Q4 — Recoverability** | interruption or partial failure does not silently lose the logical ride | stable identity + durable backend workflow + authoritative refetch |
| **Q5 — Explainability** | reviewer can understand why a Driver was tried and why a workflow waited/recovered | stage/status/timeline + debug evidence |
| **Q6 — Reproducibility** | important scenarios are deterministic and repeatable | fixed fixture/seed/config + final-state assertions |
| **Q7 — Scope discipline** | core is polished before optional breadth | P1 closed until Core Gate is green |

---

# 2. Actors, authority and trust boundary

## 2.1 Actors

### Rider

Rider can:

- authenticate and enter Rider mode;
- choose pickup and destination;
- view a fare preview;
- create/cancel one active ride;
- observe matching/assignment/pickup/trip states;
- see current assigned Driver/vehicle safe fields;
- view the current Pickup PIN challenge;
- recover the active ride after app/process recreation;
- view completed/cancelled activity and receipt/payment status.

Rider cannot authoritatively:

- select the winning Driver;
- mark a Driver as reserved;
- set Trip state directly;
- claim payment succeeded;
- mark pickup verified;
- force a new ride when a previous create outcome is still unknown.

### Driver

Driver can:

- authenticate and enter Driver mode;
- grant/deny location permission through normal Android permission UX;
- go online/offline subject to backend validation;
- publish location samples while an eligible online session is active;
- receive and open an offer;
- accept/reject an offer;
- report inability to pick up before trip start when policy permits;
- enter the Rider's Pickup PIN;
- start/complete the assigned Trip when backend preconditions are satisfied.

Driver cannot authoritatively:

- overwrite Driver status locally;
- release arbitrary reservations;
- choose a Trip by editing route/deeplink data;
- start a Trip without the current accepted assignment and pickup verification;
- continue an old assignment after Ride Rescue supersedes it.

## 2.2 System authorities

| Data / decision | Authority | Android responsibility |
|---|---|---|
| Account / role | Identity | authenticate, render role-specific graph |
| Pickup/dropoff intent | Rider input + server validation | collect input |
| FareSnapshot | Trip/Pricing policy inside committed backend design | render |
| Driver OFFLINE/AVAILABLE/RESERVED/ON_TRIP | Driver Service | send intent, render canonical result |
| Latest accepted location sample | Driver-side ingest policy | capture/submit telemetry |
| Candidate discovery projection | Matching read model / Redis GEO | render derived map only |
| Candidate ranking/stage | Matching Service | render search status |
| Reservation result | Driver Service | never infer from map/notification |
| Trip lifecycle | Trip Service | issue commands + render/refetch |
| MatchingRound progress | Matching Service | render product-level stage/status |
| Ride Rescue orchestration | Trip workflow + Driver/Matching owners | render RECOVERING and current assignment |
| PickupChallenge | Trip Service | Rider displays; Driver submits |
| Payment authorize/capture/void | Payment Service + Trip Saga intent | render projected status |
| Notification delivery | Notification/FCM | treat as signal |
| UI/navigation/transient state | Android | own locally |
| Recovery marker (`activeTripId`, safe IDs) | Android local persistence | use only to refetch authority |

## 2.3 System context

```text
┌──────────────────────────────────────────────────────────────┐
│                    ANDROID APP — ONE APK                    │
│                                                              │
│  Rider graph                         Driver graph             │
│  Booking / Matching / Live Trip      Online / Offer / Trip    │
│  PIN display / Activity              Location / PIN entry     │
│                                                              │
│  Compose · ViewModel · StateFlow · recovery IDs · maps       │
└──────────────────────────┬───────────────────────────────────┘
                           │ HTTPS/JSON/JWT
                           │ notification/realtime signals
                           ▼
                    ┌──────────────┐
                    │ API Gateway  │
                    └──────┬───────┘
                           │
       ┌───────────────────┼─────────────────────────────┐
       ▼                   ▼                 ▼           ▼
   Identity             Driver             Trip      Matching
                           │                 │           │
                           │                 │           ├─ Redis GEO
                           │                 │           └─ MatchingRound
                           │                 │
                           │                 └─ Saga / Outbox
                           │
                           └─ Driver reservation authority

                           Trip / Saga
                               │
                               ▼
                        Payment Simulator

      Cross-service commands/events: RabbitMQ + Outbox + dedup
      Signals: Notification worker / FCM / optional realtime
      Evidence: traces + logs + metrics + deterministic faults
```

## 2.4 Trust model

The following are **inputs/signals**, not business truth:

- Android navigation arguments;
- deep links;
- notification payloads;
- realtime payloads;
- map markers;
- GPS samples;
- local device clock;
- Driver offer countdown displayed locally;
- cached screen state;
- recovered Android process memory;
- network exception/timeout itself.

A business transition MUST be validated by the owning authority.

## 2.5 Consistency model at product level

The system intentionally mixes consistency models:

- **Strong/local consistency** inside one authoritative service transaction.
- **Eventual consistency** across services and projections.
- **Stale-tolerant discovery** for Redis/map candidate data.
- **Strong safety requirement** for final Driver reservation and Trip assignment.
- **At-least-once transport assumption** for asynchronous delivery.
- **No global event ordering assumption.**
- **Authoritative refetch** whenever a mobile signal may be stale or incomplete.

This means temporary UI uncertainty is acceptable; silent invariant violation is not.

---

# 3. Scope selection and ROI

## 3.1 Selection rule

A capability belongs in P0 only when it satisfies at least two of the following and does not endanger completion:

1. essential to recognizable ride-hailing lifecycle;
2. materially deepens Android/mobile engineering;
3. materially deepens distributed correctness;
4. creates a short, visible demo scenario;
5. enables a measurable experiment;
6. reuses a shared system mechanism rather than adding an unrelated platform.

## 3.2 P0 — must ship

### Product core

- Identity / Rider / Driver role.
- Rider pickup + destination selection.
- Fare preview / frozen FareSnapshot.
- One active ride per Rider.
- Driver online/offline.
- Driver foreground location session while online/eligible.
- Progressive Matching.
- Driver offer / accept / reject / server expiry.
- Assigned Rider live state.
- **Ride Rescue / pre-pickup assignment recovery.**
- **Verified Pickup PIN.**
- StartTrip / IN_PROGRESS / CompleteTrip.
- Payment Simulator authorize/capture/receipt state.
- Activity / Trip Detail.
- Notification signal → open/refetch.
- Android process-death/recreation recovery.

### Correctness/resilience core

- exclusive Driver reservation;
- single active Trip assignment;
- stable idempotency/business identities;
- UNKNOWN outcome reconciliation;
- cancel-vs-reserve cleanup;
- stale location/state protection;
- duplicate/out-of-order safety;
- terminal-state monotonicity;
- exact fenced compensation/release;
- Ride Rescue stale-old-driver protection;
- PIN wrong/expired/replayed/superseded protection;
- service/process restart recovery;
- deterministic fault/demo fixtures.

## 3.3 P1 — only after Core Gate

Ordered by expected ROI:

1. **Mobile performance evidence:** Macrobenchmark + app Baseline Profile for critical user journeys.
2. **Adaptive/large-screen polish beyond minimum correctness.**
3. Safety Center Lite / share-trip reference with constrained, expiring safe data.
4. Trip recap/polyline summary.
5. Realtime/WebSocket polish where it improves UX but does not replace refetch.
6. Optional route/ETA provider enrichment.
7. Rating UI that is not used in P0 matching.
8. Additional vehicle type.
9. Selective experimental comparison whose result is reportable and does not alter core semantics.

## 3.4 P2 / future work

- surge/dynamic marketplace pricing;
- ML/RL learned dispatch;
- demand forecasting;
- scheduled rides;
- pooling/shared rides;
- multi-stop;
- real card/bank payment;
- promotion/voucher/loyalty;
- masked calling/chat platform;
- full driver KYC/compliance;
- fraud/risk scoring platform;
- production turn-by-turn navigation;
- advanced cancellation-fee/refund policy;
- full safety operations / emergency dispatch integration;
- admin BI/CRM;
- Kubernetes/service mesh/multi-region;
- custom consensus/leader-election system.

## 3.5 Feature ROI matrix

`ROI` here is a project-planning judgement, not an academic measurement. It combines mobile depth, distributed depth, demo clarity and incremental scope.

| Capability | Mobile depth | Distributed depth | Demo clarity | Incremental effort | Decision |
|---|---:|---:|---:|---:|---|
| Two-device Rider ↔ Driver lifecycle | very high | high | very high | high | **P0** |
| Driver foreground location | very high | medium | very high | high | **P0** |
| Process-death + authoritative refetch | very high | high | very high | medium | **P0** |
| Progressive Matching | high | very high | very high | medium-high | **P0** |
| Ride Rescue | high | very high | very high | high | **P0** |
| Verified Pickup PIN | high | high | very high | medium | **P0** |
| Notification → refetch | high | high | high | medium | **P0** |
| Payment Simulator + receipt | medium | high | medium | low-medium | **P0, thin UX** |
| Activity / Trip Detail | medium | low | medium | low | **P0** |
| Baseline Profile / Macrobenchmark | very high engineering value | low | medium | medium | **P1 first** |
| Safety Center Lite | medium | low | high | medium-high | P1 |
| WebSocket polish | medium-high | medium | high | high | P1 |
| Trip recap / analytics | medium | low | medium | medium | P1 |
| Production ETA/navigation | medium | low | high | very high | P2 |
| ML matching | low mobile value | research-heavy | high | very high | P2 |
| Kubernetes | almost none for Mobile | platform-heavy | low | very high | P2 |

## 3.6 Hard product limits

P0 freezes these limits to preserve depth:

- one active ride per Rider;
- one active vehicle per Driver baseline;
- one Driver ≤ one active reservation/trip;
- one Trip ≤ one active assignment;
- one city/demo map region;
- one vehicle type is sufficient for P0; second type is P1;
- deterministic/simple fare model; no surge;
- payment is simulated;
- one Ride Rescue cycle maximum per Trip in P0;
- Rescue is only pre-`IN_PROGRESS`;
- no mid-trip Driver handover;
- realtime channel is optional for UX; refetch/polling remains a correctness path;
- route/ETA may use deterministic distance/ETA proxy;
- Safety Center, if implemented, is a course feature and does not claim real emergency integration.

## 3.7 Scope-cut order

If delivery health becomes Yellow/Red, cut in this order:

1. rating/review;
2. Trip recap analytics/polyline;
3. Safety Center polish/share page;
4. route animation/advanced map polish;
5. second vehicle type;
6. WebSocket/realtime polish → retain notification/refetch/polling;
7. external ETA/route provider → deterministic proxy;
8. optional performance comparisons beyond the minimum selected experiment.

**Never cut before release:**

- Driver exclusivity;
- Trip single assignment;
- stable idempotency identities;
- UNKNOWN-outcome reconciliation;
- progressive-stage safety;
- exact cancellation/compensation cleanup;
- terminal monotonicity;
- process recovery;
- current-assignment Pickup PIN guard;
- stale old-driver protection after Ride Rescue.

---

# 4. Canonical lifecycle and business flows

## 4.1 End-to-end lifecycle

```text
RIDER
  │
  ├─ authenticate
  ├─ choose pickup + destination
  ├─ receive fare preview
  └─ CreateRide(idempotencyKey)
          │
          ▼
       MATCHING
          │
          ├─ S0: narrow search
          ├─ S1: expand search
          └─ S2: final bounded expansion
          │
          ▼
  Driver authoritative reservation
          │
          ▼
      DRIVER OFFER
      ├─ reject/expire → guarded cleanup → matching continues
      └─ accept
          │
          ▼
    DRIVER_ACCEPTED
          │
          ├─ driver unavailable before pickup
          │      └─ RIDE RESCUE
          │          ├─ same tripId / fare
          │          ├─ revoke old challenge
          │          ├─ fenced old reservation cleanup
          │          └─ new matchingRound
          │
          ▼
   payment authorization policy
          │
          ▼
     READY_TO_START
          │
          ├─ Rider displays current Pickup PIN
          ├─ Driver submits PIN
          └─ server verifies current assignment
          │
          ▼
       IN_PROGRESS
          │
          ▼
        COMPLETED
          │
          ├─ payment capture / forward recovery
          └─ Activity / Receipt
```

At every long-lived state, Android may be killed/recreated and must recover from stable resource identity + authoritative state.

## 4.2 Authentication and role bootstrap

```text
Open App
  ↓
Login / Register
  ↓
authoritative profile + role
  ├─ RIDER  → Rider Home
  └─ DRIVER → Driver Home
                ↓
              fetch current Driver state
```

Rules:

- role is server-derived, not an unrestricted local toggle;
- Driver-only operations require backend authorization;
- logout clears session and invalid local recovery metadata for that account;
- logout does not mutate Trip/Driver business state implicitly.

## 4.3 Rider booking and fare preview

```text
Rider Home
  ↓
select pickup
  ↓
select destination
  ↓
preview fare / summary
  ↓
CreateRide(stable idempotency key)
```

Product requirements:

- pickup/destination input is validated server-side;
- fare preview must clearly distinguish estimate/policy from any later unsupported production-style adjustments;
- after the project-defined freeze point, `FareSnapshot` is the canonical fare basis for the Trip;
- duplicate CreateRide caused by retry must resolve to the same logical Trip;
- a timeout after create is **not** permission to silently create a new ride.

Unknown create outcome UI:

> “Đang kiểm tra trạng thái chuyến hiện tại…”

not:

> “Tạo chuyến thất bại — tạo lại chuyến mới.”

## 4.4 Driver go-online and location

```text
Driver Home
  ↓
location permission + device location enabled
  ↓
Go Online
  ↓
Driver authority validates state
  ↓
AVAILABLE
  ↓
user-visible foreground online/location session
  ↓
LocationUpdate(messageId, capturedAt, sequence/session metadata)
  ↓
server validates
  ↓
Matching projection eventually refreshes
```

Product rules:

- location collection is active only under explicit online/active policy;
- the Android app must not silently claim tracking if the platform does not allow the required foreground location execution;
- permission denial must have a clear, non-crashing fallback;
- a fresh GPS sample does not make a RESERVED/ON_TRIP Driver AVAILABLE;
- stale samples must not win simply because a marker is still rendered;
- Driver's backend state, not the presence of an Android service, is the authority for availability.

### Android 2026 platform implication

The target design must respect current Android rules:

- location foreground services require the correct foreground-service type and permissions;
- background starts are restricted;
- while-in-use location permission creates additional constraints on when a location foreground service may be created;
- the product flow should therefore start/resume the online tracking session from a valid user-visible state when required, and expose recovery/resume UI rather than pretending tracking is active.

Exact manifest/service implementation belongs to Doc 02.

## 4.5 Progressive Matching

### 4.5.1 Product goal

Progressive Matching is not “AI dispatch.” It is a deterministic, versioned, course-scale allocation policy designed to show:

- candidate eligibility;
- location freshness;
- staged search expansion;
- explainable ordering;
- authoritative reservation;
- bounded attempts;
- restart/recovery safety;
- trade-off between proximity and candidate availability.

### 4.5.2 Separation of discovery and authority

```text
Redis/GEO candidate view
      ↓
eligible candidate list
      ↓
deterministic ranking
      ↓
try candidate
      ↓
Driver Service ReserveDriver
      ↓
authoritative success / conflict / unknown
```

A map marker or Redis result is never an assignment.

### 4.5.3 Eligibility before ranking

A candidate must satisfy the project policy before scoring:

```text
derived Driver status == AVAILABLE
AND accepted location is fresh enough
AND inside current stage search area
AND compatible vehicle/capability
AND not already conclusively rejected in this round
```

Ranking cannot override eligibility.

### 4.5.4 Stage model

P0 has three monotonic stages:

- **S0 — precision-first:** narrow area / small candidate budget;
- **S1 — balanced expansion:** wider area / more candidates;
- **S2 — bounded final expansion:** final configured course-scale search.

Exact radius, budgets and coefficients are runtime/versioned configuration, not immutable product facts.

Stage transition rule:

```text
S0 attempts all conclusive
  → S1

S1 attempts all conclusive
  → S2

S2 attempts all conclusive
  → NO_DRIVER
```

Forbidden:

```text
S0 contains UNKNOWN attempt
  → S1
```

### 4.5.5 Ranking dimensions

P0 ranking MAY combine a small deterministic set such as:

- distance;
- ETA proxy if available;
- location freshness penalty;
- bounded idle-time/fairness boost.

Exact weights are not a product requirement. They must be versioned and reproducible.

Not P0 ranking input:

- sensitive/demographic data;
- ML/RL model output;
- opaque acceptance-probability model;
- rating unless separately designed and verified;
- unversioned external signal that prevents deterministic replay.

### 4.5.6 Production benchmark and intentional simplification

Grab publicly describes a production allocation system considering **40+ real-time factors** beyond distance. This project deliberately does not compete with that breadth.

The academic value is instead:

> **same snapshot + same config → same ranking**,  
> while stale candidates, concurrent reservation and unknown outcomes remain safe.

This is a stronger course claim than a superficially “smart” but untestable ML dispatcher.

## 4.6 Driver offer, accept and reject

```text
reservation/offer signal
  ↓
Driver opens Offer
  ↓
authoritative offer refetch
  ↓
show safe pickup/destination/fare summary
  ↓
Accept | Reject | server expiry
```

Accept:

- validates current offer/assignment;
- validates assigned Driver actor;
- is idempotent for the same logical accepted state;
- does not create a second reservation.

Reject / expiry:

- does not locally set Driver AVAILABLE;
- produces an exact cleanup/release workflow;
- matching continues only after the policy knows it is safe to do so.

Local countdown is presentation only. Server expiry is authoritative.

## 4.7 Rider cancellation and cancel-vs-reserve

Normal cancellation:

```text
CancelTrip
  ↓
Trip validates legal pre-start state
  ↓
CANCELLED terminal
  ↓
cancel matching / release exact reservation if needed
  ↓
eventual cleanup
```

Race:

```text
Matching sends ReserveDriver(R1)
           │
           ├───────────────┐
           │               │
           │          Rider CancelTrip
           │               │
Driver may commit R1       │
           └───────────────┘
```

Required product outcome:

- Trip remains terminal `CANCELLED`;
- no new candidate is started after cancellation;
- in-flight/UNKNOWN reservation is reconciled;
- if a reservation actually committed, the exact `tripId + reservationId` is eventually released;
- late reservation evidence is cleanup evidence, not permission to reactivate the Trip.

## 4.8 Ride Rescue

### 4.8.1 Why Rescue is P0

Ride Rescue is chosen because one short visible flow demonstrates:

- persistent Trip identity;
- assignment replacement;
- exact compensation/fencing;
- stale event protection;
- rematching;
- mobile uncertainty/recovery;
- human-understandable product value.

### 4.8.2 Trigger

Only before physical trip start, typically from `DRIVER_ACCEPTED` or `READY_TO_START`.

Example trigger:

- current Driver reports unable to pick up;
- project-defined server rescue policy accepts the report.

### 4.8.3 Canonical flow

```text
DRIVER_ACCEPTED / READY_TO_START
  ↓
ReportUnableToPickup(current reservation)
  ↓
Trip validates actor + current assignment + pre-start state
  ↓
RECOVERING
  ↓
revoke current PickupChallenge
  ↓
guarded ReleaseDriver(old tripId + reservationId)
  ↓
if outcome UNKNOWN:
    reconcile SAME reservation
    remain RECOVERING
  ↓
cleanup becomes conclusive
  ↓
matchingRound += 1
  ↓
Trip returns MATCHING
  ↓
Progressive Matching
  ↓
replacement Driver
  ↓
new PickupChallenge
```

### 4.8.4 Rescue rules

- same `tripId`;
- same frozen `FareSnapshot` in P0;
- no second CreateRide;
- no replacement round while old reservation outcome is unresolved;
- old Driver/round becomes superseded;
- late old accept/start/reservation evidence cannot advance the Trip;
- current PIN challenge is revoked/rotated when assignment changes;
- payment operation identity must not duplicate a logical charge;
- P0 allows at most one rescue cycle;
- if rescue cannot find a replacement, terminate with an explicit cancellation reason.

## 4.9 Verified Pickup PIN

### 4.9.1 Product purpose

Pickup PIN is a small, high-ROI trust gate:

- clearly visible in a two-device demo;
- binds human pickup interaction to backend assignment;
- creates a meaningful stale/replay problem;
- does not require QR, biometrics or a production identity platform.

Uber publicly uses a similar product concept in applicable markets: a Rider receives a ride PIN and the Driver must enter it before the ride can start.

### 4.9.2 Flow

```text
current Trip + current assignment
  ↓
server creates short-lived PickupChallenge
  ↓
Rider receives/displays clear PIN over authenticated state
  ↓
human communicates PIN to Driver
  ↓
Driver submits tripId + challengeId + PIN
  ↓
server checks:
  assigned Driver actor
  current reservation/assignment
  challenge active
  challenge not expired
  PIN correct
  challenge not superseded/replayed
  ↓
VERIFIED
  ↓
StartTrip may pass remaining guards
```

### 4.9.3 PIN rules

- PIN is not an account credential;
- challenge is bound to current assignment/reservation;
- challenge is one-time/expiring;
- clear PIN must not appear in notifications, generic logs, traces or analytics;
- wrong attempts are bounded/rate-limited according to implementation policy;
- successful duplicate verification of the same current challenge may return canonical success;
- Rescue revokes the old challenge;
- old, wrong, expired, replayed or superseded challenge cannot StartTrip.

## 4.10 Ready-to-start, trip execution and completion

```text
DRIVER_ACCEPTED
  ↓
payment authorization policy satisfied
  ↓
READY_TO_START
  ↓
current Pickup PIN VERIFIED
  ↓
StartTrip
  ↓
IN_PROGRESS
  ↓
CompleteTrip
  ↓
COMPLETED
```

StartTrip requires:

- legal current Trip state;
- current assignment/reservation;
- authorized assigned Driver actor;
- payment authorization if enabled by baseline policy;
- current PickupChallenge verified.

Completion:

- is idempotent/guarded;
- marks physical Trip `COMPLETED`;
- triggers downstream Driver completion and payment capture intent;
- remains terminal even if notification or payment capture is delayed.

## 4.11 Payment Simulator

Payment is deliberately thin in UI but deep enough to preserve the distributed transaction story.

```text
Driver accepted
  ↓
AuthorizePayment(logical operation identity)
  ↓
AUTHORIZED | AUTH_FAILED | PENDING/UNKNOWN
  ↓
if authorized → Trip may reach READY_TO_START
  ↓
physical Trip completes
  ↓
CapturePayment
  ↓
CAPTURED | CAPTURE_PENDING | REQUIRES_REVIEW
```

Rules:

- Android never calls a payment provider simulator directly as authority;
- duplicate logical authorize/capture/void operation cannot create duplicate business effect;
- timeout does not imply provider failure;
- physical `COMPLETED` is not rolled back because capture later fails;
- post-completion capture failure is forward recovery / review.

## 4.12 Activity and Trip Detail

A Trip Detail view must be able to present user-safe data:

- Trip reference;
- pickup and destination;
- FareSnapshot;
- current/final Driver + vehicle safe fields;
- product-level timeline;
- start/completion/cancel timestamps;
- payment status;
- rescue/replacement result in user-friendly terms when applicable.

Debug/demo build MAY additionally expose:

- matching stage/round;
- correlation/trace reference;
- status version;
- masked/suffix reservation ID;
- fault scenario label.

Internal candidate scores, raw broker metadata and secrets do not belong in normal user UI.

## 4.13 Notification and realtime signal

Canonical rule:

```text
backend authoritative commit
  ↓
notification / realtime signal(resource ID)
  ↓
Android opens/reconciles resource
  ↓
authoritative refetch
  ↓
render canonical current state
```

Notification/realtime payload must not directly assert business truth such as:

- `paymentSuccess=true`;
- `tripCompleted=true`;
- authoritative assigned Driver;
- final fare;
- pickup verified.

A dropped notification may delay UX but cannot change the business outcome.

## 4.14 Process death and recovery

Long-lived mobile flows must survive Android process recreation.

```text
command accepted / active ride exists
  ↓
persist minimum safe recovery identity
  ↓
Android process is destroyed
  ↓
app reopens
  ↓
restore account/role + activeTripId marker
  ↓
GET canonical active resource
  ↓
render current state
```

Do not persist as independent truth:

- `driverAssigned=true`;
- `tripCompleted=true`;
- `pickupVerified=true`;
- `paymentCaptured=true`;
- current Driver availability;
- final fare detached from the canonical Trip snapshot.

Android guidance distinguishes transient saved UI state from persistent storage and notes that ViewModel alone does not survive system-initiated process death. The product therefore treats local persistence as a way to recover **identity/navigation intent**, not as a replacement for backend authority.

---

# 5. Distributed product semantics

Doc 01 owns exact invariant definitions. This section freezes the user-visible consequences.

## 5.1 Stable identity model

Important identities are deliberately separate:

| Identity | Purpose |
|---|---|
| `tripId` | one logical ride lifecycle |
| `matchingRound` | one durable allocation round for the Trip |
| `reservationId` | stable identity/fence for one Driver reservation attempt |
| CreateRide idempotency key | stable logical create operation |
| payment `operationKey` | stable logical authorize/capture/void effect |
| `pickupChallengeId` | current verification challenge |
| `messageId` | one logical integration message |
| `correlationId` | long-running diagnostic/business correlation |
| trace ID | observed execution trace, not business identity |

Rules:

- retry of the same logical side effect reuses its identity;
- `correlationId` does not replace `tripId` or `reservationId`;
- a new matching stage is not a new Trip;
- Ride Rescue is not a new Trip;
- a rotated PickupChallenge is a new challenge but the same Trip.

## 5.2 Unknown outcome

For a side-effecting network call:

```text
caller sends command
  ↓
timeout
```

The timeout can mean:

- request never reached server;
- request reached server but rolled back;
- server committed but response was lost;
- response is delayed beyond caller timeout.

Therefore:

> **TIMEOUT ≠ FAILED**  
> **TIMEOUT = UNKNOWN until reconciled**

Product consequence:

- show recovery/checking UI;
- reuse the same operation identity;
- query/reconcile existing resource;
- do not create an alternate Driver/Trip/payment effect until policy resolves the uncertainty.

## 5.3 Idempotency

User actions may be retried because of:

- double tap;
- network retry;
- Android recreation;
- client timeout;
- broker redelivery;
- service restart.

Same logical:

- CreateRide;
- Accept;
- StartTrip;
- CompleteTrip;
- ReserveDriver;
- Payment operation

must not create a second business effect.

“Button disabled” is not an idempotency guarantee.

## 5.4 Derived read models may be stale

Redis GEO, map marker and notification projection may be stale.

Safe degradation:

- stale Driver appears as candidate;
- authoritative reserve rejects;
- Matching tries another conclusive candidate.

Unsafe design:

- stale Redis state directly becomes assignment success.

## 5.5 Eventual cleanup

A pre-start cancellation/failure may require work after the Trip is already terminal.

Example:

```text
Trip = CANCELLED
Driver reservation = temporarily still RESERVED
  ↓ dependency recovers
guarded cleanup runs
  ↓
Driver becomes safely available
```

The product may show “cancelling/cleaning up” or canonical terminal state depending on UX policy, but backend cleanup must remain observable and exact.

## 5.6 No global ordering assumption

Late events must not “set status from payload” blindly.

Every consumer/owner evaluates:

- current authoritative state;
- logical identity;
- version/round/challenge/reservation;
- legality of requested transition.

This is why:

- old Driver cannot reclaim a rescued Trip;
- old location cannot replace a newer sample;
- old matching round cannot overwrite a newer round;
- duplicate completion cannot reopen the Trip.

## 5.7 Product invariant summary

The Mobile product depends on the following outcomes, formally enumerated as `RHI-*` in Doc 01:

- one Driver ≤ one active reservation/trip;
- one Trip ≤ one active assignment;
- only legal Driver/Trip state transitions;
- terminal Trip never regresses;
- release is fenced by exact reservation identity;
- duplicate logical operation creates ≤ one logical effect;
- candidate discovery never bypasses Driver authority;
- UNKNOWN reservation blocks next candidate;
- one matching round cannot create contradictory terminal outcomes;
- stale state/location projection cannot regress;
- stages progress monotonically and only when current attempts are conclusive;
- cancellation race cleans the exact reservation;
- mobile/FCM/realtime cannot mutate authority;
- process death recovers by stable ID + refetch;
- server, not local countdown, owns offer expiry;
- StartTrip requires current assignment + payment policy + current Pickup PIN verification;
- physical completion is terminal even if payment capture later fails;
- Ride Rescue preserves Trip/Fare and supersedes the old assignment safely;
- old/replayed Pickup PIN cannot start the Trip.

---

# 6. Mobile-first product constraints

## 6.1 Android architecture implication

Android's official architecture guidance emphasizes:

- separation of concerns;
- lifecycle-independent state ownership;
- single-activity/Compose-friendly navigation;
- stable data layers rather than Activity-owned application state.

This product therefore requires:

- screen state represented explicitly rather than inferred from individual composables;
- ViewModel/domain reducer/state holder separation from I/O;
- server resources represented as canonical snapshots;
- no critical business truth owned only by an Activity/Composable;
- process recreation treated as normal, testable behavior.

Exact module graph belongs to Doc 02.

## 6.2 Android 16 / API 36 baseline

As of the 2026 baseline, Android 16 / API 36 introduces platform expectations relevant to this project:

- edge-to-edge is the normal target behavior;
- predictive back is enabled by default for target API 36 apps;
- large-screen orientation/resizability restrictions are increasingly ignored, so UI state/layout must tolerate window changes;
- configuration/window recreation must not destroy the logical ride.

Product requirement:

> Core Rider/Driver state and navigation must remain understandable on ordinary phone layouts and must not corrupt the ride when configuration/window recreation occurs.

Full tablet/foldable visual optimization is not a P0 feature; **state correctness under adaptive/window changes is**.

## 6.3 Location is a product state, not just a permission dialog

Driver online/location UX must distinguish:

- permission missing;
- device location disabled;
- backend Driver OFFLINE;
- requested ONLINE but foreground tracking not yet active;
- AVAILABLE and publishing accepted samples;
- RESERVED / ON_TRIP;
- app/service recovering;
- server says online but platform requires user-visible resume action.

The UI must not show “online and tracking” solely because a local service object exists.

## 6.4 Saved state versus business state

Small transient UI values may use platform saved-state mechanisms.

Persistent local storage may keep:

- active Trip ID;
- role/account recovery metadata;
- safe UI preferences;
- non-secret last navigation/resource reference.

Backend remains source of truth for:

- assignment;
- Driver status;
- fare;
- payment;
- pickup verification;
- Trip terminal state.

## 6.5 Accessibility and state clarity

P0 requires:

- status conveyed with text/semantics, not only color;
- map not the only representation of Trip state;
- loading, matching, recovering, assigned, cancelled, completed states are distinguishable;
- Driver countdown has accessible text;
- permission denial has actionable explanation;
- fare/money is locale-formatted while canonical amount remains server data;
- reduced-motion/system animation preference is respected where practical;
- touch targets/content descriptions are appropriate for critical controls.

## 6.6 Performance as a later quality multiplier

After Core Gate, the preferred performance extension is:

- Macrobenchmark on one or two critical user journeys;
- app Baseline Profile generated from those journeys;
- before/after startup or relevant interaction measurements.

Android's official guidance recommends Baseline Profiles for critical Compose journeys and measurement via Macrobenchmark.

This is higher ROI for a Mobile course than adding another unrelated backend platform.

---

# 7. Security, privacy and safety baseline

## 7.1 Authentication and authorization

- authenticated requests use the project security baseline;
- Rider cannot execute Driver-only commands;
- Driver actions validate current assignment/actor;
- route/deeplink parameters are untrusted;
- local role UI never substitutes server authorization.

## 7.2 Location privacy

P0 location collection follows minimum-necessary behavior:

- only while Driver is explicitly online/active according to product policy;
- no background tracking when Driver is offline;
- samples contain only fields required by the course feature;
- logs/traces must not indiscriminately dump precise location;
- retention beyond functional/demo needs is not a product requirement.

## 7.3 Pickup PIN secrecy

Never place clear PIN in:

- generic logs;
- trace baggage;
- analytics;
- FCM payload;
- share-trip link;
- screenshots/evidence committed without masking.

The PIN is a short-lived trip challenge, not a long-term credential.

## 7.4 Safety Center boundary

Commercial ride-hailing systems have substantially broader safety operations: live sharing, incident management, monitoring, identity verification, emergency support and other controls.

This project does not claim equivalence.

If P1 Safety Center Lite is implemented:

- share only minimum safe trip information;
- use an expiring/scoped reference if backend sharing is built;
- system dialer/contact action may be used;
- any SOS action is explicitly a demo/support signal;
- no claim of direct emergency-dispatch integration.

---

# 8. Failure vocabulary and UX contract

The app must distinguish error classes because “retry” is not universally safe.

| Class | Meaning | Typical UI / action |
|---|---|---|
| **Validation** | request rejected before side effect | fix input |
| **Auth/Permission** | user/session/platform permission prevents action | reauth / grant / settings |
| **Conflict** | authoritative state changed | refresh and render current state |
| **Transient safe retry** | operation is defined as retry-safe with same identity | retry same logical operation |
| **Unknown** | side effect may have happened | reconcile/refetch existing resource |
| **Terminal business** | final legal outcome | show result / next journey |
| **Degraded signal** | notification/realtime/map update missing | canonical refetch/poll |
| **Recovering** | backend cleanup/workflow is progressing | wait + show current resource, do not create duplicate action |

Examples:

Bad:

> “Không kết nối được. Tạo chuyến mới?”

when CreateRide outcome is unknown.

Good:

> “Kết nối bị gián đoạn. Đang kiểm tra chuyến hiện tại.”

Bad:

> local Driver offer timer reaches zero → client sets Driver AVAILABLE.

Good:

> timer reaches zero → UI disables action/refetches; server owns expiry/cleanup.

---

# 9. Demonstration thesis and product milestones

Detailed test IDs/evidence belong to Doc 03. This file freezes what the milestones mean.

## M0 — One Ride

Minimum recognizable domain lifecycle:

- two accounts/roles;
- Rider pickup/destination + fare preview;
- Driver online/location;
- deterministic candidate matching;
- Driver offer + accept;
- Pickup PIN verification;
- StartTrip;
- CompleteTrip;
- Activity/Trip Detail.

## M1 — Explainable Matching

- S0/S1/S2 progression is visible/debuggable;
- same fixture/config produces same ranking;
- stale/ineligible candidates are filtered/rejected safely;
- reservation still passes through Driver authority;
- UNKNOWN attempt blocks next candidate/stage;
- matching restart does not silently invent a contradictory result.

## M2 — Resilience Proof

- 2+ requests compete for one Driver → one legal reservation;
- cancel races with reserve → terminal Trip + exact cleanup;
- reserve response is intentionally lost/timeout → same reservation reconciled;
- stale location does not become newest eligible signal;
- duplicate/out-of-order message does not regress state;
- service/workflow restart resumes from durable state;
- Ride Rescue replaces Driver while preserving same Trip/Fare;
- stale old Driver cannot accept/start afterward;
- wrong/expired/replayed/superseded PIN cannot StartTrip;
- Rider/Driver Android process recreation restores the current logical ride.

## M3 — Release

- clean documented bootstrap;
- installable release APK;
- deterministic fixture/reset;
- stable two-device demo;
- P0 regression green;
- accessibility/privacy/log review;
- evidence bundle and report diagrams match current implementation;
- no known Critical/High P0 correctness/security defect.

## Signature defense scenes

A strong final demonstration can be explained through six short scenes:

### Scene A — Complete ride
`Create → Progressive Matching → Accept → PIN → Start → Complete → Receipt`

### Scene B — Ride Rescue
`Driver A accepted → unable to pickup → same Trip recovers → Driver B replaces A`

### Scene C — Contention
`multiple riders/attempts → one Driver → exactly one reservation`

### Scene D — Unknown outcome
`Reserve commits / response withheld → Matching does not switch candidate → reconcile same reservationId`

### Scene E — Cancel race
`Rider cancellation races reserve → Trip terminal → exact eventual cleanup`

### Scene F — Android process death
`kill app during active flow → reopen → same tripId → canonical current state`

These scenes together demonstrate product breadth, Android depth and distributed correctness without adding low-ROI commercial features.

---

# 10. Product decisions and rejected alternatives

| ID | Decision | Rationale |
|---|---|---|
| **P-D01** | one APK with Rider + Driver role graphs | one codebase; still supports two-device demo and role-specific UX |
| **P-D02** | backend owners remain business authority | prevents mobile cache/signal from becoming correctness mechanism |
| **P-D03** | Progressive Matching is deterministic, not ML | reproducible, explainable, testable, appropriate for 16 weeks |
| **P-D04** | Redis/GEO is candidate read model only | stale discovery can reduce efficiency but must not violate exclusivity |
| **P-D05** | timeout on side effect means UNKNOWN | avoids second reservation/payment/ride caused by false failure assumption |
| **P-D06** | server-authoritative offer expiry | device clock/countdown cannot own reservation cleanup |
| **P-D07** | Ride Rescue is P0 | high visible and distributed ROI; same Trip recovery is a signature capability |
| **P-D08** | Rescue keeps `tripId` + FareSnapshot | replacement is assignment recovery, not a second purchase/ride |
| **P-D09** | P0 Rescue maximum = 1 cycle | preserves demo depth without unbounded workflow complexity |
| **P-D10** | Pickup PIN is P0 and assignment-bound | strong two-device trust demo with bounded implementation effort |
| **P-D11** | PIN rather than QR/biometrics | smaller dependency surface; same stale/replay correctness story |
| **P-D12** | notifications/realtime are signals | correctness survives missed/duplicate delivery |
| **P-D13** | Android persists recovery identity, not business truth | process death recovery without offline split-brain state |
| **P-D14** | Payment is simulated | keeps Saga/idempotency/closure without regulated/financial integration |
| **P-D15** | simple fare, no surge | fare breadth has lower ROI than assignment/recovery |
| **P-D16** | no production routing/ETA baseline | avoids external API complexity dominating project thesis |
| **P-D17** | Safety Center is P1 | commercially realistic but lower academic ROI than core recovery/trust |
| **P-D18** | performance proof preferred over extra CRUD P1 | stronger Mobile-engineering evidence |
| **P-D19** | Android 16/API 36 behavior is a quality baseline | current platform behavior affects navigation, layout and lifecycle |
| **P-D20** | P1 remains closed until Core Gate | prevents attractive optional features from hiding correctness debt |

Rejected P0 alternatives:

- nearest-only allocation as the final signature;
- random Driver assignment;
- Redis/Redlock as final reservation authority;
- automatic creation of a new Trip after timeout;
- client-side rematch that bypasses cleanup;
- local `pickupVerified=true`;
- payment result from notification payload;
- real payment provider;
- ML ranking;
- full navigation;
- Kubernetes/service mesh as “novelty.”

---

# 11. Report-ready contribution framing

The project can later be written as five connected contributions rather than a feature list.

## Contribution C1 — Two-sided mobile orchestration

One Android codebase supports Rider and Driver experiences with:

- role-aware navigation/state;
- permission/location lifecycle;
- offer/pickup/trip execution;
- process-death recovery.

## Contribution C2 — Explainable progressive allocation

A deterministic staged matching policy:

- searches bounded candidate spaces;
- filters stale/ineligible projections;
- persists/represents attempt progress;
- separates discovery from authoritative reservation;
- exposes measurable and repeatable behavior.

## Contribution C3 — Correctness under distributed uncertainty

The system applies stable logical identities, guarded transitions and durable workflows so that:

- concurrent claims do not double-assign;
- timeout is reconciled instead of guessed;
- duplicate/stale delivery becomes safe;
- exact cleanup cannot corrupt newer state.

## Contribution C4 — Recoverable assignment + pickup trust

Ride Rescue and Verified Pickup PIN form one coherent story:

- replacement Driver does not create a second ride;
- old assignment becomes superseded;
- current pickup credential rotates with assignment;
- StartTrip is gated by the current verified context.

## Contribution C5 — Evidence-oriented engineering

Correctness claims are designed to be demonstrated through:

- deterministic fixtures;
- concurrency/fault injection;
- final-state assertions;
- mobile process recreation;
- traces/logs/metrics;
- measured performance only after core semantics are stable.

---

# 12. Documentation governance

Canonical specification:

```text
00-product-scope-flows.md
        ↓
01-trip-matching-safety-contract.md
        ↓
02-architecture-engineering.md
        ↓
03-verification-demo.md
        ↓
04-team-execution-plan.md
```

Ownership of truth:

- **00 — WHAT / WHY:** scope, product decisions, canonical flows, P0/P1/P2, user-visible failure semantics.
- **01 — CORRECTNESS CONTRACT:** identity, state machines, `RHI-*`, race, stale/duplicate/unknown/rescue/PIN rules.
- **02 — HOW:** Android modules/state architecture, API/data implementation boundaries, location/FGS, backend topology, messaging, security, observability.
- **03 — PROVE IT:** test layers, traceability, fault matrix, performance experiments, CI/release gates, demo/defense.
- **04 — EXECUTE:** 4-member ownership, week/phase sequencing, reuse/adapt/extend/new labels, dependencies, handoffs and capacity.

Executable sources of truth:

- dependency versions → build/version catalog;
- endpoint/message contracts → source/OpenAPI/contracts;
- database shape → migrations;
- broker topology → versioned config/code;
- ranking parameters → versioned config;
- CI → workflow files;
- test behavior → executable suites/scripts.

A document must not duplicate executable detail unless needed to explain a decision.

---

# 13. Glossary

| Term | Meaning |
|---|---|
| **Trip / Ride** | one logical ride lifecycle owned by Trip authority |
| **RideIntent / CreateRide** | Rider request that creates or returns the logical Trip |
| **FareSnapshot** | frozen fare data/value according to project policy |
| **Driver** | supply actor with authoritative availability/reservation/trip state |
| **Location sample** | device telemetry input; not assignment authority |
| **LocationProjection** | derived latest candidate state/location used by Matching |
| **MatchingRound** | durable allocation round for `(tripId, round)` |
| **MatchingStage** | S0/S1/S2 search stage within a round |
| **MatchingAttempt** | attempt to reserve one candidate using stable reservation identity |
| **Candidate** | Driver eligible for ranking; not yet assigned |
| **Reservation** | authoritative temporary Driver→Trip binding |
| **reservationId** | stable fencing identity for one reservation attempt |
| **Offer** | Driver-facing opportunity attached to the current assignment workflow |
| **Assignment** | Trip reference to the valid current Driver/reservation |
| **UNKNOWN** | caller lacks enough evidence to conclude whether side effect happened |
| **Reconciliation** | query/retry the same logical identity to determine actual outcome |
| **Idempotency** | repeated same logical operation creates at most one logical effect |
| **Ride Rescue** | pre-start assignment recovery preserving the same Trip/Fare |
| **Superseded assignment** | old Driver/round/challenge that can no longer advance the Trip |
| **PickupChallenge** | short-lived current-assignment PIN verification context |
| **Recovery marker** | safe Android-local resource ID used to refetch canonical state |
| **Outbox** | durable local intent to publish an integration message after committing business state |
| **Saga** | distributed workflow of local transactions plus compensation/forward recovery |
| **Authoritative refetch** | client reads current owner state instead of trusting a signal/cache |
| **P0** | committed release scope |
| **P1** | optional only after Core Gate |
| **P2** | future/out-of-scope baseline |

---

# 14. External validation references

These references validate current platform/product/design assumptions. They do **not** override project contracts.

## Android / Mobile

1. Android Developers — **Guide to app architecture**  
   https://developer.android.com/topic/architecture  
   Used for lifecycle-aware separation of concerns and avoiding UI components as durable application-state owners.

2. Android Developers — **Save UI states**  
   https://developer.android.com/topic/libraries/architecture/saving-states  
   Used to distinguish ViewModel, saved state and persistent storage under process death.

3. Android Developers — **Foreground service types — location**  
   https://developer.android.com/develop/background-work/services/fgs/service-types  
   Used for location FGS type/permission/runtime prerequisites.

4. Android Developers — **Restrictions on starting foreground services from the background**  
   https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start  
   Used for user-visible start/recovery constraints and while-in-use location behavior.

5. Android Developers — **Android 16 behavior changes for target API 36**  
   https://developer.android.com/about/versions/16/behavior-changes-16  
   Used for edge-to-edge, predictive back and adaptive/large-screen implications.

6. Android Developers — **Guide to app modularization**  
   https://developer.android.com/topic/modularization  
   Used to justify deliberate module granularity rather than excessive module count.

7. Android Developers — **Create Baseline Profiles / Macrobenchmark**  
   https://developer.android.com/topic/performance/baselineprofiles/create-baselineprofile  
   Used to prioritize measured critical-user-journey optimization as high-ROI P1 work.

## Ride-hailing domain / product realism

8. Grab — **Why Grab doesn’t always assign the nearest driver** (2026-08-21)  
   https://www.grab.com/inside-grab/stories/matching-driver-partners-and-riders-allocation/  
   Used to validate that real allocation extends far beyond nearest-distance matching and that project matching is intentionally course-scale.

9. Grab — **Marketplace Principles: Matching**  
   https://www.grab.com/inside-grab/marketplace-principles/matching/  
   Used as additional product-level allocation context.

10. Uber Help — **Verify Your Ride / Ride PIN**  
    https://help.uber.com/riders/article/what-is-verify-your-trip  
    Used to validate the real product relevance of an in-person pickup PIN gate.

11. Uber Engineering — **Fulfillment Platform Re-architecture**  
    https://www.uber.com/us/en/blog/fulfillment-platform-rearchitecture/  
    Used to validate domain relevance of concurrent Driver/Matching state changes and explicit fulfillment state ownership.

12. Grab — **Platform and Ride Safety**  
    https://www.grab.com/vn/sustainability/platform/safety/  
    Used to bound the gap between course-scale Safety Center and production safety operations.

## Distributed-systems mechanisms

13. RabbitMQ 4.3 — **Consumer Acknowledgements and Publisher Confirms**  
    https://www.rabbitmq.com/docs/confirms  
    Used to validate that publisher confirms and consumer ACKs cover different reliable-delivery boundaries.

14. Microsoft Azure Architecture Center — **Saga distributed transactions pattern**  
    https://learn.microsoft.com/en-us/azure/architecture/patterns/saga  
    Used to validate local-transaction + compensation/point-of-no-return framing.

15. Microsoft Azure Architecture Center — **Transactional Outbox**  
    https://learn.microsoft.com/en-us/azure/architecture/databases/guide/transactional-out-box-cosmos  
    Used for the dual-write rationale: commit business state and durable event intent together, relay later.

16. Redis — **GEOSEARCH**  
    https://redis.io/docs/latest/commands/geosearch/  
    Used to validate the candidate geospatial-query primitive; Redis remains a derived read model, not reservation authority.

---

# 15. Freeze checklist for Doc 00

Before promoting this document from **PROPOSED FREEZE** to **ACCEPTED/FROZEN**, verify:

- [ ] P0 feature list matches Doc 01 state/invariant model.
- [ ] Ride Rescue states/limits match Doc 01.
- [ ] Pickup PIN rules match `RHI-029/RHI-030`.
- [ ] Progressive S0/S1/S2 semantics match Doc 01 and do not hard-code conflicting config.
- [ ] Doc 02 implements Android 16/location/recovery obligations without changing product authority.
- [ ] Doc 03 has proof obligations for every “MUST” correctness claim that is externally observable.
- [ ] Safety Center remains P1.
- [ ] WebSocket/realtime remains UX optimization, not authority.
- [ ] No text claims production matching, fleet scale, full HA, real payment or real emergency integration.
- [ ] No execution/reuse provenance leaks into product architecture narrative; that belongs to Doc 04.
- [ ] Scope can be delivered by 4 members with a real integration reserve.
- [ ] Report chapters can derive problem, scope, flows, contribution and limitations from this document without inventing semantics.

> **North star:** ship the smallest ride-hailing product that still lets a reviewer see a real two-sided mobile journey **and** watch the system preserve its invariants when timing, location, network delivery, backend progress or the Android process becomes unreliable.
