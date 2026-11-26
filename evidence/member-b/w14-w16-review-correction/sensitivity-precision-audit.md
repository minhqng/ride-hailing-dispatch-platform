# F-04 — Progressive sensitivity precision audit

Status: corrected for F-04-R1. No dataset, seed, algorithm, raw measurement or
historical file was changed.

## Sources

| Source | Path (from this directory) | Bytes | SHA-256 | Role |
|---|---|---:|---|---|
| W13 original summary | `../w13-performance/progressive-vs-nearest/comparison-summary.csv` | 2006 | `0758b42e7aacd88ea7aafc95c7d420eafc3ee7534377159f938a1f1696ab16e9` | Original uncapped non-timing means at published 4 decimals |
| W13 per-run table | `../w13-performance/progressive-vs-nearest/comparison.csv` | 4484 | `25639a4b3632e399f7b9a653c5c011a088e40cdcad22e39ff71f0c2242bf3e86` | Per-run values; uncapped distance stored at 1 decimal |
| W13 rounded-derived table | `../w12-w13-review-repair/w13/corrected-uncapped-statistics.csv` | 658 | `b37aab16556b21d6045edcc0afb592f9d25ac2d10a102b9a40877992e81bdd1a` | Reconstruction from the rounded per-run table; not the original W13 summary |
| W16 summary | `../w16-final/raw/progressive/progressive-vs-nearest/comparison-summary.csv` | 2006 | `2289dbe884a1a8ba7d1c3d9aa2d6ccf4c951867c14e7f6a89fd742305da42428` | W16 comparison summary |

## 1. Primary equal-budget comparison — 8 rows

The eight nearest-only/Progressive non-timing rows agree at the **published
W16 four-decimal precision**. They are not identical at unrounded numeric
precision. The maximum absolute difference against the full-precision W13
corrected table is **0.0000374937**, below half of one four-decimal unit
(**0.00005**). At four decimals, every non-timing value in the eight rows
reproduces the corresponding W16 summary value.

| Size | Policy | Max absolute difference |
|---:|---|---:|
| 50 | nearest-only | 0.0000345 |
| 50 | progressive | 0.0000333 |
| 100 | nearest-only | 0.0000369 |
| 100 | progressive | 0.0000369 |
| 300 | nearest-only | 0.0000333 |
| 300 | progressive | 0.0000333 |
| 500 | nearest-only | 0.0000375 |
| 500 | progressive | 0.0000375 |

The equal-attempt null result is unchanged; this comparison supports it.

## 2. Uncapped sensitivity — two distinct historical baselines

All rows below are `nearest-only-uncapped`.

### 2.1 Original W13 summary (Source 1)

The W16 uncapped non-timing values reproduce the **original W13
`comparison-summary.csv`** exactly at its published four-decimal precision for
all four dataset sizes. "Exact" means the published four-decimal numbers; it
does not mean byte-identical raw datasets or unrounded internal values.

| Size | Success W13 original | Success W16 | Attempts W13 original | Attempts W16 | Mean distance m W13 original | Mean distance m W16 |
|---:|---:|---:|---:|---:|---:|---:|
| 50 | 0.1550 | 0.1550 | 37.2217 | 37.2217 | 2194.3555 | 2194.3555 |
| 100 | 0.3017 | 0.3017 | 61.2633 | 61.2633 | 2086.9647 | 2086.9647 |
| 300 | 0.8583 | 0.8583 | 104.1900 | 104.1900 | 2042.6184 | 2042.6184 |
| 500 | 1.0000 | 1.0000 | 94.6117 | 94.6117 | 1559.3761 | 1559.3761 |

All differences are 0.0 at four decimals; the published strings are identical.

### 2.2 Rounded-derived reconstruction (Source 2)

`corrected-uncapped-statistics.csv` is a separate reconstruction from the
per-run values in `comparison.csv`, which were previously rounded. It is not
the original W13 summary and must not be described as the sole historical
baseline.

| Size | Metric | W13 original | W16 | W13 rounded-derived | Diff W16 − original | Diff W16 − rounded | Per-run precision | Rounding bound |
|---:|---|---:|---:|---:|---:|---:|---|---:|
| 50 | success | 0.1550 | 0.1550 | 0.1550 | 0 | 0 | 4 decimals | 0.00005 |
| 50 | attempts | 37.2217 | 37.2217 | 37.22 | 0 | +0.0017000 | 2 decimals | 0.005 |
| 50 | mean distance m | 2194.3555 | 2194.3555 | 2194.3333 | 0 | +0.0221667 | 1 decimal = 0.1 m | 0.05 m |
| 100 | success | 0.3017 | 0.3017 | 0.3016666667 | 0 | +0.0000333 | 4 decimals | 0.00005 |
| 100 | attempts | 61.2633 | 61.2633 | 61.26 | 0 | +0.0033000 | 2 decimals | 0.005 |
| 100 | mean distance m | 2086.9647 | 2086.9647 | 2087.0000 | 0 | −0.0353000 | 1 decimal = 0.1 m | 0.05 m |
| 300 | success | 0.8583 | 0.8583 | 0.8583333333 | 0 | −0.0000333 | 4 decimals | 0.00005 |
| 300 | attempts | 104.1900 | 104.1900 | 104.19 | 0 | 0 | 2 decimals | 0.005 |
| 300 | mean distance m | 2042.6184 | 2042.6184 | 2042.6333 | 0 | −0.0149333 | 1 decimal = 0.1 m | 0.05 m |
| 500 | success | 1.0000 | 1.0000 | 1.0000 | 0 | 0 | 4 decimals | 0.00005 |
| 500 | attempts | 94.6117 | 94.6117 | 94.61 | 0 | +0.0017000 | 2 decimals | 0.005 |
| 500 | mean distance m | 1559.3761 | 1559.3761 | 1559.3667 | 0 | +0.0094333 | 1 decimal = 0.1 m | 0.05 m |

Maximum absolute differences against the rounded-derived table: attempts
**0.0033**, mean distance **0.0353 m**, success **0.0000333**. All are within
the actual per-run rounding bounds below.

| Field | Per-run decimals | Per-run rounding bound | Three-run mean bound |
|---|---:|---:|---:|
| `success_rate` | 4 | 0.00005 | 0.00005 |
| `avg_attempts` | 2 | 0.005 | 0.005 |
| `avg_final_distance_m` | 1 | 0.05 m | 0.05 m |

Distance was rounded to **one decimal place (0.1 m)**, not two. A two-decimal
model would imply a 0.005 m bound and would not explain the observed 0.0353 m
difference.

## 3. Correct wording

```text
Primary equal-budget comparison:
The 8 non-timing rows agree at the published 4-decimal precision, rather than
being identical at unrounded numeric precision.

Original W13 uncapped summary:
The original W13 uncapped summary is reproduced exactly at its published
4-decimal precision for all four dataset sizes. "Exact" refers to that published
precision, not byte-identical raw datasets or unrounded internal values.

Rounded-derived W13 table:
Compared with the independently reconstructed table based on rounded per-run
W13 data, the W16 uncapped values have small, quantified differences consistent
with the actual per-run rounding precision (attempts 2 decimals; distance
1 decimal; success 4 decimals).

Not all 12 dataset/policy rows are numerically exact at unrounded precision.
```

The equal-attempt null result is preserved. No Progressive superiority is
claimed. The uncapped series is a different work-cost sensitivity series, not
the equal-budget comparison.
