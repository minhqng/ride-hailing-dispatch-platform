# Performance results (B-W15-08)

Source: W13 corrected evidence at `../w13-performance/` and
`../w12-w13-review-repair/w13/`, plus W14 runs in
`../w14-ha-mobile/raw-results/run1/`. All figures are host-specific; no SLO is
claimed.

## 1. E01 — Contention (real PostgreSQL, in-process production reserve)

| N | p50 ms (3 runs) | p95 ms (3 runs) | winners | conflicts | violations |
|---|---|---|---|---|---|
| 1 | 136.3 / 19.2 / 15.7 | same | 1 | 0 | 0 |
| 10 | 54.1 / 42.8 / 39.5 | 96.1 / 72.3 / 65.5 | 1 | 9 | 0 |
| 25 | 99.3 / 98.7 / 94.4 | 166.2 / 190.1 / 153.5 | 1 | 24 | 0 |
| 50 | 208.1 / 158.7 / 159.7 | 348.4 / 286.4 / 285.9 | 1 | 49 | 0 |
| 100 | 394.2 / 329.5 / 351.3 | 658.0 / 592.3 / 622.7 | 1 | 99 | 0 |

Every run: exactly one RESERVED Driver row at version 1, one active history
row, one active reservation, typed conflicts for all losers. Conflict is
control flow.

## 2. E02 — k6 open-model Driver reserve

| Offered/s | Achieved HTTP/s | Iterations | Reserved | p50 ms | p95 ms (mean) | p99 ms |
|---|---|---|---|---|---|---|
| 10 | 10.00–10.03 | 300–301 | same | 8.69–8.85 | 9.79–10.20 | 11.94–16.74 |
| 25 | 25.00–25.03 | 750–751 | same | 7.93–8.03 | 8.81–9.40 | 10.17–11.18 |
| 50 | 50.00 | 1,500 | same | 7.86–8.00 | 9.06–9.23 | 10.19–10.24 |
| 100 | 100.01 | 3,001 | same | 7.70–7.80 | 8.86–9.33 | 10.55–11.34 |

`reserved_success == iterations`; zero HTTP errors, business conflicts, or
dropped iterations. Durable invariants held in every run. Post-baseline 50/s
confirmation: p95 9.11 ms < 15 ms threshold. This is internal reserve-call
latency, not full ride assignment.

## 3. E03 — Consumer scaling (Matching intake)

Historical 3-run mean vs final-source single campaign:

| Consumers | Historical mean msg/s | Final-source total-start msg/s | Inputs/rounds/receipts | Redelivery delta |
|---:|---:|---:|---|---:|
| 1 | 79.103 | 96.525 | 2000/2000/2000 | 0 |
| 2 | 125.867 | 130.581 | 2000/2000/2000 | 0 |
| 4 | 125.383 | 126.939 | 2000/2000/2000 | 0 |

2→4 plateaus on this shared host. Zero duplicates.

## 4. E04 — Consumer absence backlog

Historical corrected runs: backlog 594–599, drain 14.65–15.00 s, 922–926
completed, 325–328 arrivals during drain; inputs=rounds=receipts=1,000;
duplicates 0. The rate identity is retrospective only.

New W14 run (corrected accounting, F-01): 1,000 routed. At the attach snapshot:
660 published, 180 inputs completed, sampled queue depth 591 (587 ready + 4
unacked). 340 messages were published after the snapshot (≈379 by the
configured rate if the management counter lagged), so the attach-to-final window
included ongoing publishing. Remaining total work at attach including future
arrivals was 820 = 1,000 − 180; attach-to-final settlement was 15.183 s;
publisher-join-to-final was 7.607 s. Observed completion throughput: the raw
`serviceRatePerSecond` is 54.00609 msg/s (54.00777 recomputed from the rounded
15.183 s); this is a mixed-window observation, not an independent
service-capacity estimate (`NOT_MEASURED`). Final 1,000/1,000/1,000; duplicates
0; same-lifetime redelivery delta 0; no violations. The fixed-λ 205 s
counterfactual is retained in raw JSON but is not a valid recovery estimate.
See `../w14-w16-review-correction/corrected-consumer-absence-accounting.md`.

## 5. M01–M05 — Progressive vs nearest-only (deterministic simulation)

Equal attempt budget (35), three runs per cell, mean of run means:

| Drivers | Policy | Success | Attempts | Mean distance m | Compute ms |
|---:|---|---:|---:|---:|---:|
| 50 | nearest | 0.156667 | 32.092 | 2176.975 | 0.047 |
| 50 | progressive | 0.155000 | 29.257 | 2132.081 | 0.064 |
| 100 | nearest | 0.208333 | 31.882 | 1673.638 | 0.049 |
| 100 | progressive | 0.208333 | 31.820 | 1673.638 | 0.091 |
| 300 | nearest | 0.263333 | 30.977 | 983.291 | 0.194 |
| 300 | progressive | 0.263333 | 30.977 | 983.291 | 0.311 |
| 500 | nearest | 0.303333 | 30.212 | 720.203 | 0.274 |
| 500 | progressive | 0.303333 | 30.212 | 720.203 | 0.418 |

Progressive/nearest mean-compute ratios: 1.3528, 1.8364, 1.6062, 1.5252 for
50/100/300/500. Mean-of-medians at 500 nearest = 820.696 m (distinct from the
mean of run means, 720.203 m).

Uncapped nearest sensitivity: success 0.155/0.302/0.858/1.000 with
37.2/61.3/104.2/94.6 attempts at 50/100/300/500 — a different work-cost series,
not the equal-budget comparison.

**Observed null result:** under equal attempt budget, Progressive and capped
nearest-only are similar on success/attempts; Progressive spends more compute.
No superiority claim is made. Stage progress alone is not evidence of better
dispatch.

## 6. W14 HA observations (durability, not performance)

| Scenario | Result |
|---|---|
| Single-node broker restart during drain | 400/400/400 durable; 0 duplicates; 0 violations; reconnect; first zero-ready poll at 0.737 s (upper-bound observation, not a controlled drain duration) |
| Consumer absence | 1,000/1,000/1,000 durable; 0 duplicates; 15.183 s attach-to-final settlement (includes ongoing publishing; 820 remaining total work including future arrivals, 591 sampled queue depth) |

Cross-restart redelivery counter: NOT_MEASURED (broker statistics reset). No
quorum/HA throughput claim.

## 7. Evidence pointers

- E01 raw: `../w13-performance/contention/raw-results/` (15 JSON records).
- E02 raw: `../w13-performance/k6/raw-results/`, invalid exploratory runs
  retained under `k6/invalid-run1/`.
- E03/E04 raw: `../w13-performance/consumer-scaling/raw-results/`,
  `../w13-performance/backlog-recovery/raw-results/`; corrective evidence under
  `../w12-w13-review-repair/w13/`.
- Progressive raw: `../w13-performance/progressive-vs-nearest/raw-results/`,
  corrected tables `../w12-w13-review-repair/w13/corrected-*.csv`.
- W14: `../w14-ha-mobile/raw-results/run1/`.
