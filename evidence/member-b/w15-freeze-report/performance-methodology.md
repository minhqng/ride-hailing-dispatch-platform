# Performance methodology (B-W15-08)

This methodology describes the W13 campaign (reused `8d4f596` source and W13
harnesses), the W13 review corrections, and the W14 HA observations. Numbers
are in `performance-results.md`; limits are in `threats-to-validity.md`.

## 1. Experiment inventory

| ID | Question | Workload / layer | Repetitions |
|---|---|---|---|
| E01 | One AVAILABLE Driver, N simultaneous reserves with same expected version | production `ReserveDriverService` in-process, real PostgreSQL; N=1,10,25,50,100 | 3 per level (15 runs) |
| E02 | Fixed offered reserve arrival rate on the authenticated Driver API | k6 `constant-arrival-rate`, real Driver image, PostgreSQL, Redis; 10/25/50/100 req/s | 3 per rate + post-baseline 50 req/s confirmation |
| E03 | Matching intake consumer scaling | production Matching image, real RabbitMQ/PostgreSQL; 1/2/4 consumers, 2,000-message backlog | 3 per setting (historical) + one final-source campaign per setting |
| E04 | Consumer absence → backlog drain | same intake, 1,000 messages at 50/s, consumer absent ~10 s | 3 historical + one W14 run |
| M01–M05 | Progressive vs nearest-only policy | deterministic simulation, four synthetic populations (50/100/300/500) | 3 runs × 2 policies × 4 sizes |

## 2. Load and measurement separation

- **Configured offered load** is the k6 target rate (open model) or the tuned
  publisher rate in E03/E04; it is never reported as achieved throughput.
- **Actual achieved load** is iterations/second and routed/published counts.
  `dropped_iterations` is reported separately; drops mean the generator could
  not sustain the offer, not that the service processed less.
- **Latency** is measured at the exercised boundary: E02 is the internal
  authenticated Driver reserve HTTP call (not full CreateRide or end-to-end
  assignment time); E01 is in-process reserve call wall time including row-lock
  queueing; Matching policy compute is `AvgPolicyComputeMs`, not assignment
  time.
- **Business conflicts** (expected OCC conflicts, typed rejections) are control
  flow, not errors; **infrastructure errors** (transport, timeouts, 5xx) are
  reported separately.
- **Correctness counters** are durable-state assertions, not timing:
  reserved rows = successes, one history row per reservation, no duplicate
  active trip, no negative decisions, inputs = rounds = receipts, duplicate
  effects = 0.
- **Repeated trials**: 3 for every main condition; E02 additionally has a
  post-baseline confirmation; E01's first N=1 run is retained warmup.

## 3. Post-baseline thresholds

No SLO was invented first. After E02 established a 50 req/s p95 of ~9.06 ms,
a confirmation threshold of p95 < 15 ms was set for this host; the separate
confirmation run passed at 9.11 ms. This is an environment-specific check, not
a production SLO.

## 4. Corrected accounting and statistics

The W13 review corrected four interpretation errors; the original raw data and
manifests are unchanged:

1. **Drain identity is retrospective.** Both μ and λ_eff divide totals by the
   same observed drain T, so `B/(μ−λ_eff)=T` is an arithmetic identity, not an
   independent recovery prediction. Applying the configured 50/s offer to a
   window whose actual arrival rate differed is invalid; in the W14 run the
   attach-to-final window included ongoing publishing (≈340 messages were
   published after the attach snapshot). Independent recovery prediction is
   `NOT_MEASURED`.
2. **Mean is not median.** Distance means average assigned-driver distances
   within a run, then average runs; run medians/p95 are averaged quantiles, not
   pooled quantiles. Per-trip assignment-time quantiles and pooled distance
   quantiles are NOT_MEASURED.
3. **Policy compute is not full assignment.** `AvgPolicyComputeMs` measures
   the deterministic selection computation; network, authority reserve and
   Trip finalization are excluded.
4. **Consumer absence is not quorum node loss.** It proves durable intake
   recovery; W14 adds one-node-less broker failure only at single-node scope,
   and the canonical 3-node quorum campaign remains BLOCKED.

Additional limits: pre-consumption authority buckets are 45/256 conflict,
30/256 rejection, 181/256 success, not the earlier 15/10/75 description; one
geography family at four sizes is not three independent geographies; redelivery
must be measured with queue-scoped counters (historical zeros were
NOT_MEASURED), and broker-restart counters reset.

## 5. W14 HA observations (separate from performance)

- Single-node broker restart during intake drain: 400/400/400 durable settle,
  zero duplicates/violations, reconnect observed; the 0.737 s value is the
  first zero-ready poll (upper-bound observation), not a controlled drain
  duration.
- Consumer absence: 1,000/1,000/1,000 durable, zero duplicates; 15.183 s
  attach-to-final settlement including ongoing publishing; 820 remaining total
  work at attach including future arrivals, 591 sampled queue depth; observed
  completion throughput 54.00609 msg/s raw (54.00777 from rounded seconds) over
  a mixed window. Independent service capacity is `NOT_MEASURED`.
- Neither is a capacity benchmark or a quorum claim. The broker restart is not
  used for μ/λ estimates.

Post-review correction F-01/F-02:
`../w14-w16-review-correction/corrected-consumer-absence-accounting.md`,
`../w14-w16-review-correction/broker-restart-measurement-errata.md`.

## 6. Environment and commands

Versions: .NET SDK 10.0.403, PostgreSQL 18.6, Redis 8.10.2,
RabbitMQ 4.3.6-management, k6 0.54.0 (E02), Docker Desktop 29.8.2, Windows 11,
12 logical processors, single host. Reproducible scripts:

- `backend/tests/Driver.Tests/ContentionCurveTests.cs` (E01; set
  `W13_EVIDENCE_DIR` to export raw JSON);
- `evidence/member-b/w13-performance/k6/scripts/run-open-model.sh` (E02);
- `evidence/member-b/w13-performance/consumer-scaling/scripts/run-consumer-experiments.py`
  (E03/E04);
- `../w12-w13-review-repair/w13/scripts/` (corrected checkers);
- `scripts/test/w14-broker-failure.py` (W14 broker scenarios).
