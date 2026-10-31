# B-W13 Experiment Design

Every experiment below records the required fields. Correctness assertions are
always active; performance thresholds are derived only after a baseline.
Production business logic was not changed for any experiment.

## E01 — Contention curve

```text
Question: Does one contested AVAILABLE Driver produce exactly one winner at
          N = 1, 10, 25, 50, 100, and how does latency scale?
Hypothesis: Row-lock serialization yields one winner and N-1 typed conflicts;
            p50/p95 grow with queueing but invariants never fail.
Environment: real PostgreSQL 18.6, in-process production ReserveDriverService,
             Docker Desktop host, serialized collection.
Dataset: one seeded AVAILABLE Driver per run; N distinct trips/reservations;
         expected version 0.
Independent variable: N.
Controlled variables: image, service, driver version, database, host, seed 0.
Metrics: winners, conflicts, p50/p95 wall-clock, DB row/version/reservation,
         history rows, invariant violations.
Correctness assertions: winners=1; conflicts=N-1; one RESERVED row; one active
         history row; no unexpected outcome class; zero invariant violations.
Run count: 3 measured repetitions per level (15 runs).
Raw-output path: contention/raw-results/
Limitations: one host, one row, no HTTP/gateway; first N=1 run includes warmup.
```

## E02 — k6 open-model Driver reserve API

```text
Question: At a fixed offered rate (10/25/50/100 req/s), does the authenticated
          Driver service sustain the offer with bounded latency and zero
          correctness violations?
Hypothesis: Achieved rate tracks the offer; p95 remains low; every success is a
            durable unique reservation; no conflicts or duplicates.
Environment: Driver image b-w13-driver:3f39fac, PostgreSQL 18.6, Redis 8.10.2,
             isolated Docker network, k6 0.54.0 constant-arrival-rate.
Dataset: 5000 pre-seeded AVAILABLE Drivers per rate; unique deterministic
         identities per iteration; 30 s per stage after 10 s warmup.
Independent variable: offered rate.
Controlled variables: image, DB, host, scenario, VU limits, identity scheme.
Metrics: achieved rate, iterations, dropped iterations, errors, p50/p95/p99,
         reserved successes, CPU/memory, DB connections, durable invariants.
Correctness assertions: checks>0.99; reserved=iterations; DB reserved/history
         rows equal successes; zero duplicates/negative decisions.
Run count: 3 per rate (12 rate runs) + 1 post-threshold confirmation at 50 req/s.
Raw-output path: k6/raw-results/
Limitations: single host/replica, no gateway/network/mobile; pre-seeded rows.
Note: exploratory invalid run preserved in k6/invalid-run1/:
      (1) Git-Bash path rewriting prevented k6 from loading the script;
      (2) reused trip/reservation identities across rates caused business
      conflicts. Neither is used in any claim.
```

## E03 — Consumer scaling

```text
Question: Does the production Matching intake consumer scale 1→2→4 instances
          without duplicate business effects or redelivery?
Hypothesis: Competing consumers raise throughput; receipts/round uniqueness keep
            exactly one effect per message.
Environment: Matching image b-w13-matching:3f39fac, PostgreSQL 18.6,
             RabbitMQ 4.3.6-management, isolated Docker network.
Dataset: 2000 valid RideRequested messages per scenario, unique Trip/message ids.
Independent variable: consumer count.
Controlled variables: backlog, envelope, prefetch, image, DB, broker, host.
Metrics: drain time, achieved consumption rate, queue depth, redelivery,
         CPU/memory, DB connections, durable input/round/receipt rows.
Correctness assertions: inputs=rounds=receipts=backlog; duplicates=0;
         redelivery delta=0.
Run count: 3 measured runs per consumer count.
Raw-output path: consumer-scaling/raw-results/
Limitations: B-owned intake consumer, not C's Payment/Notification topology;
         shared host/DB and per-host background workers bound 4-consumer scaling.
```

## E04 — Outage/backlog recovery

```text
Question: With no consumer and λ=50/s for an outage, how large is the backlog
          and how does one consumer drain it; do redelivery/duplicates appear?
Hypothesis: B grows with λ×T; once μ>λ the backlog drains; the simple formula is
            only valid while arrivals continue.
Environment: same stack as E03; one consumer.
Dataset: 1000 valid RideRequested messages published over 20 s (50/s).
Independent variable: consumer presence (absent during outage, one during drain).
Controlled variables: λ, publish window, image, DB, broker, host.
Metrics: routed, backlog at attach, outage until attach, drain time, μ,
         effective λ, redelivery, durable counts, duplicates.
Correctness assertions: inputs=rounds=receipts=published; duplicates=0;
         redelivery delta=0; no reservation minted; no terminal round reopened.
Run count: 3 measured runs.
Raw-output path: backlog-recovery/raw-results/
Limitations: consumer absence, not broker loss; one host/consumer; stats lag
         handled by stable-backlog wait and durable counts.
```

## M01–M05 — Nearest-only versus Progressive

```text
Question: Under a frozen Driver universe, trips and authority rule, how do
          nearest-only and production Progressive S0/S1/S2 compare?
Hypothesis: Staged radius widening changes ordering/attempt distribution and
          may trade success against attempts/distance; neither is universal.
Environment: deterministic in-process simulation using production eligibility,
          ranking and progressive policy; no real authority/network call.
Dataset: 50/100/300/500 Drivers sampled from one 500-Driver universe, seed
         20261031, frozen hashes; 200 fixed trips.
Independent variable: policy (nearest-only primary with equal attempt budget,
         progressive, and uncapped nearest-only sensitivity).
Controlled variables: dataset, trips, authority model, attempt budget for the
         primary comparison, distance ranking.
Metrics: success, attempts, stage distribution, final distance, stale excluded,
         policy computation time, utilization, no-driver count.
Correctness assertions: identical frozen dataset/universe; one active assignment
         per Driver; stage coverage; no success on conflict/rejection.
Run count: 3 authority-seed repetitions per dataset/policy.
Raw-output path: progressive-vs-nearest/raw-results/
Limitations: deterministic simulation; authority probabilities not calibrated;
         no network latency; no release/re-entry between trips.
```
