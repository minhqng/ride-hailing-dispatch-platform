# RIDE-HAILING MOBILE — TEAM EXECUTION PLAN

> **Document:** `docs/04-team-execution-plan.md`  
> **Type:** Cross-course Team Execution Plan / Delivery Governance / 16-week Master Plan  
> **Status:** **PROPOSED FREEZE v1.0 — REVIEW CANDIDATE**  
> **Baseline date:** 2026-09-26  
> **Parents:** `00-product-scope-flows.md`, `01-trip-matching-safety-contract.md`, `02-architecture-engineering.md`, `03-verification-demo.md`  
> **Downstream:** individual member playbooks `05A..05D`  
> **Team:** 4 Mobile members; 3 of them concurrently execute DS03  
> **Planning horizon:** 16 weeks  
> **Source of truth for:** team ownership, shared-core/reuse execution model, week/phase sequencing, cross-course dependency rules, handoffs, issue/PR governance, capacity accounting, release gates, escalation and scope protection  
> **Not source of truth for:** product semantics, invariant meaning, architecture contracts, exact implementation schema, exact test behavior; those remain owned by Docs 00–03 and executable source  
> **Change policy:** changes to weekly sequencing, ownership, issue classification or handoff MAY update this file without changing 00–03; changes to product/authority/correctness/architecture MUST update the owning upstream document first.

> **Execution thesis.** The project does **not** maintain two duplicate ride-hailing backends. Three members build a **canonical Shared Ride-Hailing Core** that simultaneously satisfies DS03 and serves as the backend foundation of Mobile. Work is performed once, reviewed once, merged once and then consumed by both courses. Divergence occurs only where the academic goals genuinely differ: Android/mobile behavior, Mobile-specific product extensions, DS-specific reliability/performance evidence, packaging and reporting.

> **Accounting thesis.** Shared work has **one physical effort cost** but can create value/evidence for both courses. Do not double-count the same 9 physical hours as 9 DS hours + 9 Mobile hours when reasoning about human capacity.

---

# 0. Executive execution model

## 0.1 Four work modes

Every issue/task MUST be classified as exactly one execution mode.

### `SHARED-CORE`

One physical artifact serves both DS03 and Mobile.

Examples:

- Trip FSM / FareSnapshot;
- Driver FSM / reservation/OCC;
- MatchingRound / MatchingAttempt;
- Redis GEO projection;
- Payment idempotency;
- RabbitMQ envelope/topology;
- Transactional Outbox;
- persisted Saga;
- stable identities / UNKNOWN reconciliation;
- common fault harness;
- common observability;
- shared backend API contracts.

Rules:

- one canonical issue;
- one canonical branch/PR;
- one implementation;
- one final backend artifact;
- evidence may be referenced by both projects where relevant;
- Mobile MUST NOT create a duplicate implementation.

### `MOBILE-EXTEND`

A Mobile requirement extends the Shared Core while preserving its base authority/correctness model.

Examples:

- Progressive Matching S0/S1/S2 product policy if DS baseline is simpler;
- Ride Rescue;
- PickupChallenge / Pickup PIN;
- mobile-facing active-trip/recovery query refinement;
- FCM notification projection;
- Mobile debug/demo projection fields.

Rules:

- extension may live in canonical backend;
- it MUST NOT weaken DS03 invariants;
- if DS03 has already frozen a submission tag, Mobile may continue from that tag/mainline;
- semantic changes still require 00–02 review.

### `MOBILE-ONLY`

Android or Mobile-specific engineering.

Examples:

- Compose screens;
- navigation;
- map adapter;
- permission UX;
- foreground location service;
- FCM client;
- DataStore recovery markers;
- process-death recovery;
- adaptive/edge-to-edge/predictive-back behavior;
- accessibility;
- Macrobenchmark/Baseline Profile;
- Mobile APK/demo/report.

### `DS-ONLY`

Work required by DS03 but not a Mobile dependency.

Examples may include:

- DS03-specific rubric evidence;
- final RabbitMQ HA validation campaign;
- DS03-only optional P1 experiment;
- DS03-specific report packaging.

Mobile records these only when they consume capacity or block a shared owner. They are not Mobile deliverables.

---

## 0.2 No hard “fork week”

The plans do **not** use this mental model:

```text
W1..Wx: DS == Mobile
after Wx: totally separate
```

The correct model is gradual divergence:

```text
                         ┌──────── DS-only validation/report
                         │
Canonical Shared Core ───┼──────── shared backend evolution
                         │
                         └──────── Mobile extensions + Android
```

Expected overlap pattern for A/B/C:

| Phase | Shared proportion of A/B/C work | Interpretation |
|---|---:|---|
| W1–W4 | very high | almost every backend artifact is useful to both |
| W5–W6 | high | authoritative core + first real Mobile integration |
| W7–W10 | medium-high | messaging/reliability still shared; Mobile integration grows |
| W11–W13 | medium | shared fault harness/evidence + Mobile signature extensions |
| W14 | lower | DS HA/perf validation vs Mobile platform hardening |
| W15–W16 | low | same frozen core, separate packaging/report/defense |

These are planning heuristics, not timesheet percentages.

---

## 0.3 Direction of dependency

Non-negotiable dependency direction:

```text
DS03 Shared Core
       ↓
Mobile consumes/extends
```

Not:

```text
DS03 Core ← blocked by Android UI
```

Therefore:

1. DS03 core gates MUST remain achievable without Mobile UI.
2. Mobile may depend on Shared Core.
3. Mobile-specific extension MUST NOT become a prerequisite for DS03 P0 unless DS03 plan is explicitly revised.
4. Android failure MUST NOT block proving DS03 backend correctness.
5. DS03 optional P1 MUST NOT block Mobile P0.

---

# 1. Team role model

## 1.1 Member A — Trip / Rider / Workflow

### Shared Core ownership

- Trip Service;
- Trip FSM;
- FareSnapshot;
- CreateRide idempotency;
- current assignment reference;
- Trip Outbox;
- persisted Saga;
- cancellation/compensation semantics;
- point-of-no-return behavior.

### Mobile visible ownership

**Rider & Trip Experience**

- Rider booking integration;
- matching/assigned/live Trip state mapping;
- Rider recovery UI/state;
- Rider side of Ride Rescue;
- Rider Pickup PIN display;
- Activity/Trip detail integration.

### Must review

- B: Driver reservation/current-round result contract;
- C: Payment/Saga operation semantics;
- D: Rider/Driver screen state matching authoritative Trip state.

### Defense anchor

> same Trip identity and legal lifecycle remain coherent through matching, cancellation, Rescue, payment and restart.

---

## 1.2 Member B — Driver Authority / Matching / Live Mobility

### Shared Core ownership

- Driver/Vehicle;
- Driver FSM;
- reservation/OCC/fencing;
- location ingest contract;
- Redis GEO projection;
- MatchingRound/Stage/Attempt;
- candidate discovery/ranking;
- UNKNOWN reservation reconciliation;
- concurrency/performance methodology.

### Mobile visible ownership

**Matching & Live Mobility**

- Progressive Matching semantics;
- matching-stage explanation/debug projection;
- Rider matching/live map data contract;
- stale/fresh location behavior;
- matching/performance experiment.

### Must review

- D: Driver online/location/FGS contract;
- A: current assignment/round;
- C: retry classification and messaging effects.

### Defense anchor

> stale discovery may be wrong without breaking safety because final reservation stays in Driver authority.

---

## 1.3 Member C — Payment / Messaging / Trust Platform

### Shared Core ownership

- Payment Simulator;
- operation-key idempotency;
- RabbitMQ topology/conventions;
- MessageEnvelope;
- dedup/retry/DLQ;
- Notification worker skeleton;
- OpenTelemetry;
- Docker Compose/shared infra;
- common fault injection mechanics.

### Mobile visible ownership

**Trust, Closure & App Platform**

- PickupChallenge security integration;
- notification delivery / FCM backend path;
- Payment/receipt projection;
- Activity closure data;
- Mobile-facing observability;
- release/CI/fault evidence integration.

### Must review

- A: Outbox/Saga;
- B: timeout/retry classification;
- D: FCM/deeplink and PIN secrecy.

### Defense anchor

> network/message delivery can repeat or become uncertain without producing duplicate business effects.

---

## 1.4 Member D — Driver & Android Platform

D is the fourth Mobile member and is **not dependent on owning a duplicate backend**.

### Mobile-only primary ownership

**Driver & Location Experience**

- Android project bootstrap;
- Compose design/system shell;
- role-aware navigation integration;
- Driver Home;
- permission UX;
- Go Online/Offline UI;
- location capture;
- foreground location service;
- Driver Offer/Accept/Reject;
- Pickup PIN entry;
- Start/Complete;
- Driver process recovery;
- API 36 platform/adaptive checks.

### Cross-cutting ownership

- Android integration conventions;
- DataStore recovery;
- map/provider adapter integration;
- device/emulator test setup;
- release APK;
- selected Android instrumentation.

### Must review

- B: Driver/location backend contract;
- A: Trip current-state mapping;
- C: notification/deeplink and security behavior.

### Defense anchor

> the Android Driver experience remains valid through permission/foreground-service/process lifecycle constraints without becoming business authority.

---

# 2. Contribution balance rule

The team does **not** force every member to write equal numbers of backend and Android lines.

Instead, every member must finish with:

1. one clear primary ownership;
2. one reviewer/cross-boundary responsibility;
3. at least one reviewer-visible Mobile contribution;
4. at least one executable proof/evidence artifact;
5. ability to explain one cross-cutting invariant outside their own vertical.

Minimum visible Mobile contribution:

| Member | Required visible Mobile contribution |
|---|---|
| A | Rider booking/live/recovery/Rescue/PIN-display path |
| B | matching-stage/live mobility/diagnostic experience or its direct mobile integration |
| C | notification/payment/receipt/trust integration |
| D | Driver/location/offer/PIN-entry/trip execution |

This prevents:

- D becoming “the only Android person”;
- B appearing backend-only in a Mobile defense;
- C becoming invisible infrastructure-only work;
- A owning only server state without Rider experience.

---

# 3. Capacity and accounting

## 3.1 Physical effort is counted once

Example:

```text
A spends 9 h implementing Trip CreateRide idempotency.
Artifact is required by DS03 and Mobile.

Physical effort = 9 h
DS03 value       = yes
Mobile value     = yes
Not 18 h.
```

## 3.2 Existing DS03 planning envelope

Current DS03 individual guides already plan approximately:

| Member | DS03 planned physical effort |
|---|---:|
| A | ~145 h |
| B | ~148 h |
| C | ~150 h |

These are existing semester workloads, not “free capacity”.

## 3.3 Mobile incremental envelope

To avoid pretending A/B/C have a second full 16-week capacity block, Mobile-specific incremental work should be bounded.

Recommended planning envelope before individual 05 files:

| Member | Existing shared/DS03 effort | Mobile-specific incremental target | Approx. physical semester envelope |
|---|---:|---:|---:|
| A | ~145 h | **25–35 h** | ~170–180 h |
| B | ~148 h | **25–35 h** | ~173–183 h |
| C | ~150 h | **25–35 h** | ~175–185 h |
| D | — | **150–165 h** | ~150–165 h |

This is a planning envelope, not grading weight.

The individual 05 files will provide actual week estimates.

## 3.4 Incremental-budget priority

A/B/C Mobile-specific time is spent in this order:

1. required Mobile-facing integration of owned backend;
2. signature extensions: Progressive policy / Rescue / PIN;
3. flagship Mobile tests/evidence;
4. reviewer handoff to D;
5. only then P1 polish.

It is **not** spent rewriting Shared Core.

## 3.5 Weekly overload rule

For A/B/C:

- ordinary physical target: ~9–11 focused h/week;
- a DS-heavy week already at ≥11 h SHOULD receive ≤2 h extra Mobile-specific work unless the next week is deliberately reduced;
- two consecutive weeks above ~12–13 h require replanning;
- Mobile P1 is always first cut.

For D:

- ordinary target: ~9–11 h/week;
- integration-heavy weeks may rise temporarily;
- D MUST NOT compensate for blocked backend by building fake permanent local business logic.

---

# 4. Repository and source-lineage strategy

## 4.1 Canonical implementation

Preferred:

```text
ride-hailing/
├─ android/
└─ backend/
```

or equivalent repositories with exactly **one canonical backend lineage**.

Do not maintain:

```text
ds03-backend/
mobile-backend-copy/
```

with parallel fixes.

## 4.2 Branch model

Recommended:

```text
main                 protected canonical integration
feature/<issue-id>   short-lived work
release/ds03-*       only if needed for stabilization
release/mobile-*     only if needed for stabilization
```

Avoid long-lived DS-vs-Mobile forks unless semantics actually diverge.

## 4.3 Tags / immutable checkpoints

Suggested logical checkpoints:

```text
shared-g0-foundation
shared-m0-one-ride
shared-core-v1
ds03-rc
ds03-final
mobile-rc
mobile-final
```

Exact names may change.

Purpose:

- mark a known reusable baseline;
- allow DS03 submission to remain frozen while Mobile continues;
- avoid copying the backend.

## 4.4 Branch protection

Protect canonical integration/release branches with:

- pull request review;
- required status checks;
- conversation resolution where useful;
- no casual force-push/deletion.

GitHub supports required PR reviews and required status checks on protected branches; the plan uses these to enforce second review on invariant-critical changes.

---

# 5. Issue and project tracking

## 5.1 One issue for one physical shared task

Bad:

```text
DS issue #31: Implement Driver OCC
Mobile issue #84: Implement Driver OCC
```

when they refer to the same code.

Good:

```text
#31 [SHARED-CORE] Implement Driver OCC
course-impact: ds03,mobile
```

Mobile-specific integration is a separate child issue only when work is actually separate.

## 5.2 Required issue fields

Each nontrivial issue SHOULD contain:

```text
Week
Owner
Reviewer
Mode:
  SHARED-CORE | MOBILE-EXTEND | MOBILE-ONLY | DS-ONLY

Course impact:
  DS03 | Mobile | Both

Parent capability
Priority:
  P0 | P1 | P2

Estimate(h)
Actual(h)

Affected:
  RHI-*
  RHL-*
  ARCH-RH-*

Test IDs
Evidence
Blocked by
Gate
```

## 5.3 Labels

Recommended:

```text
mode:shared-core
mode:mobile-extend
mode:mobile-only
mode:ds-only

area:trip
area:driver
area:matching
area:payment
area:messaging
area:android
area:location
area:verification

owner:a
owner:b
owner:c
owner:d

priority:p0
priority:p1
```

## 5.4 Parent/sub-issue hierarchy

Use a parent issue per phase/capability:

```text
[M1] Progressive Matching
  ├─ Shared Matching policy
  ├─ Rider stage UI
  ├─ Driver offer integration
  └─ M1 verification
```

GitHub sub-issues support issue hierarchies and progress aggregation, which is appropriate for this level of planning.

## 5.5 Dependencies

Use explicit `blocked by / blocking` relationships.

Example:

```text
MOBILE-ONLY Driver Offer UI
blocked by
SHARED-CORE current-offer API contract
```

GitHub issue dependencies support this relationship directly.

Do not represent blockers only in chat/private notes.

---

# 6. Phase strategy

## Phase A — W1–W4: Shared-first Foundation

Goal:

- A/B/C perform essentially the same physical work already planned in DS03;
- D builds the Android shell in parallel;
- no duplicate backend work;
- contracts become usable by Android.

Exit:

- backend services/infra reproducibly boot;
- Android app boots;
- auth/role baseline exists;
- Trip/Driver/Payment authoritative skeleton exists;
- Android can call at least one real backend path.

## Phase B — W5–W8: Core Ride + Explainable Matching

Goal:

- keep A/B/C backend work highly shared;
- connect Android to the real authoritative core;
- reach M0 then M1;
- Mobile-specific incremental work remains bounded.

Exit:

- real Rider↔Driver ride skeleton;
- Driver location path;
- real offer/accept;
- deterministic Progressive Matching;
- notification/refetch first pass;
- no fake local assignment.

## Phase C — W9–W10: Durable Shared Core

Goal:

- prioritize Outbox/Saga/reliable messaging;
- do not overload A/B/C with large new Mobile backend features;
- D and Mobile integration work continue around stable contracts.

Exit:

- shared durable workflow is strong enough for Rescue/PIN extensions;
- Payment/Trip closure works;
- process/recovery plumbing exists.

## Phase D — W11–W13: Controlled Divergence + Signature Mobile

Goal:

- DS03 runs deterministic fault/observability work;
- Mobile adds Ride Rescue + Pickup PIN + process-death proof;
- reuse shared fault harness and observability;
- finish M2.

Exit:

- signature Mobile functionality and resilience proven;
- old/stale assignment paths safe;
- Android lifecycle proof green.

## Phase E — W14–W16: Separate Validation / Packaging / Defense

Goal:

- DS03 performs its final reliability/performance/HA evidence;
- Mobile performs Android 16/accessibility/performance/release hardening;
- same core remains frozen;
- reports/demos package separately.

---

# 7. Sixteen-week master plan

---

## Week 1 — Understand the system once

### A — `SHARED-CORE`

Execute the same physical DS03 A Week-1 package:

- Trip authority;
- Trip FSM/invariants;
- local safety vs eventual consistency;
- A/B/C responsibility walkthrough.

Mobile value:

- Rider Trip state source;
- booking/live/recovery mapping;
- future Rescue/PIN placement.

### B — `SHARED-CORE`

Execute the same DS03 B Week-1 package:

- Driver authority;
- Redis vs authority;
- reservation fencing;
- Driver legal transition model.

Mobile value:

- Driver Online/Offer contract;
- map marker trust boundary;
- location/matching state consumed by Android.

### C — `SHARED-CORE`

Execute the same DS03 C Week-1 package:

- Payment semantics;
- ACK vs confirm;
- at-least-once mental model;
- observability ≠ recovery.

Mobile value:

- Payment/notification semantics;
- future FCM/refetch;
- trustworthy demo/evidence.

### D — `MOBILE-ONLY`

Build:

- Android repo/modules;
- Kotlin/Compose baseline;
- app/theme shell;
- root navigation skeleton;
- CI compile/lint;
- emulator/device baseline.

### Team checkpoint

Produce one shared architecture walkthrough:

```text
Rider → Trip
Driver → Driver authority
Matching → Redis discovery + Driver reserve
Payment/MQ → C
Android → D + vertical owners
```

### Exit

- no disagreement on authority;
- Android project compiles;
- backend target architecture understood once, not re-researched four times.

---

## Week 2 — Freeze contracts + reproducible bootstrap

### A — `SHARED-CORE`

Same DS03 Week-2 physical package:

- Trip command/event contract;
- CreateRide idempotency;
- Saga operation identity;
- fencing inputs.

### B — `SHARED-CORE`

Same DS03 Week-2 physical package:

- Driver commands/results;
- location message fields;
- reservation identity;
- UNKNOWN/reconciliation semantics.

### C — `SHARED-CORE`

Same DS03 Week-2 physical package:

- Docker Compose core;
- health checks;
- Rabbit topology skeleton;
- message envelope;
- OTel bootstrap.

### D — `MOBILE-ONLY`

Build:

- four-module Android graph;
- DI composition root;
- auth screens/client stub;
- type-safe role navigation;
- design-system primitives;
- environment/base-URL configuration.

### Shared integration task

Create/version one API contract snapshot sufficient for Android stubs.

### Gate `G0 — Foundation`

Green when:

- `docker compose up`/equivalent reproducible;
- Android app builds;
- auth/role contract agreed;
- command/error/idempotency vocabulary frozen enough for implementation.

---

## Week 3 — Real service skeletons + Android integration skeleton

### A — `SHARED-CORE`

Same DS03:

- Trip Service project;
- owned PostgreSQL;
- migrations;
- Testcontainers harness;
- health endpoints.

### B — `SHARED-CORE`

Same DS03:

- Driver Service;
- Matching Service;
- Driver DB;
- Redis fixture/GEO roundtrip;
- deterministic seed utility.

### C — `SHARED-CORE`

Same DS03:

- Identity/security baseline;
- disposable Rabbit/PostgreSQL integration harness;
- DB credential isolation;
- config/secret validation.

### D — `MOBILE-ONLY`

Build:

- HTTP stack;
- auth repository;
- session storage;
- Rider Home;
- Driver Home;
- fake-to-real repository switching strategy;
- map/provider abstraction skeleton.

### A/B/C Mobile incremental

Maximum small integration duty:

- publish/verify DTO/API contract;
- review Android domain mapping;
- no second backend implementation.

### Exit

Android can authenticate against real backend or the final auth contract with minimal substitution.

---

## Week 4 — First real authorities

### A — `SHARED-CORE`

Same DS03:

- Trip FSM;
- FareSnapshot;
- CreateRide idempotency;
- real Trip persistence.

### B — `SHARED-CORE`

Same DS03:

- Driver FSM;
- location validation;
- Redis projection;
- stale event baseline.

### C — `SHARED-CORE`

Same DS03:

- Payment FSM;
- operation-key storage;
- deterministic provider skeleton;
- Notification worker skeleton.

### D — `MOBILE-ONLY`

Build:

- permission UX;
- Rider pickup/dropoff input;
- fare preview screen contract;
- Driver Go Online/Offline UI;
- foreground-location service skeleton;
- location source adapter.

### A — small Mobile integration

Bind Rider booking form to CreateRide contract.

### B — review

Review D location/online behavior against Driver authority.

### C — review

Review client error/Payment/notification model.

### Exit

- Rider can create a real Trip from Android or final integration fixture;
- Driver online path can reach real backend;
- Android still does not own authoritative state.

---

## Week 5 — Business skeleton + deterministic candidate pipeline

### A — `SHARED-CORE`

Same DS03:

- core Trip lifecycle methods;
- assignment references;
- accept/reject/cancel state rules.

### B — `SHARED-CORE`

Same DS03:

- Redis GEO query;
- freshness/status filter;
- deterministic candidate order;
- Matching attempt model.

### C — `SHARED-CORE`

Same DS03:

- Payment duplicate-safe Authorize/Capture/Void;
- outgoing Payment contract.

### D — `MOBILE-ONLY`

Build:

- Rider CreateRide→Matching transition;
- Driver online/location end-to-end;
- Offer UI shell;
- Driver status screen;
- activeTrip recovery marker first pass.

### Mobile integration objective

First backend↔Android vertical:

```text
Rider CreateRide
→ Matching starts
→ Driver candidate visible in backend
```

Do not require polished offer yet.

### Exit

- stable Trip ID travels end-to-end;
- fresh online Driver becomes candidate;
- deterministic candidate result observable.

---

## Week 6 — Authoritative reservation + One Ride

### A — `SHARED-CORE`

Same DS03:

- Trip assignment semantics compatible with Driver OCC;
- stale/current result guard;
- review contention evidence.

### B — `SHARED-CORE`

Same DS03:

- ReserveDriver OCC/conditional update;
- same-reservation retry;
- DB defense constraint;
- contention C01.

### C — `SHARED-CORE`

Same DS03:

- Payment concurrency/idempotency proof;
- timeout-after-effect/reconciliation.

### D — `MOBILE-ONLY`

Build:

- Offer refetch;
- Accept/Reject integration;
- current assigned Driver UI;
- Start/Complete shell;
- process-recovery routing baseline.

### A Mobile incremental

- Rider live assigned/accepted state mapping.

### B Mobile incremental

- expose simple stable Matching summary/assignment API fields.

### C Mobile incremental

- Payment status projection contract for Android.

### Gate `M0 — One Ride`

Must demonstrate with real backend:

```text
Rider Create
→ Driver online/location
→ deterministic candidate/reservation
→ Driver Accept
→ readiness path
→ Start
→ Complete
→ Trip detail
```

Pickup PIN may still be stubbed/feature-gated at this exact gate if its Mobile extension is scheduled later; final M0 in Doc 03 becomes fully green once PIN is added before Core Gate.

### Capacity note

W6 is backend-heavy. No optional Mobile polish.

---

## Week 7 — Cancellation/fencing + Mobile offer experience

### A — `SHARED-CORE`

Continue canonical DS03 Week-7 package:

- cancellation decision table;
- exact guarded release;
- stale assignment/event handling.

### B — `SHARED-CORE`

Execute the canonical DS03 Driver/Matching Week-7 package:

- UNKNOWN/reconciliation/fencing/concurrency work according to DS guide;
- no Mobile fork of reservation behavior.

### C — `SHARED-CORE`

Execute DS03 reliability/messaging progression for this week.

### D — `MOBILE-ONLY`

Complete:

- Driver Offer/Accept/Reject UX;
- server-authoritative countdown behavior;
- Rider assigned Driver presentation;
- map marker vs canonical assignment separation.

### A/B/C Mobile incremental cap

Each ≤ ~2 h unless DS weekly load is light.

Focus on:

- API projection needed by Android;
- review;
- one integration test.

### Exit

A real Driver Offer can be accepted/rejected on device without client-side authority shortcuts.

---

## Week 8 — Messaging integration + Explainable Progressive Matching

### A — `SHARED-CORE`

Canonical DS03 Week-8 work:

- async Trip consumer;
- ACK-after-commit semantics;
- duplicate/stale handling.

### B — `SHARED-CORE / MOBILE-EXTEND`

Complete or extend staged policy:

```text
S0 → S1 → S2
```

with:

- persisted stage/attempt identity;
- stable ranking config;
- no advance on UNKNOWN;
- debug-safe stage summary.

If DS03 current policy already contains the necessary mechanism, this is mostly shared configuration/extension rather than rewrite.

### C — `SHARED-CORE`

Canonical messaging/topology work.

### C — small `MOBILE-EXTEND`

Start:

- Notification worker→FCM adapter or interface;
- resource-ID signal contract;
- no business truth in payload.

### D — `MOBILE-ONLY`

Build:

- Rider Matching screen stages;
- Driver notification→Offer refetch;
- live assignment map/status;
- notification/deeplink entry.

### Gate `M1 — Explainable Matching`

Green:

- S0/S1/S2 deterministic;
- stage snapshot persisted;
- UNKNOWN blocks next attempt/stage;
- Driver reserve still authoritative;
- Rider sees understandable search progress;
- Driver receives real offer.

---

## Week 9 — Protect the Outbox week

### A — `SHARED-CORE`

Canonical DS03 Week-9:

- Trip Transactional Outbox;
- relay;
- publisher confirms;
- producer crash recovery.

### B — `SHARED-CORE`

Canonical DS03 matching/reliability package.

### C — `SHARED-CORE`

Canonical Rabbit/dedup/retry/outbox support.

### Mobile rule

**No large new backend feature.**

This week exists to avoid turning Outbox correctness into rushed work.

### D — `MOBILE-ONLY`

Continue independently:

- process-death recovery on Rider;
- process-death recovery on Driver;
- Activity/Trip Detail shell;
- payment/receipt UI shell;
- PIN UI components without server authority implementation;
- Android instrumentation setup.

### A/B/C Mobile incremental

Review/projection only.

### Exit

- required shared integration events are on durable paths;
- Android can survive screen/process re-entry using stable IDs for already-supported states.

---

## Week 10 — Protect the Saga week + lifecycle closure

### A — `SHARED-CORE`

Canonical DS03 Week-10:

- persisted Saga;
- Payment authorization workflow;
- compensation;
- point-of-no-return;
- restart path.

### B — `SHARED-CORE`

Canonical DS03 current Driver/Matching/reconciliation work.

### C — `SHARED-CORE`

Canonical Payment/MQ/Saga-side work.

### D — `MOBILE-ONLY`

Finish supported base lifecycle:

- READY_TO_START rendering;
- Start/Complete device flow;
- Payment status;
- Receipt/Activity integration;
- notification→refetch.

### Mobile extension preparation

Team produces reviewed small design tickets for:

- Ride Rescue;
- PickupChallenge.

Do not rush implementation if shared Saga/Outbox gate is red.

### Gate `G1 — Durable Shared Core`

Green:

- Outbox crash window proven;
- duplicate/redelivery safe;
- Saga persists/restarts;
- Payment identity safe;
- baseline ride lifecycle closes.

> **Acceptance note (2026-10-28, `DEC-W10-G1`).** The gate text above is
> unchanged and remains an independent outstanding condition. A separate
> **W10 durable-core acceptance** checkpoint covers Outbox, deduplication,
> persisted Saga/restart, Payment identity, exact release and durable
> compensation. It is not G1 GREEN. The baseline lifecycle condition stays
> `NOT_PROVEN` because production Start remains fail-closed with
> `412 PICKUP_VERIFICATION_REQUIRED` until the W12 server-owned
> PickupChallenge exists. Full lifecycle closure and the real two-device run
> remain W12 exit obligations. See `docs/DECISION-LOG.md`.

---

## Week 11 — Ride Rescue implementation + deterministic fault harness

> **Eligibility note (2026-10-28, `DEC-W10-G1` + `DEC-W11-RESCUE-PAYMENT`).**
> Week 11 may start only after the W10 durable-core acceptance evidence is
> GREEN, the guarded HTTP release transport is correct, the W11 Saga/Payment
> rescue contract is documented, and no HIGH/BLOCKER remains in the shared
> runtime foundation. W11 covers pre-start Rescue only; it must not assume a
> positive Start, IN_PROGRESS, Complete, capture-after-ride, two-device
> lifecycle or a production G1 claim. Old Driver/round events cannot advance a
> replacement assignment.

### A — `SHARED-CORE + MOBILE-EXTEND`

DS side:

- deterministic Trip/Saga faultpoints according to canonical Week-11 package.

Mobile extension:

- add `RECOVERING` Trip workflow;
- preserve same Trip/Fare;
- exact old-assignment cleanup intent.

### B — `SHARED-CORE + MOBILE-EXTEND`

- support deterministic faultpoints for reservation/matching;
- implement/review replacement-round opening;
- ensure no new round before old cleanup is conclusive;
- old reservation/current round guards.

### C — `SHARED-CORE + MOBILE-EXTEND`

- reuse fault harness;
- Notification signal for recovery status;
- ensure retry/message behavior does not bypass Rescue fencing.

### D — `MOBILE-ONLY`

- Driver “Unable to pick up” action;
- Rider/Driver `RECOVERING` UI;
- same `tripId` route;
- old-assignment UI invalidation/refetch.

### Required proof

First automated/cross-system Rescue proof:

```text
Driver A current
→ Rescue
→ old cleanup conclusive
→ round++
→ Driver B
→ same Trip/Fare
```

### Scope rule

If DS fault week is overloaded, visual Rescue polish moves to W12; backend correctness does not.

---

## Week 12 — Pickup PIN + observability/core-gate alignment

### A — `SHARED-CORE + MOBILE-EXTEND`

- Trip current-assignment PickupChallenge;
- current challenge state;
- StartTrip guard;
- Rescue revocation semantics.

### B — reviewer

- verify challenge/current-assignment binding;
- stale old Driver cannot satisfy/start newer assignment.

### C — `SHARED-CORE + MOBILE-EXTEND`

- safe challenge verification storage/telemetry;
- no clear PIN in log/FCM/trace;
- notification/observability review;
- rate/attempt policy support.

### D — `MOBILE-ONLY`

- Rider PIN display;
- Driver numeric PIN entry;
- wrong/expired UI;
- StartTrip integration;
- process recovery around READY_TO_START.

### DS shared work

A/B/C still complete canonical DS Week-12 observability/core-release review.

### Exit

- current PIN gates StartTrip;
- old challenge after Rescue rejected;
- no clear secret in generic evidence path;
- the deferred `DEC-W10-G1` lifecycle condition is explicitly reopened and
  closed with a positive Start → IN_PROGRESS → Complete cross-service proof
  and a real two-device execution. W12 may not inherit a silent G1 GREEN.

---

## Week 13 — Mobile M2 resilience + DS performance support

### A — shared/per-course split

DS:

- support Trip correctness during performance campaign.

Mobile:

- Rider process-death tests;
- Ride Rescue final integration;
- final Trip state evidence.

### B

DS:

- performance experiment lead according to DS guide.

Mobile:

- nearest-only vs Progressive experiment;
- stale/fresh candidate evidence;
- Rescue old/new assignment race proof.

### C

DS:

- broker/consumer/perf telemetry support.

Mobile:

- notification-failure independence;
- PIN privacy scan;
- Payment/receipt fault result;
- evidence export integration.

### D — `MOBILE-ONLY`

- Android API 36 platform suite;
- FGS recovery;
- process-death instrumentation;
- adaptive/edge-to-edge;
- accessibility first pass.

### Gate `M2 — Resilience Proof`

Required:

- same-driver contention;
- UNKNOWN reserve;
- cancel-vs-reserve;
- stale release;
- projection/location reorder;
- duplicate/redelivery;
- Ride Rescue;
- stale old Driver;
- wrong/replay/superseded PIN;
- Rider/Driver process recovery;
- notification failure independence.

---

## Week 14 — Separate validation, shared core frozen

### A/B/C — DS emphasis

Execute mandatory DS03 final reliability/performance/HA validation.

Especially:

- RabbitMQ 3-node quorum validation;
- network/reconnect/backlog;
- invariant auditor;
- final shared-core regression.

### Mobile

Core backend feature freeze.

### D — Mobile emphasis

- API 36 regression;
- permission/FGS matrix;
- predictive back;
- edge-to-edge;
- large/resizable window;
- accessibility;
- final device setup.

### A/B/C Mobile contribution

- no new core feature;
- fix S0/S1 Mobile correctness only;
- finalize one Mobile evidence package each.

### Optional P1

Only if M2/Core Gate green:

- Macrobenchmark/Baseline Profile;
- limited polish;
- no large Safety Center/TripReport feature expansion.

---

## Week 15 — Separate release candidates

### Shared Core

Create/freeze a backend release candidate used by Mobile.

No architecture expansion.

### A

Mobile report/evidence:

- Rider/Trip/Rescue;
- same-Trip lifecycle diagram.

### B

Mobile report/evidence:

- Progressive Matching;
- authority vs Redis;
- experiment results.

### C

Mobile report/evidence:

- Payment/notification/reliable delivery;
- PIN trust/telemetry boundary.

### D

Mobile:

- APK release candidate;
- Android screenshots/device matrix;
- accessibility/platform evidence;
- demo reset/setup.

### Team

- clean bootstrap;
- full P0 regression;
- two-device demo rehearsal;
- evidence manifest;
- report diagrams checked against final code.

---

## Week 16 — Final tags and defense

### Shared

- no architecture changes;
- only release blockers;
- immutable backend checkpoint/tag.

### DS03

A/B/C perform DS03-specific final packaging/defense according to DS plan.

### Mobile

All four:

- final APK;
- deterministic reset;
- 2-device demo;
- signature fault scenes;
- oral drill;
- contribution/evidence table;
- final tag.

### Gate `M3 — Final`

Required:

```text
Open S0 = 0
Open S1 = 0
P0 regression green
critical flake = 0
demo reset repeatable
release artifact installable
evidence bundle complete
```

---

# 8. Shared-vs-diverged work matrix

| Capability | A | B | C | D | Mode |
|---|---|---|---|---|---|
| Trip FSM / Fare | primary | review | review | consume | SHARED-CORE |
| Driver FSM / OCC | review | primary | review | consume | SHARED-CORE |
| MatchingRound | review | primary | review | consume | SHARED-CORE |
| Redis GEO | — | primary | infra review | consume | SHARED-CORE |
| Payment idempotency | Saga review | review | primary | consume | SHARED-CORE |
| RabbitMQ/Envelope | consumer | consumer | primary | none | SHARED-CORE |
| Outbox | Trip primary | Driver/Matching integration | broker reviewer | none | SHARED-CORE |
| Saga | primary | reservation reviewer | payment reviewer | consume | SHARED-CORE |
| Progressive S0/S1/S2 | Rider mapping | primary | telemetry | UI consume | SHARED / MOBILE-EXTEND |
| Ride Rescue | Trip primary | cleanup/rematch primary | delivery/recovery | Driver UX | MOBILE-EXTEND |
| Pickup PIN | Trip challenge | stale-driver review | security/trust | Driver entry/platform | MOBILE-EXTEND |
| Rider Android | primary vertical | support | support | platform support | MOBILE-ONLY |
| Driver Android | Trip contract | backend reviewer | notification | **primary** | MOBILE-ONLY |
| FGS location | — | backend contract | — | **primary** | MOBILE-ONLY |
| FCM/deeplink | Rider consume | offer consume | backend/trust | client/platform | MOBILE-EXTEND + ONLY |
| Process death | Rider primary | state review | recovery signal | Driver/platform primary | MOBILE-ONLY |
| API36/adaptive | support | support | support | primary | MOBILE-ONLY |
| Mobile perf | report support | matching perf | evidence support | Android benchmark | MOBILE-ONLY/P1 |
| DS HA campaign | review | review | primary | — | DS-ONLY/shared evidence |
| Final Mobile report | Trip section | Matching section | reliability/trust | Android/platform | MOBILE-ONLY packaging |

---

# 9. Critical dependency graph

```text
Contracts G0
   ↓
Trip / Driver / Payment authorities
   ↓
Driver location + Matching candidate projection
   ↓
OCC reservation
   ↓
M0 real ride
   ↓
Progressive Matching M1
   ↓
Outbox + reliable messaging
   ↓
Persisted Saga G1
   ↓
Ride Rescue + PickupChallenge
   ↓
M2 resilience
   ↓
Mobile release M3
```

Important blockers:

```text
Driver Android Offer
blocked by current-offer/current-assignment contract

Ride Rescue
blocked by exact guarded release + persisted Trip workflow

Pickup PIN
blocked by current assignment identity + StartTrip guard

Process-death proof
blocked by active-resource recovery API + DataStore marker

FCM correctness
blocked by canonical resource GET/refetch path

Mobile performance P1
blocked by Core Gate
```

---

# 10. Handoff contracts

## 10.1 A → D

A provides:

- TripSnapshot semantics;
- current state;
- assignment fields;
- recovery resource ID;
- Rider legal actions;
- Rescue/PIN states.

D must not infer new state.

## 10.2 B → D

B provides:

- Driver canonical states;
- location ingestion contract;
- current offer/assignment contract;
- stale/fresh rules;
- server expiry behavior.

D provides:

- platform permission/FGS behavior;
- device location metadata;
- lifecycle edge cases.

## 10.3 C → D

C provides:

- signal payload identity;
- FCM delivery contract;
- canonical error envelope;
- PIN telemetry restrictions.

D provides:

- notification entry behavior;
- process/background reality;
- logcat/privacy review.

## 10.4 A ↔ B

Must jointly review:

- current round;
- reservation identity;
- stale result;
- cancellation;
- Rescue cleanup;
- single Trip assignment.

## 10.5 A ↔ C

Must jointly review:

- Payment operation identities;
- Saga steps;
- Outbox;
- capture-after-completion;
- PIN challenge lifecycle.

## 10.6 B ↔ C

Must jointly review:

- timeout vs conflict;
- retry owner;
- Driver/Matching messaging;
- performance workload methodology.

---

# 11. Definition of Done by work mode

## 11.1 `SHARED-CORE` DoD

- one canonical implementation merged;
- relevant DS test/evidence green;
- Mobile consuming contract/API is documented or demonstrably compatible;
- no duplicate Mobile implementation exists;
- reviewer from the other boundary approves;
- stable identity/failure semantics preserved;
- issue records both course impacts;
- evidence link exists.

## 11.2 `MOBILE-EXTEND` DoD

- 00/01 semantics still satisfied;
- shared core regression green;
- extension does not make DS03 base invalid;
- Android/server integration test exists where relevant;
- one failure path tested;
- Mobile evidence captured.

## 11.3 `MOBILE-ONLY` DoD

- Android code merged;
- JVM/instrumented/platform test appropriate to feature;
- process/permission/platform behavior defined;
- no local authority shortcut;
- accessibility/unknown/error state included for P0 flow;
- backend contract consumed as documented.

## 11.4 `DS-ONLY` dependency Done

Mobile only requires:

- shared owner is no longer blocked;
- canonical shared artifact remains stable.

Mobile does not recreate DS-only evidence unless Mobile makes the same claim.

---

# 12. Review policy

Critical changes require a second reviewer.

| Change | Required second reviewer |
|---|---|
| Trip FSM/Saga | B or C |
| Driver OCC/release | A |
| Matching UNKNOWN/stage | A |
| Rabbit ACK/confirm/retry | A or B |
| Payment idempotency | A |
| Ride Rescue | A+B joint |
| PickupChallenge | A+C; B for stale assignment |
| Driver FGS/location | B + D |
| Process recovery | A/D or B/D depending role |
| FCM/deeplink | C+D |
| performance conclusion | B + one reviewer |
| security/privacy boundary | C + affected owner |

---

# 13. Weekly team operating cadence

## Monday / iteration start

1. verify previous gate;
2. classify issue mode;
3. confirm owner/reviewer;
4. confirm blocker relationships;
5. max 2 active engineering issues/person;
6. no P1 while P0 gate red.

## Midweek integration

30–45 minutes:

- only blockers/contracts;
- no status monologue;
- compare actual backend API with Android need;
- identify semantic drift immediately.

## End of week

Each member posts:

```text
Week:
Planned h / actual h:
Status: GREEN | YELLOW | RED

Completed:
Tests/evidence:
Shared artifact changes:
Mobile-only changes:
Blockers:
Next gate:
Scope cut if needed:
```

## Green/Yellow/Red

**GREEN**

- gate complete;
- no Critical/High owned defect.

**YELLOW**

- one key deliverable slips ≤1 week;
- blocker >2 days;
- estimate overrun >~50% on one critical issue.

**RED**

- invariant proof failing/flaky;
- shared core blocks both projects;
- release gate missed;
- environment not reproducible;
- member overloaded for two consecutive weeks;
- Mobile extension destabilizes DS frozen core.

RED action:

- stop P1;
- reduce active issues;
- protect the critical path;
- move optional UI/polish later;
- do not hide failure by weakening test.

---

# 14. Scope protection

If schedule is late, Mobile cuts in this order:

1. rating/review;
2. Trip recap analytics/polyline;
3. Safety Center polish/share;
4. map animation/advanced visual polish;
5. second vehicle type;
6. WebSocket polish;
7. external ETA/route;
8. optional benchmark breadth.

Never cut:

- Driver exclusivity;
- Trip single assignment;
- stable idempotency;
- UNKNOWN reconciliation;
- exact cleanup/fencing;
- process recovery;
- Ride Rescue stale-owner protection;
- Pickup PIN current-assignment guard;
- Driver FGS/permission correctness;
- notification→refetch trust boundary.

DS03 scope cuts remain governed by DS03 execution plan.

---

# 15. Cross-course drift rules

## 15.1 Implementation sequencing changes

Example:

```text
Outbox moves W9 → W8.
```

Update:

- 04;
- individual 05 guide;
- issue board.

Do **not** modify 00–03 if semantics unchanged.

## 15.2 Semantic change

Example:

```text
Ride Rescue allows 2 cycles instead of 1.
```

Update:

- 00 first;
- 01 correctness;
- 02 architecture if required;
- 03 proof;
- then 04.

## 15.3 DS-only semantic difference

If DS03 freezes a simpler baseline but Mobile extends it:

- preserve DS immutable tag;
- extension is `MOBILE-EXTEND`;
- no copy required;
- Mobile branch/mainline can continue;
- document backward compatibility.

---

# 16. Report/evidence ownership

## A

Own Mobile report material:

- Rider flow;
- Trip FSM;
- FareSnapshot;
- Rescue same-Trip semantics;
- Trip process recovery;
- Saga integration where relevant.

## B

Own:

- Driver authority;
- Redis projection;
- Progressive Matching;
- OCC/fencing;
- matching experiment;
- stale/UNKNOWN reasoning.

## C

Own:

- Payment;
- RabbitMQ/Outbox reliability explanation;
- notification;
- Pickup PIN trust/security;
- observability/fault tooling.

## D

Own:

- Android architecture implementation evidence;
- role navigation;
- permission/FGS;
- Driver UX;
- process death;
- API36/adaptive/accessibility;
- APK/release.

## Shared

- end-to-end system diagram;
- limitations;
- final demo;
- contribution matrix;
- final evidence manifest.

---

# 17. Demo ownership

Main happy/signature demo:

```text
A: Rider create / explain Trip
B: Progressive Matching
D: Driver Offer/Accept
A+D: Ride Rescue UI transition
C: trust/PIN semantics
D: PIN entry / Start / Complete
A: Activity/Receipt
```

Fault proof:

```text
B: contention or UNKNOWN reserve
A: cancel/Rescue final state
C: ACK/dedup or Payment failure
D: Android process death/FGS
```

Every member owns keyboard time during defense.

---

# 18. Risk register

## RISK-01 — A/B/C overloaded by two courses

**Probability:** high if Mobile is treated as a second greenfield backend.  
**Impact:** high.

Mitigation:

- shared physical artifacts;
- bounded incremental Mobile hours;
- protected W9/W10 shared-core weeks;
- P1 closed until core green.

## RISK-02 — D becomes sole Android bottleneck

Mitigation:

- each A/B/C owns visible Mobile vertical integration;
- D owns platform conventions, not every screen;
- common Compose patterns frozen early.

## RISK-03 — backend copy drift

Mitigation:

- one canonical lineage;
- no Mobile backend copy;
- tags/checkpoints;
- short-lived branches.

## RISK-04 — Mobile extension breaks DS03

Mitigation:

- immutable DS tag;
- backward-compatible extension;
- shared regression;
- second review.

## RISK-05 — double-counted effort creates false capacity

Mitigation:

- physical hours counted once;
- issue mode mandatory;
- shared work recorded with both course impacts.

## RISK-06 — too much Mobile work waits until late weeks

Mitigation:

- D works from W1;
- real Android↔backend integration starts W3–W4;
- M0 W6;
- M1 W8;
- only signature extensions wait for durable core.

## RISK-07 — shared work remains “backend-only” in Mobile defense

Mitigation:

- explicit Mobile visible ownership for A/B/C;
- two-device demonstration;
- Mobile-specific proof from Doc 03.

## RISK-08 — agent-generated code outruns team understanding

Mitigation:

- owner must explain authority/identity/failure window;
- second reviewer;
- test/evidence required;
- no merge solely because generated code compiles.

---

# 19. Tooling governance

## 19.1 GitHub issue relationships

The project may use:

- parent/sub-issues for milestone/capability hierarchy;
- issue dependencies for `blocked by`/`blocking`;
- labels/custom fields for mode/week/owner/gate.

GitHub currently supports sub-issue hierarchies and explicit issue dependencies.

## 19.2 Protected integration branch

Use required checks/reviews where repository plan supports them.

At minimum critical merge should require:

- build;
- fast tests;
- relevant integration check;
- reviewer approval.

## 19.3 Releases/tags

Tags/releases identify immutable checkpoints; they are preferred over copying source trees for the two submissions.

---

# 20. Individual playbooks to create next

These will be operational and subordinate to Docs 00–04.

```text
05A-member-a-rider-trip-workflow.md
05B-member-b-matching-live-mobility.md
05C-member-c-trust-closure-platform.md
05D-member-d-driver-location-android.md
```

Each individual file will contain:

- personal role contract;
- exact 16-week issue pack;
- weekly hour estimate;
- `SHARED-CORE / MOBILE-EXTEND / MOBILE-ONLY` labels;
- exact DS03 issue mapping for shared weeks;
- learning/research list;
- implementation order;
- owned tests/evidence;
- handoffs/reviews;
- GREEN/YELLOW/RED criteria;
- personal Definition of Done;
- defense pack.

For A/B/C, a shared week should say explicitly:

```text
Canonical physical work:
DS03 A/B/C Week N issue pack

Mobile consumption:
which Mobile capability/artifact uses it

Additional Mobile-specific work:
only the delta
```

This prevents two schedules from accidentally instructing the same person to implement the same mechanism twice.

---

# 21. External operational references

These references validate tooling/workflow capabilities, not project semantics.

1. GitHub Docs — **Adding sub-issues**  
   https://docs.github.com/en/issues/tracking-your-work-with-issues/using-issues/adding-sub-issues  
   Supports hierarchical issue decomposition and project progress.

2. GitHub Docs — **Creating issue dependencies**  
   https://docs.github.com/en/issues/tracking-your-work-with-issues/using-issues/creating-issue-dependencies  
   Supports explicit `blocked by` / `blocking` work relationships.

3. GitHub Docs — **About protected branches**  
   https://docs.github.com/en/repositories/configuring-branches-and-merges-in-your-repository/managing-protected-branches/about-protected-branches  
   Supports required reviews/status checks and protects integration branches.

4. GitHub Docs — **Status checks**  
   https://docs.github.com/en/pull-requests/reference/status-checks  
   Supports CI results as merge conditions.

Operational references do not override Docs 00–03.

---

# 22. Freeze checklist for Doc 04

Before promoting to **ACCEPTED/FROZEN**:

- [ ] A/B/C shared work is not duplicated in Mobile backlog;
- [ ] D has a full 16-week Mobile path from W1, not “wait for backend”;
- [ ] every task can be classified into one of four modes;
- [ ] one physical shared task has one canonical issue/PR;
- [ ] capacity accounting counts shared physical effort once;
- [ ] A/B/C incremental Mobile envelope is realistic;
- [ ] each member has a visible Mobile contribution;
- [ ] Mobile does not block DS03 core gates;
- [ ] Mobile-EXTEND cannot silently alter DS03 frozen semantics;
- [ ] W9/W10 protect Outbox/Saga correctness from feature overload;
- [ ] M0/M1/M2/M3 align with Doc 03;
- [ ] Ride Rescue starts only after required cleanup/Saga mechanisms exist;
- [ ] Pickup PIN binds to current assignment;
- [ ] P1 is closed before Core Gate;
- [ ] branch/tag strategy avoids backend copies;
- [ ] blockers are represented in issue relationships;
- [ ] individual 05 playbooks can derive from this file without inventing ownership;
- [ ] report packaging remains separate even when implementation is shared.

> **One-sentence team rule:**  
> **Build every shared backend mechanism once, make its authority and proof strong enough for both courses, then spend Mobile-only capacity on the things that only a real Android ride-hailing product can demonstrate.**
