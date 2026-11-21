# F-04 — Progressive sensitivity precision audit

Sources:
- W16: `../w16-final/raw/progressive/progressive-vs-nearest/comparison-summary.csv`
- W13 primary: `../w12-w13-review-repair/w13/corrected-progressive-statistics.csv`
- W13 uncapped: `../w12-w13-review-repair/w13/corrected-uncapped-statistics.csv`
  (the file states it is derived from the rounded historical per-run
  comparison; individual observations are unavailable).

## 1. Primary equal-budget comparison — 8 rows

The 8 nearest-only/Progressive non-timing rows are numerically equal at the
W16 summary's published 4-decimal precision. Maximum absolute differences
against the full-precision W13 corrected table are display rounding:

| Size | Policy | Max absolute difference across success, attempts, distance, stages, no-driver, utilization |
|---:|---|---:|
| 50 | nearest-only | 0.0000346 |
| 50 | progressive | 0.0000334 |
| 100 | nearest-only | 0.0000370 |
| 100 | progressive | 0.0000370 |
| 300 | nearest-only | 0.0000334 |
| 300 | progressive | 0.0000334 |
| 500 | nearest-only | 0.0000375 |
| 500 | progressive | 0.0000375 |

Conclusion: the primary equal-attempt comparison agrees at published precision.
This is the comparison that supports the documented null result.

## 2. Uncapped sensitivity — 4 rows

The uncapped historical table is rounded; the W16 values are not numerically
identical to it. They agree within the historical reporting precision:

| Size | W16 attempts | W13 rounded attempts | Diff | W16 mean distance m | W13 rounded distance m | Diff | W16 success | W13 success | Diff |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 50 | 37.2217 | 37.22 | +0.0017 | 2194.3555 | 2194.3333 | +0.0222 | 0.1550 | 0.1550 | 0 |
| 100 | 61.2633 | 61.26 | +0.0033 | 2086.9647 | 2087.0000 | −0.0353 | 0.3017 | 0.3017 | +0.00003 |
| 300 | 104.1900 | 104.19 | 0 | 2042.6184 | 2042.6333 | −0.0149 | 0.8583 | 0.8583 | −0.00003 |
| 500 | 94.6117 | 94.61 | +0.0017 | 1559.3761 | 1559.3667 | +0.0094 | 1.0000 | 1.0000 | 0 |

The differences are consistent with the historical table's stated rounding
(attempts to 2 decimals, distance to 2 decimals in the rounded source). They are
not evidence of a changed dataset or algorithm. Do not state that all 12 rows
match numerically exactly.

## 3. Correct wording

```text
Primary equal-budget comparison:
8 non-timing rows are equal at the published 4-decimal precision.

Uncapped sensitivity:
4 rows agree within the applicable historical rounded-reporting precision
(attempts ≤0.0033; mean distance ≤0.0353 m; success ≤0.000034).

Not all 12 dataset/policy rows are numerically exact.
```

The equal-attempt null result is preserved. No Progressive superiority is
claimed. The uncapped series is a different work-cost sensitivity series, not
the equal-budget comparison.
