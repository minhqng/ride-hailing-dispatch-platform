# E02 — k6 Open-Model Driver Reserve Workload (B-W13-02/03/04)

Question: under a fixed offered arrival rate to the authenticated Driver reserve
API, does the real service sustain the offer with bounded latency and zero
correctness violations, and how does latency move from 10 to 100 req/s?

Hypothesis: the reserve path is DB-bound but lightly loaded at course scale;
achieved rate should track the offer and p95 should stay in the low
milliseconds with no errors or duplicate reservations.

Environment: real Driver image `b-w13-driver:3f39fac` built from this commit,
PostgreSQL 18.6, Redis 8.10.2, isolated Docker network, k6 `grafana/k6:0.54.0`
with `constant-arrival-rate`. No production endpoint or data is used.

Dataset: 5000 pre-seeded AVAILABLE Drivers per rate, unique deterministic
`(driver, trip, reservation)` identities per iteration (per-run ID offset), expected
version 0.

Independent variable: offered rate 10, 25, 50, 100 req/s; 30 s per stage after a
10 s warmup at 10 req/s. Controlled: same image, database, host, scenario, VU
limits (50 pre-allocated, 200 max), and no coordinated omission (open model).

Metrics: achieved HTTP rate, iterations, dropped iterations, error rate,
p50/p95/p99/max latency, reserved successes, business conflicts, CPU/memory,
DB connections, post-load durable invariants. Correctness threshold: checks
rate > 0.99 and zero invariant violations. Latency thresholds are set only after
the baseline.

Run count: **3 measured runs per offered rate** (12 rate runs) plus a
post-baseline confirmation at 50 req/s. Invalid exploratory runs are retained
in `k6/invalid-run1/` and are not used for claims.

Raw output: `raw-results/run{1,2,3}/summary-*.json`, `k6-*.log`,
`invariants-*.txt` (plus `invariants-corrected-*.txt` for run2/run3 where the
host-path parser was corrected from the retained summary and DB counters),
`resources-*.csv`, `db-connections-*.csv`, `run1/thresholds.json`.

## Results (3 runs; range shown, mean p95)

| Offered | Achieved HTTP/s | Iterations | Reserved | p50 ms | p95 ms (mean) | p99 ms | max ms |
|---|---|---|---|---|---|---|---|
| 10 | 10.00–10.03 | 300–301 | same as iterations | 8.69–8.85 | 9.79–10.20 (10.03) | 11.94–16.74 | 17.12–54.16 |
| 25 | 25.00–25.03 | 750–751 | same as iterations | 7.93–8.03 | 8.81–9.40 (9.10) | 10.17–11.18 | 14.32–57.53 |
| 50 | 50.00 | 1500 | 1500 | 7.86–8.00 | 9.06–9.23 (9.15) | 10.19–10.24 | 24.94–50.61 |
| 100 | 100.01 | 3001 | 3001 | 7.70–7.80 | 8.86–9.33 (9.11) | 10.55–11.34 | 58.07–86.53 |

`reserved_success == iterations` in every run; no business conflicts or
validation failures were emitted. Post-load durable invariants for every run:

```text
db_reserved_rows == k6_reserved_success
db_history_rows == db_active_history_rows == db_reserved_rows
duplicate_active_trip_rows = 0
negative_decisions = 0
```

Resource observations (per-run samples): Driver CPU ~7–8% at 10 req/s and
~42–64% at 100 req/s; PostgreSQL ~1.5–2.5% and ~14–23%; 7–10 database sessions.
Latency stays flat around 8–10 ms p95 across the range; no saturation inflection
was observed at 100 req/s in this environment.

## Post-baseline thresholds (B-W13-04)

Baseline 50 req/s p95 = 9.06 ms (rounded to 10 ms). Derived confirmation
threshold: p95 < 15 ms. A separate 50 req/s confirmation run measured
p95 = 9.11 ms and passed; all post-load invariants held. This threshold
describes the measured host/environment, not a production SLO.

## Limitations

- Single host, single Driver replica; no gateway, network partition or real
  mobile client is included.
- The dataset pre-seeds AVAILABLE rows; the workload measures reserve
  write/lock behavior, not discovery or Trip admission.
- Higher rates were not attempted because 100 req/s was the canonical ceiling
  and no latency degradation indicated a need for more headroom.
- The raw `invariants-r*.txt` in run2/run3 contain `k6_reserved_success=0`
  because the host-path parser failed there; the DB counters in those files are
  valid, and `invariants-corrected-r*.txt` recomputes the match from the
  retained k6 summaries. The runner now converts the results path with
  `cygpath` before invoking Python.
