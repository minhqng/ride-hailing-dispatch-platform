# Progressive Matching algorithm (B-W15-07)

Source: `ProgressiveMatchingPolicy`, `ProgressiveMatchingService`,
`MatchingComputation`, `CandidateEligibility`, `CandidateRanker`,
`MatchingRoundSnapshot`.

## 1. Deterministic ordering

Within a stage:

1. **Eligibility first**: authoritative status AVAILABLE, optional capability,
   freshness within the stage threshold, no duplicate driver, valid observed
   version; projection-only candidates remain advisory.
2. **Rank**: distance ascending, then `DriverId` ordinal ascending as total
   tie-break. Culture, dictionary order, Redis enumeration and scheduling never
   affect the order.
3. **Cap after ordering**: the stage budget truncates the ranked result; the
   discovery scan bound is never below the budget.

The same input set + policy version yields the same order (RHI-015). Malformed
distances/versions are rejected loudly, never silently ranked.

## 2. Stages S0/S1/S2

Frozen `progressive-v1` defaults:

| Stage | Radius | Candidate budget | Purpose |
|---|---:|---:|---|
| S0 | 1,000 m | 5 | nearest-first, cheap |
| S1 | 3,000 m | 10 | expansion |
| S2 | 6,000 m | 20 | final expansion |

Validation requires strictly increasing radii, nondecreasing budgets, scan
bounds and freshness thresholds, equal required capability, and bounded values.
Faster/route-time ETA and ML/RL are deliberately not implemented; this is
deterministic course-scale dispatch, not production SOTA.

## 3. Stage monotonicity and snapshots

- A stage opens only when `stageNo == CurrentStage + 1`; `stageNo <= current`
  is a replay; skipping or going back returns `STAGE_ORDER`/fenced and cannot
  mutate.
- The stage transition is guarded by the round workflow revision; concurrent
  workers converge to one canonical snapshot.
- The ranked candidate set is frozen into an immutable `MatchingRoundSnapshot`
  (policy determinants, distances, captured-at, observed version, dense
  ordinals). It carries no reservation identity or status; the attempt ledger
  owns those.
- Replays never recompute or overwrite a persisted snapshot.

## 4. Attempt budget and unresolved gates

- Each candidate becomes one dense-ordered attempt (ordinal) in the stage; the
  attempt ledger persists before the Driver network call.
- A successor attempt can be claimed only if all earlier ordinals are
  conclusively REJECTED and no attempt is IN_FLIGHT, UNKNOWN or RESERVED.
- A stage advances only when its attempts are conclusively exhausted; an
  UNKNOWN attempt blocks both further candidates and the next stage until
  reconciled (`MatchingAttemptClaimService`).
- There is no global "hedging" or parallel candidate reservation; one logical
  attempt owns the reservation identity at a time.

## 5. Stale candidates and no-driver terminal

- Candidates outside the stage freshness threshold are excluded and counted;
  an incomplete Redis scan is unavailable, never an empty set.
- Every candidate is revalidated against Driver authority at reserve time; a
  stale projection cannot win.
- After S2 exhaustion with no success, the round becomes `NO_DRIVER` and the
  production relay emits `MatchingFailed`; Trip owns `MATCH_FAILED`. This is a
  legal terminal outcome, not an error. A later stale discovery or old round
  result cannot overwrite it.

## 6. What the W13 experiments show (and do not show)

Primary comparison is equal-attempt budget across 50/100/300/500 synthetic
Drivers. Under the frozen fixtures:

- success rates and attempt counts are indistinguishable at 300 and 500
  Drivers; small differences at 50/100 are within noise/seed variation;
- Progressive spends more policy-compute time (ratios ~1.35–1.84×) and
  examines more candidates/stale entries;
- an uncapped nearest-only sensitivity series spends more attempts (~3×) and
  reaches farther drivers (higher success at large populations);
- no universal winner is claimed; stage progress alone does not establish
  superiority.

The experiment is a deterministic simulation of policy computation, not a real
marketplace or full assignment-time measurement.

## 7. Verified evidence

- `Matching.Tests`: 389 tests including stage ordering, replay without Redis,
  concurrent convergence, incomplete scan, cancellation fencing, terminal
  no-driver and boundary invariants.
- W13 M01–M05 simulation fixtures (four dataset sizes, three seeds) and
  corrected statistics in
  `../w12-w13-review-repair/w13/corrected-progressive-summary.md`.
- W14/W16 deterministic fixture runs re-execute the frozen policy tests and
  assert invariants before any export.
