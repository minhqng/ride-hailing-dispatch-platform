# Corrected Progressive/nearest statistics — evidence revision

Evidence level: DETERMINISTIC_SIMULATION. Equal-budget policies use identical
fixtures, eligibility and authority rules, with 35 maximum attempts. Each mean
below weights the three runs equally. Distance means average assigned Drivers
within each run before averaging runs; they are not pooled observation means.
Run medians/p95s are averaged quantiles, not pooled median/p95. CSV values retain
computed floating-point precision; this table rounds display values to six decimals.

| Drivers | Policy | Mean success rate | Mean attempts | Mean of run mean distance m | Mean of run medians m | Mean of run p95 distance m |
|---|---|---:|---:|---:|---:|---:|
| 50 | nearest-only | 0.156667 | 32.091667 | 2176.975435 | 2323.672370 | 3277.014363 |
| 50 | progressive-s0-s1-s2 | 0.155000 | 29.256667 | 2132.081121 | 2313.798750 | 2991.483966 |
| 100 | nearest-only | 0.208333 | 31.881667 | 1673.637718 | 1813.991523 | 2272.983614 |
| 100 | progressive-s0-s1-s2 | 0.208333 | 31.820000 | 1673.637718 | 1813.991523 | 2272.983614 |
| 300 | nearest-only | 0.263333 | 30.976667 | 983.291484 | 1086.969468 | 1365.531241 |
| 300 | progressive-s0-s1-s2 | 0.263333 | 30.976667 | 983.291484 | 1086.969468 | 1365.531241 |
| 500 | nearest-only | 0.303333 | 30.211667 | 720.203137 | 820.696312 | 1037.052081 |
| 500 | progressive-s0-s1-s2 | 0.303333 | 30.211667 | 720.203137 | 820.696312 | 1037.052081 |

| Drivers | Policy | Mean compute ms | Mean run p95 compute ms | Mean S0 / S1 / S2 | Mean no-driver | Mean stale excluded | Mean utilization |
|---|---|---:|---:|---|---:|---:|---:|
| 50 | nearest-only | 0.047066 | 0.048433 | 31.333333 / 0.000000 / 0.000000 | 168.666667 | 400.000000 | 0.764228 |
| 50 | progressive-s0-s1-s2 | 0.063672 | 0.069467 | 2.333333 / 9.333333 / 19.333333 | 169.000000 | 770.000000 | 0.756098 |
| 100 | nearest-only | 0.049358 | 0.066533 | 41.666667 / 0.000000 / 0.000000 | 158.333333 | 1600.000000 | 0.563063 |
| 100 | progressive-s0-s1-s2 | 0.090643 | 0.141067 | 3.666667 / 12.000000 / 26.000000 | 158.333333 | 2847.000000 | 0.563063 |
| 300 | nearest-only | 0.193593 | 0.256800 | 52.666667 / 0.000000 / 0.000000 | 147.333333 | 8600.000000 | 0.249605 |
| 300 | progressive-s0-s1-s2 | 0.310947 | 0.440333 | 9.000000 / 9.000000 / 34.666667 | 147.333333 | 15505.666667 | 0.249605 |
| 500 | nearest-only | 0.273896 | 0.320233 | 60.666667 / 0.000000 / 0.000000 | 139.333333 | 12400.000000 | 0.169935 |
| 500 | progressive-s0-s1-s2 | 0.417734 | 0.517233 | 11.333333 / 10.333333 / 39.000000 | 139.333333 | 21136.333333 | 0.169935 |

| Drivers | Progressive / nearest mean compute ratio |
|---|---:|
| 50 | 1.352802241 |
| 100 | 1.836445537 |
| 300 | 1.606187030 |
| 500 | 1.525154575 |

Compute ratios divide the mean Progressive AvgPolicyComputeMs by the mean nearest
AvgPolicyComputeMs. They do not average per-run ratios. Fixed policy order and
asymmetric warmup/JIT exposure make these exploratory host measurements.

The experiment measures policy computation, not full assignment latency.
Per-trip assignment-time quantiles and pooled distance quantiles are NOT_MEASURED.
The canonical assignment-time requirement remains NOT_MEASURED.

One geographic fixture family is sampled at four sizes, with three authority
seeds per size. These are not three independent geography datasets. Before Driver
consumption, SHA256-first-byte modulo 100 yields 45/256 conflict, 30/256 rejection
and 181/256 success (17.578125%, 11.71875%, 70.703125%); later consumption changes
observed outcomes. The old 15/10/75 probability description was inaccurate.

Equal-attempt comparisons are primary. Under this model Progressive and capped
nearest-only can perform similarly; neither universally dominates. Stage progress
does not establish superiority. The uncapped sensitivity comparison spends more
attempts and can reach farther Drivers. It has different work cost.

## Uncapped sensitivity (rounded historical CSV aggregates)

| Drivers | Mean success rate | Mean attempts | Mean of run mean distance m |
|---|---:|---:|---:|
| 50 | 0.155000 | 37.220000 | 2194.333333 |
| 100 | 0.301667 | 61.260000 | 2087.000000 |
| 300 | 0.858333 | 104.190000 | 2042.633333 |
| 500 | 1.000000 | 94.610000 | 1559.366667 |

Uncapped historical individual observations and JSON results are unavailable;
its source CSV has rounded per-run values. No exact pooled statistics are claimed.
The equal-budget table uses full retained JSON aggregate precision.

## Fixture lineage

| Drivers | Whole fixture-file SHA-256 | Embedded canonical dataset hash |
|---|---|---|
| 50 | 9a8e449c62b822fcbc2eda3c84c2b462dec170e21b6b3a9e002038e501bb8aed | 79b39caffd180d8294d39865867532b3a38850767a07e31b96df77952cc8240b |
| 100 | 9bba1f6082d0c6f228b678f8f9cf1c849d3acd2451c1f3cb0016c34e0f4fde44 | 2cf255183dcdf8139eb8618ca69e030050aa830c093e2ab37b4a35136d48ce38 |
| 300 | c712fb475306039c501b54cca3590ac0a6bd9899dc38e09013bf523a279712c2 | 440e99d75a14c058fc6116af5abb7ae6b23958ceef154be4ec9c2fb40190c164 |
| 500 | 2a2b6f278558804465c15ba173cf09bc13557fd2fac924f423e8cbbee53a2f13 | 9b601c491e926610a0f32bb434575e67392a6c217d2c461c81733be312ab71d8 |

Embedded hashes cover canonical dataset serialization; whole-file hashes cover
the retained fixture bytes. They are different hash subjects.

Source: historical `../../w13-performance/progressive-vs-nearest/`. Raw files and
the original manifest are unchanged. Regenerate with `python scripts/check-progressive-statistics.py`;
verify with `--check`. `--audit-historical` intentionally exits nonzero to reproduce
the old publication's mean-as-median label and incomplete compute interval.
A/C interpretation review remains PENDING; this is not a production SLO claim.
