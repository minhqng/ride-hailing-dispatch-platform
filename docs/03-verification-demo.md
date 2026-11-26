# RIDE-HAILING MOBILE — VERIFICATION, EVIDENCE & DEMO

> **Document:** `docs/03-verification-demo.md`  
> **Type:** Verification Strategy + Traceability + Fault/Concurrency Plan + Mobile QA + Performance Evaluation + Release Gates + Demo/Defense Runbook  
> **Status:** **PROPOSED FREEZE v1.1 — REVIEW CANDIDATE**  
> **Baseline date:** 2026-09-26  
> **Parents:** `00-product-scope-flows.md`, `01-trip-matching-safety-contract.md`, `02-architecture-engineering.md`  
> **Downstream:** `04-team-execution-plan.md`  
> **Source of truth for:** proof obligations, verification layers, `RHI-*`/`RHL-*`/`ARCH-RH-*` traceability, deterministic fixtures, Android tests, concurrency/fault scenarios, performance methodology, CI/release gates, evidence bundle, signature demo and defense runbook  
> **Not source of truth for:** product semantics, invariant meaning, runtime architecture decisions, per-member weekly assignment  
> **Change policy:** a change that weakens evidence for P0 behavior, removes coverage of a critical invariant, changes a release gate, or changes the experiment methodology requires review together with the parent contract/architecture documents.

> **Verification thesis.** The project is not considered proven because the app can book one ride once. It is proven when **the correct authority state and user-visible journey remain coherent under race, stale data, duplicate delivery, unknown remote outcome, service restart, broker/network disturbance and Android process recreation**.

> **Boundary rule.** Assertions must observe the boundary where the claim actually lives. A disabled Compose button does not prove Driver exclusivity. A mocked database does not prove OCC. A screenshot of a map does not prove process recovery. A trace without final-state assertions does not prove correctness.

> **Standalone evidence rule.** This file verifies the Mobile system as an independent system. Reuse/provenance only affects execution planning in Doc 04; it never substitutes for evidence that the final submitted Mobile build behaves according to Docs 00–02.

---

# 0. Executive verification baseline

## 0.1 Claims that must be proven

The final project must carry evidence for six connected claims:

```text
PRODUCT CLAIM
Rider + Driver complete a recognizable ride lifecycle
        ↓

MOBILE CLAIM
permissions, foreground location, navigation, lifecycle and process recovery work on Android
        ↓

MATCHING CLAIM
candidate discovery/ranking is deterministic, staged and restart-safe
        ↓

ASSIGNMENT CLAIM
race/timeout/stale state never creates an illegal Driver/Trip ownership state
        ↓

DISTRIBUTED CLAIM
duplicate/redelivery/restart/outage converge through durable intent + idempotency + reconciliation
        ↓

ENGINEERING CLAIM
results are reproducible, observable, measurable and explainable in defense
```

A feature without a proof path is not finished.

## 0.2 Evidence hierarchy

```text
                    ┌───────────────────────────┐
                    │ V7 — Final Defense Proof  │
                    └─────────────▲─────────────┘
                                  │
                    ┌─────────────┴─────────────┐
                    │ V6 — Cross-system E2E     │
                    │ devices + race + faults   │
                    └─────────────▲─────────────┘
                                  │
                 ┌────────────────┴────────────────┐
                 │ V5 — Android platform/system    │
                 │ UI · lifecycle · FGS · process  │
                 └────────────────▲────────────────┘
                                  │
              ┌───────────────────┴───────────────────┐
              │ V4 — API / messaging / workflow       │
              │ Outbox · dedup · ACK · Saga · auth    │
              └───────────────────▲───────────────────┘
                                  │
           ┌──────────────────────┴──────────────────────┐
           │ V3 — Real dependency integration            │
           │ PostgreSQL · Redis · RabbitMQ · Testcontainers│
           └──────────────────────▲──────────────────────┘
                                  │
          ┌───────────────────────┴───────────────────────┐
          │ V2 — Domain / reducer / ViewModel             │
          │ ranking · state · retry/error mapping         │
          └───────────────────────▲───────────────────────┘
                                  │
              ┌───────────────────┴───────────────────┐
              │ V1 — Contract/static architecture     │
              │ compile · lint · dependency boundary  │
              └───────────────────▲───────────────────┘
                                  │
                    ┌─────────────┴─────────────┐
                    │ V0 — Build/bootstrap      │
                    └───────────────────────────┘
```

## 0.3 What each layer proves

| Layer | Primary proof surface | Typical tooling | Cannot prove by itself |
|---|---|---|---|
| **V0** | repo builds, migrations/config load, APK produced | Gradle, `dotnet build`, Compose bootstrap | race/failure |
| **V1** | module boundaries, manifest/config, forbidden dependency, schema/catalog checks | lint/static/custom checks | runtime semantics |
| **V2** | reducers, ranking, state machines, error mapping, ViewModels | JVM/xUnit tests, coroutine test, fakes | DB/OCC/broker |
| **V3** | DB constraints/OCC, Redis guard, real broker container, migrations | Testcontainers, PostgreSQL, Redis, RabbitMQ | Android OS |
| **V4** | HTTP auth/idempotency, Outbox/dedup/ACK, Saga/reconciliation | WebApplicationFactory + containers/Compose | physical device lifecycle |
| **V5** | Compose semantics, navigation, permission, FGS, resize, process restoration | Android instrumented tests/device/emulator | distributed contention alone |
| **V6** | Rider↔Driver two-device + real backend + race/fault/restart | devices/emulators + Docker + fault harness | production certification |
| **V7** | reviewer can observe a concise proof story | deterministic demo + evidence bundle | substitute for regression |

## 0.4 Evidence classes

| Code | Evidence class | Requirement |
|---|---|---|
| **A** | automated deterministic proof | assertions + repeatable setup |
| **X** | cross-boundary proof | ≥2 real runtime boundaries |
| **P** | platform proof | Android/OS behavior |
| **E** | experiment | controlled workload + recorded metadata/results |
| **S** | static/review proof | code/config/dependency inspection |
| **D** | defense/demo proof | observable to reviewer |

Rules:

- every safety invariant `RHI-*` requires **A or X**;
- every liveness obligation `RHL-*` requires **X or controlled E2E evidence**;
- architecture constraints use S/A where appropriate;
- D never replaces A/X.

## 0.5 Severity model

| Severity | Meaning | Examples | Release policy |
|---|---|---|---|
| **S0 — Safety/Critical** | invariant/security boundary violated | double Driver reservation, stale release frees new reservation, unauthorized StartTrip | **block release** |
| **S1 — Core/Recovery** | P0 journey cannot complete/recover correctly | process death loses active Trip, Rescue stuck silently | **block release** |
| **S2 — Platform/UX** | truth remains correct; serious mobile quality issue | FGS resume UX broken, large-screen action inaccessible | fix before final if reproducible |
| **S3 — Cosmetic** | appearance/copy only | spacing, noncritical animation | may defer |

Final gate:

```text
Open S0 = 0
Open S1 = 0
Known flaky critical tests = 0
```

---

# 1. Verification operating principles

## 1.1 Test the owner boundary

Examples:

**Claim:** one Driver cannot be assigned to two Trips.  
Correct proof: concurrent reserve requests against real Driver persistence.

**Wrong proof:** only disable Accept button on Driver phone.

**Claim:** stale location cannot become newest candidate.  
Correct proof: inject reversed samples against real Redis projection guard.

**Wrong proof:** unit test a `sortedBy(timestamp)` helper.

**Claim:** process death recovery works.  
Correct proof: destroy/restart process or equivalent system-level recreation and authoritative refetch.

**Wrong proof:** rotate Activity only.

## 1.2 Determinism policy

Critical scenarios control:

- Clock;
- IDs;
- ranking configuration;
- Driver coordinates;
- Driver versions/status;
- location freshness;
- candidate outcome;
- payment outcome;
- FCM delivery switch;
- faultpoint;
- message duplicate/order;
- service start order;
- dataset seed.

Avoid:

- unseeded randomness;
- public route/geocoding dependency in required CI;
- manual “click quickly to create race”;
- wall-clock `sleep` as synchronization;
- test order dependence.

## 1.3 Time synchronization

Prefer:

- barriers/latches;
- explicit faultpoints;
- observable state polling with bounded timeout;
- message/event probe;
- fake clock at unit level;
- deterministic server fixture clock where necessary.

A bounded “await until state” is acceptable.

A fixed “sleep 5 seconds and hope it happened” is not proof.

## 1.4 Real dependency policy

Use fakes at V2 where the behavior being tested is local.

Use real containerized dependencies where the claim depends on their semantics:

- PostgreSQL OCC/constraint;
- Redis function/version guard;
- RabbitMQ ACK/redelivery/confirm;
- real HTTP serialization/auth;
- migration correctness.

Testcontainers for .NET provides official PostgreSQL, RabbitMQ and Redis modules, which fits V3/V4 integration without requiring long-lived shared test infrastructure.

## 1.5 No mock-to-production claim

Never write in the report:

> “Concurrency is verified”

if the proof is:

```text
FakeDriverRepository
lock in memory
```

The report must name the boundary actually tested.

## 1.6 Flake policy

Critical concurrency/fault tests:

- zero known flake;
- repeated runs are a robustness check, not a retry-until-green policy;
- failure captures seed/config/faultpoint/log IDs;
- quarantine is forbidden for `RHI-001/003/005/008/018/027/028/030`.

Noncritical Android visual tests may be temporarily quarantined only with:

- owner;
- reason;
- issue;
- expiry/removal date.

---

# 2. Test naming and evidence identity

## 2.1 Test ID namespaces

Use separate namespaces:

```text
FUN-*   functional/system
CON-*   concurrency/conflict
REL-*   reliability/fault/recovery
MOB-*   Android/mobile platform
SEC-*   security/privacy/invalid data
PERF-*  performance/scalability
ACC-*   accessibility/adaptive
PROOF-* signature defense scenarios
```

Contract IDs remain:

```text
RHI-*
RHL-*
ARCH-RH-*
```

A test may cover multiple contract IDs.

Example:

```text
CON-01
rhi001_manyTripsCompeteForOneDriver_exactlyOneReservationWins
```

## 2.2 Evidence artifact identity

Each high-value run gets:

```text
runId
gitCommit
appVersion
backendCommit/tag
environmentProfile
fixtureVersion
rankingConfigVersion
faultConfig
device/emulator info
start/end time
test ID
result
trace/correlation IDs where applicable
raw metrics path
```

This avoids screenshots becoming detached from executable version.

---

# 3. Contract traceability — RHI invariants

## 3.1 `RHI-*` matrix

| ID | Minimum proof | Primary layer | Signature demo |
|---|---|---|---|
| **RHI-001** | many concurrent Trips compete for one Driver → ≤1 active reservation | V3/V6 X | yes |
| **RHI-002** | GoOffline vs Reserve → exactly one legal winner state | V3/V6 | optional |
| **RHI-003** | conflicting allocation cannot give one Trip two active assignments | V3/V4/V6 | yes |
| **RHI-004** | delayed old result cannot reactivate terminal Trip | V2+V4 | yes |
| **RHI-005** | stale Release(A) cannot free later reservation B | V3/V6 | yes |
| **RHI-006** | duplicate logical Create/Accept/Start/Complete/Payment → ≤1 logical effect | V3+V4 | yes |
| **RHI-007** | stale Redis candidate still fails final Driver authority if ineligible | V3/V6 | yes |
| **RHI-008** | reserve response lost → same reservation reconciled; next candidate blocked | V4/V6 X | flagship |
| **RHI-009** | restart/replay same MatchingRound cannot create contradictory terminal result | V3+V4 | optional |
| **RHI-010** | old round result ignored/reconciled safely | V2+V4 | yes |
| **RHI-011** | old Driver version cannot regress Redis state | V3 | optional |
| **RHI-012** | old location cannot replace newer accepted point / re-enable stale Driver | V3 | yes |
| **RHI-013** | stage monotonicity S0→S1→S2/terminal | V2+V3 | yes |
| **RHI-014** | stage cannot advance while attempt unresolved | V2+V4/V6 | flagship |
| **RHI-015** | same snapshot/config → same exact ordered candidates | V2 | yes/debug |
| **RHI-016** | ranking score cannot bypass eligibility | V2+V4 | optional |
| **RHI-017** | conclusively rejected Driver not retried with fresh identity in same round | V3+V4 | optional |
| **RHI-018** | cancel-vs-reserve → terminal Trip + exact eventual cleanup | V6 X | flagship |
| **RHI-019** | forged signal/deeplink/local flag cannot set authority | V5+V6 | yes |
| **RHI-020** | Android process recreation → same active logical Trip via refetch | V5/V6 P | flagship |
| **RHI-021** | local countdown expiry cannot release/change server state | V2+V5 | optional |
| **RHI-022** | StartTrip rejected before accepted+authorized+current-PIN verification | V3/V4/V6 | yes |
| **RHI-023** | capture failure after completion leaves Trip COMPLETED | V4/V6 | yes |
| **RHI-024** | notification/realtime outage does not mutate business outcome | V4/V6 | yes |
| **RHI-025** | injected local TX failure commits no partial invariant-breaking mutation | V3 | no |
| **RHI-026** | Rescue keeps same `tripId`/FareSnapshot and uses newer round | V3+V4+V6 | flagship |
| **RHI-027** | replacement cannot activate until old reservation cleanup is conclusive | V4/V6 X | flagship |
| **RHI-028** | stale old Driver action after Rescue cannot advance current Trip | V4/V6 | flagship |
| **RHI-029** | challenge bound to current assignment; secret excluded from generic telemetry | V3+V4+S | yes |
| **RHI-030** | wrong/expired/replayed/revoked/superseded challenge cannot StartTrip | V4+V5+V6 | flagship |
| **RHI-031** | duplicate/unknown CreateRide cannot create two active Trips for one Rider | V3+V4/V6 | yes |

## 3.2 Required invariant coverage rule

Before final release:

- every `RHI-001..031` has at least one automated or cross-boundary proof;
- no `RHI-*` exists only in prose;
- every flagship invariant has a stable demo/proof fixture.

---

# 4. Liveness traceability — `RHL-*`

| ID | Required proof | Primary layer |
|---|---|---|
| **RHL-001** | persisted MatchingAttempt eventually resolves or round becomes observable terminal/error after dependency recovery | V4/V6 |
| **RHL-002** | cancelled pre-start Trip eventually releases exact reservation or exposes visible review/failure | V4/V6 |
| **RHL-003** | Ride Rescue exits RECOVERING into new matching/terminal cancellation after dependency recovery | V4/V6 |
| **RHL-004** | Saga/Outbox/Payment pending work resumes, compensates or becomes visible review state after restart | V4/V6 |
| **RHL-005** | Android restart + valid auth converges to current active Trip or confirms none | V5/V6 |
| **RHL-006** | notification/realtime outage still converges through canonical refresh/poll | V5/V6 |

Liveness tests use bounded eventual assertions, not infinite waits.

---

# 5. Architecture traceability — `ARCH-RH-*`

| ID | Proof | Layer |
|---|---|---|
| **ARCH-RH-001** | `:domain` builds without Android/concrete platform dependencies | V1/S |
| **ARCH-RH-002** | `:presentation` does not depend on concrete `:data` implementation internals | V1/S |
| **ARCH-RH-003** | reducers are pure/no repository or platform I/O | V2/S |
| **ARCH-RH-004** | Android has no DB/broker/Redis authoritative access path | V1/V4/S |
| **ARCH-RH-005** | forged map/FCM/deeplink/realtime data triggers refetch only | V5/V6 |
| **ARCH-RH-006** | process recovery uses ID + canonical query | V5/V6 |
| **ARCH-RH-007** | location tracking stops offline and only starts through legal platform path | V5/P |
| **ARCH-RH-008** | no mobile ranking winner endpoint/logic controls assignment | V1/V4/S |
| **ARCH-RH-009** | Redis AVAILABLE alone cannot reserve Driver | V3/V6 |
| **ARCH-RH-010** | same identity/reconciliation path after timeout | V4/V6 |
| **ARCH-RH-011** | workflow resumes from persisted state after service restart | V4/V6 |
| **ARCH-RH-012** | authoritative state + required outgoing intent commit atomically | V3/V4 |
| **ARCH-RH-013** | consumer ACK happens after durable effect/dedup | V4 |
| **ARCH-RH-014** | notification outage cannot block business commit | V4/V6 |
| **ARCH-RH-015** | Rescue cannot be executed as local Android rematch | V4/V6/S |
| **ARCH-RH-016** | PIN verification server-side; PIN absent from generic telemetry/signals | V4+SEC |
| **ARCH-RH-017** | service persistence roles/access deny cross-service business writes | V3/S |
| **ARCH-RH-018** | retry/circuit-breaker config is explicit and no blanket side-effect retry exists | V1/V4/S |
| **ARCH-RH-019** | one-node/core and Rabbit quorum profiles are described/measured without full-HA claim | S/E |
| **ARCH-RH-020** | every added infrastructure dependency has Decision Log + requirement/ROI | S |

---

# 6. Functional/system suite

## FUN-01 — Authentication and role

Assert:

- Rider login routes Rider graph;
- Driver login routes Driver graph;
- unauthorized role command rejected server-side;
- logout clears local session/recovery scope.

## FUN-02 — Rider quote and CreateRide

Assert:

- valid pickup/dropoff → quote;
- invalid coordinate/input rejected;
- CreateRide returns canonical Trip;
- recovery marker stores same Trip ID.

## FUN-03 — Driver online/location

Assert:

- permission/location prerequisites represented;
- Go Online produces authoritative AVAILABLE;
- accepted sample reaches projection;
- Go Offline stops continuous tracking.

## FUN-04 — Simple successful allocation

Fixture:

- one eligible Driver;
- fresh location;
- stage S0.

Assert:

- Matching finds/reserves;
- Trip receives current assignment;
- Driver receives offer.

## FUN-05 — Offer reject/rematch

Assert:

- reject does not directly set status from mobile;
- exact release occurs;
- next candidate/stage begins only after contract allows.

## FUN-06 — Offer accept

Assert:

- assigned Driver accepts;
- wrong Driver cannot accept;
- duplicate Accept is canonical/idempotent.

## FUN-07 — Payment authorize → READY_TO_START

Assert:

- authorize success;
- Trip advances legally;
- duplicate authorize operation is one logical effect.

## FUN-08 — Pickup PIN

Assert:

- Rider sees current challenge;
- Driver enters correct PIN;
- canonical verification state becomes current.

## FUN-09 — Start/Complete

Assert:

- Start only after all preconditions;
- Complete only from IN_PROGRESS;
- Activity/Trip detail reflects final state.

## FUN-10 — Trip history

Assert:

- Rider sees owned Trips only;
- canonical timestamps/fare/payment safe fields displayed;
- pagination/cursor behavior if implemented.

## FUN-11 — Ride Rescue happy path

Assert:

- Driver A accepted;
- reports unable;
- Trip enters RECOVERING;
- old reservation releases;
- new round;
- Driver B;
- same Trip/Fare;
- challenge rotates.

## FUN-12 — No-driver terminal

Assert:

- S0/S1/S2 exhaust;
- one `MATCH_FAILED`/policy terminal result;
- no endless retry loop.

---

# 7. Domain/JVM suite

## 7.1 Ranking tests

Required fixtures:

- same candidates + config → exact same order;
- stable tie-break;
- nearer candidate affects distance component correctly;
- stale Driver excluded before score;
- OFFLINE/RESERVED excluded;
- vehicle mismatch excluded;
- idle/fairness boost cannot resurrect ineligible Driver;
- missing ETA proxy fallback deterministic;
- stage geometry filters correctly;
- candidate budget truncates according to frozen rule;
- rejected Driver excluded later in same round;
- score explanation matches order.

Property-style tests MAY generate fixed-seed candidate sets.

## 7.2 Trip state-machine tests

Table-driven:

- every legal transition accepted;
- illegal transition rejected;
- terminal states cannot return active;
- `RECOVERING` only pre-IN_PROGRESS;
- old matching round ignored;
- wrong reservation identity rejected;
- StartTrip without current pickup verification rejected;
- CompleteTrip only IN_PROGRESS;
- post-completion Payment failure does not change Trip.

## 7.3 Driver state-machine tests

- Reserve only from AVAILABLE;
- GoOffline vs state guard;
- exact release token;
- stale release no-op/conflict;
- ON_TRIP cannot reserve second Trip;
- duplicate exact command canonical result.

## 7.4 Error/retry mapping

For every canonical backend error code:

- maps to expected `AppError`;
- maps to correct `RetryDirective`;
- UNKNOWN does not become ordinary Retry/New Operation;
- terminal conflict does not retry endlessly.

## 7.5 ViewModel tests — Rider

- quote loading/success/error;
- duplicate submit prevented locally;
- UNKNOWN CreateRide shows “checking/recovering” path;
- matching stage rendered;
- Rescue state distinct from initial matching;
- stale lower `statusVersion` response ignored where client ordering guard applies;
- terminal snapshot clears recovery marker;
- notification event calls refetch, not state injection;
- process recovery navigates based on canonical state.

## 7.6 ViewModel tests — Driver

- permission denied;
- GoOnline pending/success/error;
- authoritative offline stops tracking effect;
- offer signal triggers fetch;
- local countdown reaches zero → refetch/server policy, not local release;
- stale offer action shows conflict/refetch;
- Rescue command yields canonical RECOVERING;
- PIN errors do not leak clear PIN;
- process restore queries Driver/current Trip.

---

# 8. Real persistence/dependency integration

## 8.1 Testcontainers topology

Use official Testcontainers modules for:

- PostgreSQL;
- RabbitMQ;
- Redis.

Use WebApplicationFactory for ASP.NET Core service integration where practical.

Tests pin the same major/minor dependency family as project runtime.

## 8.2 Database migration tests

For every stateful service:

- fresh DB applies all migrations;
- application boots;
- expected constraints/indexes exist;
- service DB role has needed rights;
- another service role lacks unauthorized write rights where practical;
- rollback/upgrade strategy documented if used.

## 8.3 Driver reservation integration

Real PostgreSQL.

Assert:

- 2/10/50/100 concurrent contenders;
- exactly one current reservation;
- losers conflict cleanly;
- unique/conditional guards hold;
- no test-level mutex is the only protection.

## 8.4 Stale release

Sequence:

```text
reserve A
release/transition A
reserve B
late Release(A)
```

Assert B persists.

## 8.5 Payment idempotency

Concurrent same `operationKey`.

Assert:

- one row/effect;
- same canonical result;
- no duplicate simulated charge.

## 8.6 MatchingRound persistence

Assert:

- unique `(tripId, round)`;
- attempt identity persists;
- same `reservationId` survives process restart fixture;
- contradictory terminal write prevented/guarded.

## 8.7 Redis projection guard

Inject:

```text
DriverAvailable(version 8)
DriverReserved(version 9)
delayed DriverAvailable(version 8)
```

Final:

```text
version 9
not GEO-eligible as AVAILABLE
```

Location:

```text
new sample seq 20
old sample seq 19
```

Final coordinate remains new.

---

# 9. API/workflow integration

## 9.1 Authentication/authorization

Negative tests:

Rider A cannot:

- read Rider B private Trip;
- cancel B Trip;
- accept/start/complete as Driver;
- set Payment state.

Driver D1 cannot:

- accept D2 assignment;
- submit D2 location identity;
- set `RESERVED`/`ON_TRIP` arbitrarily;
- verify PIN for unrelated Trip.

## 9.2 CreateRide idempotency

Send same key:

- sequential duplicate;
- concurrent duplicate;
- retry after response suppression.

Assert one active Trip.

## 9.3 Reservation UNKNOWN

Faultpoint after Driver commit before HTTP response.

Assert:

- Driver reservation exists;
- Matching uses same reservation identity;
- no next attempt opens;
- reconciliation resolves current attempt.

## 9.4 Transactional Outbox

Fault window:

```text
Trip business state + Outbox commit
→ process killed before relay
→ restart
```

Assert message eventually publishes.

## 9.5 Publish confirm-loss/duplicate

Simulate publish accepted but relay completion uncertain.

Assert:

- same logical message may republish;
- consumer applies one effect.

## 9.6 Commit-before-ACK

```text
consumer receives
→ local DB effect + dedup commit
→ kill before ACK
→ redelivery
```

Assert no second logical effect.

RabbitMQ explicitly treats publisher confirms and consumer acknowledgements as separate data-safety mechanisms, so both failure windows are tested.

## 9.7 Poison message

Inject validly delivered but unsupported/invalid message.

Assert:

- finite retry according to policy;
- healthy messages continue;
- poison becomes observable DLQ/error;
- no infinite requeue loop.

## 9.8 Saga compensation

Example:

```text
Driver reserved
→ Payment authorization final failure
```

Assert:

- Trip legal cancellation/failure;
- exact reservation release;
- no stale compensation;
- workflow reaches terminal/observable state.

## 9.9 Saga restart

Kill Trip service while Saga pending.

Assert:

- persisted workflow resumes;
- no duplicate unrelated operation identity;
- no in-memory-only loss.

---

# 10. Adversarial concurrency/fault catalog

## CON-01 — Many Trips, one Driver

Fixture:

```text
D1 AVAILABLE
N Trips rank D1 first
barrier release ReserveDriver
```

N:

```text
2 / 10 / 50 / 100
```

Assert:

- one authoritative winner;
- no Driver double reservation;
- losing attempts legal;
- Trip assignment cardinality legal.

## CON-02 — GoOffline vs Reserve

Barrier:

```text
GoOffline
ReserveDriver
```

Allowed:

```text
OFFLINE + reserve conflict
or
RESERVED + offline conflict
```

Nothing else.

## CON-03 — Same Trip competing assignment execution

Induce duplicate/replayed Matching execution.

Assert:

- Trip has one active assignment;
- current round/attempt identity wins exactly once.

## CON-04 — Duplicate Payment operation

Concurrent same `operationKey`.

Assert one logical result.

## CON-05 — Old compensation after new reservation

Reservation A superseded, B current, delayed cleanup A.

Assert B survives.

## CON-06 — Rider active-Trip uniqueness

Concurrent duplicate/different CreateRide attempts for same Rider under P0 policy.

Assert ≤1 active non-terminal Trip.

---

# 11. Reliability/fault catalog

## REL-01 — Reserve response loss

Fault:

```text
Driver commits reservation
→ HTTP response suppressed
```

Assert `RHI-008/014`.

## REL-02 — Matching crash after remote reserve

```text
attempt persisted
→ Driver commits
→ Matching crashes before local RESERVED record
→ restart
```

Assert same attempt reconciled; no recompute/next candidate.

## REL-03 — Cancel vs reserve

```text
reserve in flight
Rider cancel commits
Driver reserve commits late
```

Assert terminal Trip + exact eventual cleanup.

## REL-04 — Outbox crash before publish

State+Outbox committed; producer process killed.

Assert later publication.

## REL-05 — Publish accepted / completion lost

Assert duplicate publication safe.

## REL-06 — Consumer commit-before-ACK crash

Assert redelivery/dedup.

## REL-07 — Service restart with Saga pending

Assert resume.

## REL-08 — Poison → retry → DLQ

Assert finite retry and healthy traffic progress.

## REL-09 — Notification forced failure

Assert business state unaffected and refresh converges.

## REL-10 — Redis state reorder

Assert no projection regression.

## REL-11 — Redis location reorder

Assert no coordinate/freshness regression.

## REL-12 — Redis unavailable

Assert:

- Matching discovery degrades/fails visibly;
- existing Driver reservation correctness unaffected;
- no Redis fallback becomes authoritative.

## REL-13 — Driver service network isolation

Use deterministic network tooling/fault profile.

Assert:

- Matching receives transient/UNKNOWN semantics as appropriate;
- circuit breaker/retry policy bounded;
- on recovery pending work reconciles.

Toxiproxy is a suitable integration-test option because it can deterministically inject latency, timeout/bandwidth/connection conditions.

## REL-14 — RabbitMQ node loss

`ha` profile:

- 3-node broker;
- critical quorum queue;
- publish/consume work active;
- kill one node.

Assert:

- majority behavior observed;
- publisher/consumer reconnect behavior captured;
- invariant audit remains green;
- report claims broker-profile behavior only, not full-system HA.

RabbitMQ recommends publisher confirms/manual ACK for quorum queue data safety; the test records whether the configured topology actually behaves as claimed.

## REL-15 — Network outage and backlog drain

Pause/isolate selected consumer/service for known interval.

Measure:

- queue depth growth;
- recovery;
- drain time;
- duplicate/redelivery;
- final invariant audit.

## REL-16 — Payment capture failure after completion

Assert Trip remains COMPLETED.

## REL-17 — Ride Rescue cleanup UNKNOWN

```text
Driver A accepted
→ Rescue
→ Release(A) response lost
```

Assert:

- Trip stays RECOVERING;
- round not incremented;
- Driver B not current;
- same release identity reconciled;
- then replacement proceeds.

## REL-18 — Old Driver after Rescue

After Driver B current:

- old A accepts;
- old A verifies old PIN;
- old A StartTrip;
- delayed old assignment event.

All rejected/no-op.

## REL-19 — Pickup PIN abuse cases

- wrong;
- expired;
- old after Rescue;
- revoked;
- repeated after state invalidation.

None can satisfy current StartTrip.

## REL-20 — App process killed during active workflow

Separate Rider/Driver versions described in Mobile section.

---

# 12. Mobile/platform verification

## 12.1 Test targets

At minimum test:

- current API 36 emulator/device;
- one lower supported API if project minSdk requires compatibility confidence;
- compact phone;
- at least one ≥600dp / resizable emulator scenario for API 36 behavior.

No claim of exhaustive OEM certification.

## 12.2 Compose semantics tests

Use Compose testing through semantics.

Core assertions:

- pickup/destination labels;
- fare text;
- matching stage text;
- Rider/Driver status text;
- Recovering distinct from Failed;
- offer countdown semantics;
- PIN input labels/errors;
- Start button availability presentation;
- Trip timeline status;
- map not sole state representation.

Compose's testing APIs operate on the semantics tree; semantics are therefore both accessibility and automation surfaces.

## 12.3 Automated accessibility checks

For core screens, enable Compose accessibility checks where compatible.

Android's accessibility framework can automatically flag issues such as:

- missing labels;
- small touch targets;
- contrast problems;
- traversal order.

Manual TalkBack remains required for representative flows because automated checks are not complete accessibility certification.

## 12.4 Manual accessibility run

At least:

- Login;
- Rider Booking;
- Matching/Assigned;
- Driver Offer;
- PIN;
- Start/Complete.

Use TalkBack.

Record issues/result, not necessarily video of all steps.

## 12.5 Permission tests

Driver:

- permission granted;
- denied;
- denied then granted via Settings;
- location service disabled;
- online attempt without permission;
- no prompt loop;
- non-location screens remain usable.

## 12.6 Foreground location tests

Assert:

- Go Online from visible valid screen starts tracking path;
- foreground notification exists when required;
- offline stops continuous updates/service;
- RESERVED/ON_TRIP keeps tracking according to policy;
- illegal background-start scenario does not fake active tracking;
- recovery UI appears if platform requires user-visible resume.

## 12.7 Process death versus Activity recreation

Two distinct test categories:

### Configuration recreation

Use Activity recreation/window changes to test UI state/layout continuity.

### Process death

Use device/emulator/system process destruction/force-stop style test workflow appropriate to the feature:

1. put backend Trip in known active state;
2. ensure safe recovery ID persisted;
3. terminate app process;
4. relaunch;
5. restore/authenticate;
6. assert canonical active resource refetched;
7. assert no duplicate business command.

Android documentation notes that the system kills the **process**, destroying Activity and in-memory objects; this is stronger than simple Activity recreation.

## 12.8 Rider process-death cases

At least:

- during MATCHING;
- during RECOVERING;
- during READY_TO_START;
- after Complete before viewing receipt.

Assert same logical Trip.

## 12.9 Driver process-death cases

At least:

- AVAILABLE/online;
- after Offer/Accept;
- READY_TO_START;
- ON_TRIP.

Assert:

- Driver authoritative state refetched;
- no duplicate accept/start;
- location session only resumes when legal.

## 12.10 Notification tests

Foreground:

- data/signal received;
- resource refetch.

Background/system tray:

- tap routes by ID;
- current canonical state shown.

Forged/stale:

- payload says incorrect status;
- app still refetches.

Missed signal:

- manual refresh/poll converges.

Firebase explicitly documents different foreground/background delivery behaviors and a short callback execution window; tests must not assume `onMessageReceived` is a durable workflow engine.

## 12.11 Predictive Back

Core flows:

- Booking;
- Matching;
- Active Trip;
- Driver Offer;
- PIN.

Assert:

- system back animation/navigation works;
- backing out of a screen does not silently send business cancellation;
- explicit Cancel action remains separate.

## 12.12 Edge-to-edge

On API 36:

- system bars do not hide important actions;
- PIN keyboard/insets do not hide Verify;
- map bottom sheet remains operable;
- Driver Go Online/Accept/Start controls reachable.

## 12.13 Adaptive/resize tests

On large/resizable window:

- orientation/window resize does not duplicate commands;
- active state retained;
- content remains reachable;
- map/status/action relationship remains understandable.

---

# 13. Security/privacy verification

## SEC-01 — Authorization matrix

Automated API negative tests cover cross-user/cross-role access.

## SEC-02 — Input validation

Coordinates:

```text
lat < -90 or > 90
lng < -180 or > 180
NaN / Infinity
malformed body
oversized body where relevant
```

Rejected safely.

## SEC-03 — Pickup PIN secrecy

Search test artifacts/log sinks for accidental clear challenge.

Check:

- backend log;
- Android logcat;
- trace attributes/baggage;
- FCM payload fixture;
- analytics;
- screenshot artifact naming/storage policy.

## SEC-04 — Token/secret hygiene

No:

- password;
- JWT/refresh token;
- server private key;
- FCM server credential;
- DB password;
- complete precise-location stream

in committed logs/evidence.

## SEC-05 — Fault/debug endpoint gating

Normal/release environment cannot invoke test-only fault mutation without allowed test/admin boundary.

## SEC-06 — Local recovery authorization

Persisted `tripId` under Account A then sign in Account B.

Assert B cannot access A Trip and stale marker clears/is rejected safely.

## SEC-07 — Location collection lifetime

Driver offline:

- no continuous location stream;
- no unexpected FGS;
- no background telemetry.

---

# 14. Invariant auditor

## 14.1 Purpose

After high-value fault/concurrency scenarios, a test-only auditor may read service stores using explicit read-only test credentials.

This is verification tooling, not production architecture.

## 14.2 Minimum checks

Example:

```text
RHI-001 Exclusive Driver Reservation ........ PASS
RHI-003 Single Trip Assignment ............... PASS
RHI-004 Terminal Monotonicity ................ PASS
RHI-005 Fenced Cleanup ....................... PASS
RHI-006 Idempotent Logical Effect ............ PASS
RHI-018 Cancel Cleanup ....................... PASS
RHI-026 Rescue Identity ...................... PASS
RHI-027 Rescue Cleanup-before-Replacement .... PASS
RHI-030 Pickup Verification Guard ............ PASS
RHI-031 One Active Trip / Rider .............. PASS
```

## 14.3 Rule

A demo/fault test is failed if:

- logs look plausible;
- UI looks correct;
- but auditor detects invalid final authority state.

Final state wins over presentation.

---

# 15. Fault-injection architecture

## 15.1 Requirements

Faultpoints must be:

- named;
- deterministic;
- test/demo gated;
- observable;
- disabled in release;
- placed at meaningful failure windows.

## 15.2 Named faultpoints

Suggested:

```text
matching.after_stage_snapshot_before_attempt
matching.after_attempt_persist_before_reserve
matching.after_driver_reserved_before_attempt_commit

driver.after_reservation_commit_before_http_response
driver.before_release_commit
driver.after_release_commit_before_http_response

trip.after_cancel_commit_before_cleanup_publish
trip.after_rescue_state_commit_before_release
trip.after_complete_commit_before_capture_publish

outbox.after_publish_before_mark_sent

payment.after_authorize_commit_before_response
payment.after_capture_commit_before_ack

notification.force_delivery_failure

redis.delay_projection
redis.reverse_state_event
redis.reverse_location_event
```

## 15.3 Faultpoint correctness

Fault harness may:

- delay;
- throw;
- suppress response;
- kill process;
- duplicate transport;
- isolate network.

It must not:

- directly write invalid authority state merely to “simulate” a race;
- bypass constraints and then call that system behavior.

## 15.4 Network fault tooling

Toxiproxy or equivalent may be used for deterministic:

- latency;
- timeout;
- connection interruption;
- bandwidth limit.

Prefer deterministic 100% toxicity for correctness scenarios; probabilistic chaos is optional exploratory testing, not core evidence.

---

# 16. Performance methodology

## 16.1 Principle

Performance evidence is valid only with:

- fixed hardware/runtime description;
- fixed commit/config;
- warmup method;
- workload model;
- dataset size;
- run count/duration;
- raw results;
- no invariant failures.

A fast wrong result is a failed test.

## 16.2 Open versus closed workload

Use k6 executor according to question.

For external request arrival:

- `constant-arrival-rate`;
- `ramping-arrival-rate`.

This is useful when offered request rate should remain independent of response latency and reduces coordinated-omission effects.

Use VU-based closed models only when that interaction model is intended.

## 16.3 Threshold policy

Do not invent “production SLO” numbers before measurement.

Separate:

### Correctness threshold

Always fixed:

```text
invariant violation count = 0
duplicate logical payment effect = 0
double assignment = 0
```

### Operational acceptance threshold

Set after baseline measurement and hardware declaration, then freeze for regression.

k6 thresholds can turn metrics such as error rate or p95 latency into pass/fail criteria.

## 16.4 PERF-01 — Matching dataset scale

Dataset:

```text
50 / 100 / 300 / 500 Drivers
```

For each:

- fixed percentage eligible/stale/offline;
- fixed geo distribution;
- same ranking config.

Measure:

- GEO query;
- filtering;
- scoring;
- snapshot persistence;
- round/stage latency;
- candidate count.

## 16.5 PERF-02 — Progressive versus nearest-only experiment

Same fixture.

### A

nearest eligible deterministic.

### B

progressive S0/S1/S2.

Measure:

- assignment success rate;
- p50/p95 assignment time;
- attempts/Trip;
- stage distribution;
- final distance/ETA proxy;
- stale exclusion count;
- idle/fairness measure if included.

Do not claim universal superiority; report trade-off under the tested workload.

## 16.6 PERF-03 — Reservation contention curve

Workload:

```text
N Trips
small Driver pool
```

N:

```text
10 / 25 / 50 / 100
```

Measure:

- successful reservations;
- conflicts;
- latency percentiles;
- DB wait/lock/OCC behavior;
- invariant violations.

Expected invariant violations = 0 at all loads.

## 16.7 PERF-04 — API CreateRide/load baseline

Use controlled arrival rate.

Record:

- request rate;
- p50/p95/p99;
- error rate;
- idempotency hits;
- DB resource signals if available;
- dropped k6 iterations.

Do not hide `dropped_iterations`; it indicates the generator could not sustain offered rate with available VUs.

## 16.8 PERF-05 — Location ingest

Simulate Driver samples.

Measure:

- accepted/s;
- rejected stale/out-of-order;
- projection lag;
- Redis ops;
- queue/backpressure if used;
- CPU/memory.

## 16.9 PERF-06 — Async consumer scaling

Compare small controlled consumer counts.

Measure:

- throughput;
- processing latency;
- queue depth;
- redelivery;
- DB contention.

Goal is evidence, not “more replicas always better.”

## 16.10 PERF-07 — Backlog recovery

Pause consumer for T.

Record:

- backlog peak;
- resume time;
- drain curve;
- recovery time;
- duplicates;
- final state audit.

## 16.11 PERF-08 — Ride Rescue latency

Break down:

```text
trigger
→ RECOVERING committed
→ old reservation conclusive
→ new round starts
→ replacement assignment
```

Report each phase.

## 16.12 Mobile performance — P1

Preferred CUJs:

1. cold launch → authenticated Home;
2. Rider Home → Booking → Matching;
3. Driver notification → Offer;
4. optional map/live-trip interaction.

Use:

- Macrobenchmark;
- startup metrics;
- FrameTimingMetric where relevant;
- Baseline Profile comparison.

Android recommends generating Baseline Profiles from critical user journeys and measuring them with Macrobenchmark; measure on a physical device when producing final performance evidence where practical.

Do not promise an improvement percentage in advance.

---

# 17. Accessibility and UX verification

## ACC-01 — Semantics

Automated Compose tests confirm:

- controls named;
- status readable;
- important icon-only actions have labels;
- grouping/traversal sensible.

## ACC-02 — Touch targets/contrast automated checks

Enable Compose accessibility checks for core screens if dependency/runtime setup supports them.

## ACC-03 — TalkBack manual path

Complete:

```text
login
→ booking
→ matching/assignment
→ PIN
→ Start/Complete
```

and:

```text
Driver online
→ offer
→ PIN entry
```

## ACC-04 — Non-color status

Offline/Available/Reserved/Recovering/Failed/Completed have textual or semantic distinction.

## ACC-05 — Map fallback

Trip/matching status can be understood without relying solely on map position/color.

## ACC-06 — Reduced animation

Critical navigation/status remains usable when system animation scale is reduced/disabled.

---

# 18. CI pipeline

## 18.1 Pull-request pipeline

Fast required:

1. repository/build validation;
2. Android lint/static/module checks;
3. Android JVM/domain/ViewModel tests;
4. backend unit/domain tests;
5. migration validation;
6. selected V3 Testcontainers persistence tests;
7. API/auth/idempotency integration smoke;
8. debug/demo APK build.

## 18.2 Protected-main pipeline

Add:

- full V3 dependency integration;
- selected RabbitMQ Outbox/dedup tests;
- selected Android instrumented tests;
- security scan/static secret check;
- artifact manifest.

## 18.3 Nightly/manual reliability pipeline

Run:

- CON-01..;
- REL critical fault suite;
- Compose/device platform suite;
- invariant auditor;
- evidence bundle export.

## 18.4 Milestone/final pipeline

Mandatory:

- all P0 regression;
- full critical fault/concurrency suite;
- Android API 36 platform checks;
- demo scenario smoke;
- final release APK;
- privacy/log scan;
- report/evidence manifest.

## 18.5 Performance pipeline

Manual/scheduled only:

- dedicated controlled environment;
- no noisy concurrent CI jobs where avoidable;
- raw JSON/CSV result retention;
- environment metadata.

---

# 19. Pull-request quality gates

Block critical PR if any:

- changed `RHI-*` lacks test/evidence update;
- new side-effect operation has no stable identity;
- timeout path lacks UNKNOWN/reconciliation story;
- state transition bypasses owner;
- ranking semantics change without deterministic fixture;
- Redis becomes authority;
- mobile signal sets business truth;
- location lifetime changes without permission/privacy proof;
- Pickup PIN appears in telemetry;
- retry is added at a second hidden layer;
- Outbox/ACK point changes without fault test;
- Rescue can open new assignment before cleanup;
- process recovery starts relying on local booleans;
- test uses a mock but report claim is cross-service correctness.

---

# 20. Milestone release gates

## M0 — One Ride

Required:

- Rider authentication/booking;
- Driver online/location;
- simple deterministic allocation;
- Offer/Accept;
- Payment authorization baseline;
- Pickup PIN;
- Start;
- Complete;
- Activity detail;
- two-device run.

No unresolved S0/S1 in this path.

> **Acceptance note (2026-10-28, `DEC-W10-G1`).** M0 is unchanged and remains
> unachieved. The W10 durable-core checkpoint does not satisfy M0, Pickup PIN,
> positive Start, Complete or two-device evidence. Those remain W12 exit
> obligations. A single-JVM Rider/Driver ViewModel test is never accepted as
> two-device evidence (`DEC-W10-ANDROID-EVIDENCE`).

## M1 — Explainable Progressive Matching

Required:

- S0/S1/S2;
- stage snapshot/attempt persistence;
- deterministic ranking;
- stale/ineligible filtering;
- reject progression;
- no unresolved-attempt stage advance;
- Driver authority preserved;
- Matching process restart test.

## M2 — Resilience Proof

All critical:

- `RHI-001` contention;
- `RHI-003` single assignment;
- stale fenced release;
- UNKNOWN reserve reconciliation;
- cancel-vs-reserve;
- state/location reorder;
- duplicate/redelivery;
- Outbox producer crash;
- consumer commit-before-ACK;
- Saga restart;
- Notification failure independence;
- Rider process death;
- Driver process death;
- Ride Rescue same Trip/Fare;
- Rescue blocks replacement until old cleanup conclusive;
- old Driver stale action rejected;
- Pickup PIN wrong/replay/old challenge rejected;
- `RHI-031` one active Trip/Rider.

## Core Release Gate

P1 forbidden until:

```text
M0 green
M1 green
critical M2 safety proofs green
Open S0 = 0
Open S1 = 0
critical test flake = 0
```

## M3 — Final Release

Required:

- clean bootstrap;
- deterministic reset;
- installable release APK;
- two-device setup documented;
- full P0 regression;
- API 36 checks;
- accessibility review;
- privacy/log scan;
- selected performance results;
- evidence bundle;
- diagrams match implementation;
- demo rehearsal passes twice from clean reset;
- every member can explain own vertical + one cross-cutting invariant.

---

# 21. Evidence bundle

Final artifact directory:

```text
evidence/
├─ manifest.json
├─ build/
│  └─ versions.txt
├─ functional/
├─ concurrency/
├─ reliability/
├─ mobile/
├─ security/
├─ performance/
├─ traces/
├─ metrics/
├─ screenshots/
└─ demo/
```

## 21.1 Manifest

Contains:

- Git commit;
- APK checksum/version;
- backend image tags;
- dependency versions;
- fixture version;
- date;
- hardware/device;
- test IDs;
- pass/fail;
- artifact paths.

## 21.2 Screenshot rule

Screenshots are supplementary.

A screenshot can prove:

- UI state;
- accessible text exists;
- device layout.

It cannot prove:

- concurrency;
- exactly-one reservation;
- Outbox durability;
- message dedup.

## 21.3 Trace rule

Trace proves:

- observed causal execution;
- timings;
- service sequence.

It does not by itself prove final authority state.

Pair trace with state assertions/auditor.

## 21.4 Raw performance data

Keep raw run output, not only chart image.

Record:

- config;
- environment;
- run IDs;
- script;
- results.

---

# 22. Signature defense runbook

> **Scope note (2026-11-27).** This is the production-v1 two-device runbook.
> The TỚI v2 debug demo (`ToiDemoActivity`, backend mode, Valhalla, in-app
> Dynamic Island) is a separate design/demo surface. Use
> `docs/TOI-BACKEND-MODE.md` and `docs/DEMO-READINESS-2026-11-26.md` for it and
> do not mix its claims with the matching/rescue/PIN assertions below.

## 22.1 Philosophy

Do not demo every menu.

Tell one coherent story:

> **A Rider requests a ride; Progressive Matching selects a real Driver through authoritative reservation; the Driver accepts but becomes unable to pick up; Ride Rescue keeps the same Trip and safely replaces the Driver; pickup is verified with the current PIN; the ride completes. Then controlled race/fault scenes show why the system remains correct.**

Target:

- main journey: 5–7 minutes;
- proof scenes: 5–8 minutes;
- reserve extra time for questions.

## 22.2 Setup

Devices/emulators:

```text
R1 — Rider Alice
D1 — Driver One
optional R2/API harness — Rider Bob
```

Backend:

```text
D1 near
D2 medium
D3 far
known fresh locations
payment simulator deterministic
faults OFF
```

Tabs prepared:

- service health;
- trace view;
- optional Grafana;
- invariant-auditor output terminal.

## 22.3 Scene 0 — Clean reset

Run one command/script.

Assert:

- old Trips cleared according to fixture reset;
- Drivers expected;
- queues clean/baseline;
- services ready;
- no manual DB editing.

Say:

> “We use the same deterministic fixture for automated proof and defense so the scenario is reproducible.”

## 22.4 Scene 1 — Driver online/location

Driver device:

1. login;
2. permission;
3. Go Online;
4. foreground tracking visible;
5. backend `AVAILABLE`;
6. projection fresh.

Claim:

> Location enables discovery; Driver Service remains reservation authority.

## 22.5 Scene 2 — Rider booking

Rider:

1. pickup/dropoff;
2. fare preview;
3. CreateRide.

Show optional debug:

```text
tripId
statusVersion
```

Claim:

> CreateRide has stable identity and one-active-Trip policy.

## 22.6 Scene 3 — Progressive Matching

Fixture forces:

- S0 limited/no winner or D1 path;
- stage progression visible;
- eventual Driver A.

Show:

```text
stage
candidate count
ranking config version
```

Do not show overwhelming internal details.

Claim:

> Ranking is deterministic; reservation is authoritative.

## 22.7 Scene 4 — Driver accepts

Driver sees Offer and Accepts.

Rider sees assignment only after canonical state.

## 22.8 Scene 5 — Ride Rescue

Driver A taps unable-to-pickup.

Show:

```text
Trip RECOVERING
same tripId
same FareSnapshot
old reservation cleanup
new matchingRound
Driver B
```

Optional trace.

Claim:

> Rescue changes assignment, not ride identity.

## 22.9 Scene 6 — Pickup PIN

Rider sees current PIN.

Driver B:

- first optional wrong digit → rejected;
- enter correct current PIN → verified;
- StartTrip → succeeds.

Do not expose PIN in console.

## 22.10 Scene 7 — Complete

Driver Complete.

Rider Activity/Receipt shows:

- same Trip;
- Driver replacement history/user-safe status;
- Fare;
- Payment status.

---

# 23. Flagship fault demonstrations

Not all must be in one defense if time is limited. Prioritize these.

## PROOF-01 — Same Driver contention

Trigger API harness:

```text
2/10 Trips → D1
```

Show:

- one success;
- conflicts;
- auditor: one reservation.

## PROOF-02 — UNKNOWN reserve

Enable:

```text
driver.after_reservation_commit_before_http_response
```

Show:

- Driver has reservation;
- Matching does not jump to D2;
- attempt remains/reconciles same identity;
- final Trip correct.

This is the strongest distributed proof.

## PROOF-03 — Cancel race

Barrier/fault fixture.

Show:

- Rider Cancel;
- late reservation;
- Trip never reactivates;
- exact cleanup;
- auditor green.

## PROOF-04 — Process death

During MATCHING/RECOVERING:

- kill Rider app process;
- relaunch;
- same `tripId`;
- canonical current state.

## PROOF-05 — Stale old Driver after Rescue

After Driver B is current, make Driver A submit old action.

Show server rejection/current state unchanged.

## PROOF-06 — Commit-before-ACK

Run automated/demo harness if time permits:

- consumer commits;
- kill;
- redelivery;
- dedup;
- one effect.

This is easier to defend with terminal/trace than by manually clicking UI.

---

# 24. Defense question matrix

## “How do you know one Driver cannot get two rides?”

Show `CON-01`:

- simultaneous real DB reserve;
- one winner;
- final authority query;
- invariant auditor.

## “Why not trust Redis?”

Explain:

- Redis is candidate projection;
- inject stale Driver;
- Driver reservation rejects;
- safety lives in PostgreSQL-backed Driver authority.

## “What happens if Reserve times out?”

Show `PROOF-02`.

Answer:

> timeout is UNKNOWN, not failure; same `reservationId` is reconciled before another candidate.

## “What if an event is duplicated?”

Show dedup test + ACK-after-commit fault.

## “What if message ordering changes?”

Show projection/version or old matching-round test.

## “What makes this a Mobile project, not just distributed backend?”

Show:

- two active devices/roles;
- foreground Driver location;
- Android permission/FGS behavior;
- FCM/deeplink→refetch;
- process death;
- adaptive/accessibility evidence.

## “Why one APK?”

Shared domain/product, lower delivery overhead, role-separated graphs still provide real two-sided interaction.

## “Why not Room offline-first?”

Would create a second authority/sync problem with low ROI. Local stores recovery identity only.

## “Why not ML Matching?”

The research question is correctness/explainability. Deterministic staged policy provides measurable trade-offs and reproducible failure proof.

## “What is novel about Ride Rescue?”

Not merely “search again”:

- accepted assignment exists;
- exact reservation cleanup;
- same Trip/Fare;
- newer round;
- old assignment/challenge superseded.

## “Why PIN if Uber already has PIN?”

Feature novelty alone is not claim. In this project the PIN is used as an assignment-bound correctness gate that interacts with Ride Rescue/stale assignment/replay.

## “Do you guarantee HA?”

No. Final `ha` evidence validates RabbitMQ quorum-node behavior only. PostgreSQL/Redis baseline remain explicit failure domains.

---

# 25. Performance/report result templates

Do not pre-fill invented results.

## 25.1 Matching scale table

| Drivers | GEO p50 | GEO p95 | rank p50 | snapshot p50 | round p50 | result |
|---:|---:|---:|---:|---:|---:|---|
| 50 | TBD | TBD | TBD | TBD | TBD | |
| 100 | TBD | TBD | TBD | TBD | TBD | |
| 300 | TBD | TBD | TBD | TBD | TBD | |
| 500 | TBD | TBD | TBD | TBD | TBD | |

## 25.2 Progressive comparison

| Metric | Nearest-only | Progressive | Interpretation |
|---|---:|---:|---|
| assignment success | TBD | TBD | |
| p50 time-to-assignment | TBD | TBD | |
| p95 time-to-assignment | TBD | TBD | |
| attempts/Trip | TBD | TBD | |
| avg distance proxy | TBD | TBD | |
| stale excluded | TBD | TBD | |

## 25.3 Contention

| Contenders | Winners | Conflicts | p95 reserve | invariant violations |
|---:|---:|---:|---:|---:|
| 2 | TBD | TBD | TBD | **0 required** |
| 10 | TBD | TBD | TBD | **0 required** |
| 50 | TBD | TBD | TBD | **0 required** |
| 100 | TBD | TBD | TBD | **0 required** |

## 25.4 Backlog recovery

| Outage | backlog peak | drain time | duplicates | lost effects | invariant violations |
|---:|---:|---:|---:|---:|---:|
| TBD | TBD | TBD | TBD | **0 required** | **0 required** |

## 25.5 Mobile benchmark

| CUJ | Metric | No profile | Baseline Profile | delta |
|---|---|---:|---:|---:|
| cold startup | TTID | TBD | TBD | TBD |
| booking→matching | frame/jank metric | TBD | TBD | TBD |

---

# 26. Report-ready evaluation structure

Later evaluation chapter can directly use:

## 26.1 Functional evaluation

- M0 journey;
- Ride Rescue;
- Pickup PIN.

## 26.2 Correctness evaluation

- invariant table;
- contention;
- UNKNOWN;
- cancel race;
- stale release;
- duplicate/redelivery.

## 26.3 Mobile evaluation

- location/FGS;
- process death;
- FCM;
- API 36/adaptive;
- accessibility.

## 26.4 Performance evaluation

- Matching scale;
- Progressive comparison;
- contention curve;
- backlog recovery;
- optional Macrobenchmark.

## 26.5 Limitations

State explicitly:

- course-scale Driver counts;
- one region;
- synthetic/fixed fixtures;
- Payment simulated;
- no production HA;
- no ML marketplace optimization;
- no real emergency service;
- no broad OEM device certification.

This makes claims credible.

---

# 27. Verification ROI and cut order

When time is short, keep tests that prove **invariants and signature Mobile behavior**, not breadth.

Cut optional verification in this order:

1. extra visual snapshot tests;
2. P1 Safety Center tests;
3. extra vehicle-type coverage;
4. WebSocket-specific tests if realtime P1 is cut;
5. additional load shapes beyond core PERF suite;
6. extra device matrix beyond required baseline.

Never cut:

- `CON-01`;
- stale fencing;
- UNKNOWN reserve;
- cancel-vs-reserve;
- Outbox/dedup critical fault;
- Ride Rescue;
- PIN stale/replay;
- process-death;
- location/FGS baseline;
- API 36 core checks;
- security authorization;
- final invariant audit.

---

# 28. External validation references

These validate verification techniques/mechanisms; parent Docs 00–02 remain the project contract.

## Android

1. Android Developers — **Test your Compose layout**  
   https://developer.android.com/develop/ui/compose/testing  
   Compose tests use semantics finders/assertions/actions and synchronization.

2. Android Developers — **Compose semantics**  
   https://developer.android.com/develop/ui/compose/testing/semantics  
   Semantics tree is the interaction surface for Compose UI tests.

3. Android Developers — **Accessibility testing**  
   https://developer.android.com/develop/ui/compose/accessibility/testing  
   Supports automated accessibility checks and recommends manual assistive-technology testing as well.

4. Android Developers — **Activity lifecycle / process ejection**  
   https://developer.android.com/guide/components/activities/activity-lifecycle  
   The system may kill the app process and destroy all in-memory components, motivating explicit process-recovery proof.

5. Android Developers — **Create Baseline Profiles**  
   https://developer.android.com/topic/performance/baselineprofiles/create-baselineprofile  
   Recommends critical-user-journey profile generation and measurement.

6. Android Developers — **Macrobenchmark**  
   https://developer.android.com/topic/performance/benchmarking/macrobenchmark-overview  
   Supports startup and Compose runtime/frame measurements.

7. Android Developers — **Measure Baseline Profiles with Macrobenchmark**  
   https://developer.android.com/topic/performance/baselineprofiles/measure-baselineprofile  
   Supports comparison between profile-enabled and disabled compilation modes.

8. Firebase — **Receive messages on Android**  
   https://firebase.google.com/docs/cloud-messaging/android/receive-messages  
   Supports the signal/refetch test model by documenting foreground/background delivery and callback constraints.

## Integration and fault testing

9. Testcontainers for .NET — **PostgreSQL module**  
   https://dotnet.testcontainers.org/modules/postgres/

10. Testcontainers for .NET — **RabbitMQ module**  
    https://dotnet.testcontainers.org/modules/rabbitmq/

11. Testcontainers for .NET — **Redis module**  
    https://dotnet.testcontainers.org/modules/redis/

12. Testcontainers for .NET — **ASP.NET Core / WebApplicationFactory**  
    https://dotnet.testcontainers.org/examples/aspnet/

13. Testcontainers for .NET — **Toxiproxy**  
    https://dotnet.testcontainers.org/modules/toxiproxy/  
    Supports deterministic latency/timeout/connection fault injection.

## Messaging

14. RabbitMQ — **Consumer Acknowledgements and Publisher Confirms**  
    https://www.rabbitmq.com/docs/confirms  
    Publisher confirms and consumer acknowledgements are distinct data-safety mechanisms.

15. RabbitMQ — **Quorum Queues**  
    https://www.rabbitmq.com/docs/quorum-queues  
    Recommends publisher confirms/manual ACK and describes quorum/dead-letter behavior.

## Load/performance

16. Grafana k6 — **Executors**  
    https://grafana.com/docs/k6/latest/using-k6/scenarios/executors/

17. Grafana k6 — **Constant arrival rate**  
    https://grafana.com/docs/k6/latest/using-k6/scenarios/executors/constant-arrival-rate/

18. Grafana k6 — **Open vs closed models**  
    https://grafana.com/docs/k6/latest/using-k6/scenarios/concepts/open-vs-closed/

19. Grafana k6 — **Thresholds**  
    https://grafana.com/docs/k6/latest/using-k6/thresholds/

20. Grafana k6 — **Built-in metrics**  
    https://grafana.com/docs/k6/latest/using-k6/metrics/reference/

## Observability

21. OpenTelemetry — **Messaging semantic conventions**  
    https://opentelemetry.io/docs/specs/semconv/messaging/messaging-spans/  
    Message creation context should propagate so producer and consumer traces can be correlated.

---

# 29. Freeze checklist for Doc 03

Before promoting to **ACCEPTED/FROZEN**:

- [ ] every `RHI-001..031` maps to A/X proof;
- [ ] every `RHL-001..006` has bounded eventual proof;
- [ ] every observable critical `ARCH-RH-*` maps to a test/review;
- [ ] real PostgreSQL is used for reservation/OCC proof;
- [ ] real Redis is used for projection reorder proof;
- [ ] real RabbitMQ/container profile is used for ACK/confirm/redelivery proof;
- [ ] duplicate/reorder tests do not rely only on mocks;
- [ ] faultpoints exist for UNKNOWN and crash windows;
- [ ] concurrency tests use barriers/controlled synchronization;
- [ ] process-death test is stronger than Activity rotation;
- [ ] API 36 edge-to-edge/predictive-back/adaptive checks exist;
- [ ] Driver FGS/permission lifecycle is verified;
- [ ] Compose accessibility checks/manual TalkBack are planned;
- [ ] PIN/precise-location/privacy scan included;
- [ ] invariant auditor checks final authority state;
- [ ] performance workloads record hardware/config/seed/commit;
- [ ] no performance result is predeclared as achieved;
- [ ] k6 open/closed model chosen intentionally;
- [ ] raw evidence retained, not only screenshots;
- [ ] M0/M1/M2/Core/M3 gates match Docs 00–02;
- [ ] final demo can reset deterministically;
- [ ] demo has fallback if external map/geocoding is unavailable;
- [ ] report claims do not exceed tested topology/scale;
- [ ] reuse/provenance remains in Doc 04, not evidence semantics.

> **North star:** every important claim must answer:  
> **What can fail? Where is the authority? How do we force that failure deterministically? What final assertion proves the invariant rather than merely showing a plausible UI?**
