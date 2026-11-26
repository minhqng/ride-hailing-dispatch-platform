# M01–M05 — Nearest-only versus Progressive Matching (deterministic simulation)

Question: under the same frozen Driver universe, trips and authority rule, how
does the nearest-only experiment policy compare with the production-equivalent
Progressive S0/S1/S2 policy on success, attempts, stage distribution, final
distance and stale-candidate exclusion?

Evidence level: **deterministic simulation**. Eligibility (`CandidateEligibility`),
ranking (`CandidateRanker`/`MatchingComputation`) and the stage policy
(`ProgressiveMatchingPolicy.Default`, S0 1000 m/5 candidates, S1 3000 m/10,
S2 6000 m/20) are the production implementations. Driver authority outcomes are
a deterministic hash model, not a real Driver/PostgreSQL call; no network latency
is modeled. This is not mixed with E01–E04 real-infrastructure claims.

## Datasets (B-W13-M01)

One master universe of 500 Drivers on the same 6 km square; sizes 50/100/300/500
are systematic samples of that universe. Each has the same construction seed
`20261031`, ~85% AVAILABLE, 5% OFFLINE, 5% RESERVED, 5% ON_TRIP, and 15% stale
locations among AVAILABLE. Frozen fixtures:

| Size | SHA-256 | Fixture |
|---|---|---|
| 50 | `79b39caffd180d8294d39865867532b3a38850767a07e31b96df77952cc8240b` | `fixtures/dataset-050.json` |
| 100 | `2cf255183dcdf8139eb8618ca69e030050aa830c093e2ab37b4a35136d48ce38` | `fixtures/dataset-100.json` |
| 300 | `440e99d75a14c058fc6116af5abb7ae6b23958ceef154be4ec9c2fb40190c164` | `fixtures/dataset-300.json` |
| 500 | `9b601c491e926610a0f32bb434575e67392a6c217d2c461c81733be312ab71d8` | `fixtures/dataset-500.json` |

Trips: 200 fixed pickup points per run, identical for every policy and dataset.

## Policies

- **Progressive** (production-equivalent): S0→S1→S2, distance-ascending ranking
  inside each stage, previously attempted Drivers excluded, stage advances only
  after conclusive authority rejections/conflicts, maximum 5+10+20 = 35 attempts.
- **Nearest-only (primary baseline)**: all eligible Drivers within the S2 radius
  in distance order, capped at the same 35 total attempts. This isolates ordering
  and radius without giving the baseline an unbounded attempt budget.
- **Nearest-only-uncapped (sensitivity series)**: same eligibility, no attempt
  cap. It is labeled separately and not the primary comparison.

Authority model (same for all policies): 15% of attempts are busy/conflict,
10% are rejected, 75% succeed; the bucket is `SHA-256(seed, tripId, driverId)`,
and a consumed Driver is unavailable to later Trips. Three repetitions use
authority seeds `20261031 + repetition`, so per-run dispersion is reported rather
than assuming identical samples.

## Results (mean over 3 runs; range for success/attempts)

| Size | Policy | Success | Avg attempts | p50/p95 final distance | p95 policy compute | Stage S0/S1/S2 | No-driver |
|---|---|---|---|---|---|---|---|
| 50 | nearest-only | 15.7% (14.0–16.5) | 32.1 (31.8–32.5) | 2177 / 3277 m | 0.048 ms | 31.3 / 0 / 0 | 168.7 |
| 50 | progressive | 15.5% (14.0–17.0) | 29.3 (29.0–29.6) | 2132 / 2991 m | 0.070 ms | 2.3 / 9.3 / 19.3 | 169.0 |
| 50 | nearest-only-uncapped | 15.5% (13.0–17.0) | 37.2 (36.8–37.8) | 2194 / 3608 m | 0.032 ms | 31.0 / 0 / 0 | 169.0 |
| 100 | nearest-only | 20.8% (20.0–21.5) | 31.9 (31.7–32.1) | 1674 / 2273 m | 0.067 ms | 41.7 / 0 / 0 | 158.3 |
| 100 | progressive | 20.8% (20.0–21.5) | 31.8 (31.6–32.0) | 1674 / 2273 m | 0.141 ms | 3.7 / 12.0 / 26.0 | 158.3 |
| 100 | nearest-only-uncapped | 30.2% (29.0–31.5) | 61.3 (61.0–61.7) | 2087 / 3404 m | 0.065 ms | 60.3 / 0 / 0 | 139.7 |
| 300 | nearest-only | 26.3% (24.0–28.5) | 31.0 (30.7–31.2) | 983 / 1366 m | 0.257 ms | 52.7 / 0 / 0 | 147.3 |
| 300 | progressive | 26.3% (24.0–28.5) | 31.0 (30.7–31.2) | 983 / 1366 m | 0.440 ms | 9.0 / 9.0 / 34.7 | 147.3 |
| 300 | nearest-only-uncapped | 85.8% (84.0–89.5) | 104.2 (99.4–107.8) | 2043 / 3459 m | 0.300 ms | 171.7 / 0 / 0 | 28.3 |
| 500 | nearest-only | 30.3% (29.5–32.0) | 30.2 (29.9–30.4) | 720 / 1037 m | 0.320 ms | 60.7 / 0 / 0 | 139.3 |
| 500 | progressive | 30.3% (29.5–32.0) | 30.2 (29.9–30.4) | 720 / 1037 m | 0.517 ms | 11.3 / 10.3 / 39.0 | 139.3 |
| 500 | nearest-only-uncapped | 100% | 94.6 (93.8–95.6) | 1559 / 2414 m | 0.314 ms | 200 / 0 / 0 | 0 |

Stale candidates excluded (run-1 values; stable across repetitions because they
depend only on the frozen dataset/trip/policy): nearest 400/1600/8600/12400 and
progressive 774/2865/15542/21242 for sizes 50/100/300/500. Progressive counts
stale candidates once per stage, hence the larger cumulative total.

## Interpretation (no universal winner)

- With the same attempt budget and production distance ranking, Progressive and
  nearest-only produce effectively identical assignment outcomes in this uniform
  workload. The staged radii and global exclusion concatenate to nearly the same
  distance-ordered candidate sequence; the measured difference is the stage
  bookkeeping and ~1.3–1.7× higher policy-computation time.
- The uncapped nearest-only sensitivity series shows the opposite trade-off:
  much higher success (up to 100% at 500 Drivers) at roughly 3× attempts and a
  substantially worse final distance (farther fallback candidates), with higher
  Driver utilization.
- Progressive reaches some assignments at S0/S1 (near candidates) while the
  primary baseline reaches the same candidates directly; stage distribution is a
  diagnostic, not evidence of superiority.
- Under this course-scale, uniform, conflict-sampled simulation, neither policy
  dominates. Progressive bounds attempt count and records stage progress;
  uncapped nearest-only buys success with more attempts and longer distances.

## Raw and chart-ready data

`comparison.csv` (per run), `comparison-summary.csv` (mean/min/max),
`raw-results/dataset-*-{nearest,progressive}-run*.json` (per-trip aggregate
metrics), `fixtures/dataset-*.json` (frozen inputs). No results were filtered.

## Limitations

- Deterministic simulation, not a real Driver/PostgreSQL authority or HTTP run;
  no network or matching-service scheduling latency is modeled.
- Authority conflict/rejection probabilities are fixed and not calibrated to
  production; they are identical across policies to preserve fairness.
- Drivers are not released between trips (one active assignment per run), so the
  utilization metric is bounded by the 200-trip horizon.
- The policy-compute timing is in-process and process-local, not a service SLO.
