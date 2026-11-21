# B-W16 rehearsal results (automated, local checkpoint)

Date: 2026-11-21. Local checkpoint W15 `2dd0cf0`, source `e97dbaa`. No team
release commit/tag exists, so these are preliminary local-checkpoint
rehearsals, not release proof. Human/physical rehearsal remains **NOT_RUN**.

## 1. Contention rehearsal ×3 (B-W16-05, supports CON-01)

Method: three independent `dotnet test` invocations of
`ContentionCurveTests.E01_ContentionCurve_ExactlyOneWinner_AtEveryLevel`. Each
invocation starts its own disposable PostgreSQL 18.6 container and seeds a fresh
AVAILABLE Driver per trial. Within one invocation: N ∈ {1,10,25,50,100}, three
repetitions each = 15 trials. Total: 45 trials across three independent runs.

Raw: `raw/rehearsals/contention/run{1,2,3}/` (console, TRX, 15 JSON each).

| Run | Trials | Winners=1 | Conflicts=N−1 | Invariant violations | Durable-state failures |
|---|---:|---:|---:|---:|---:|
| 1 | 15 | 15/15 | 15/15 | 0 | 0 |
| 2 | 15 | 15/15 | 15/15 | 0 | 0 |
| 3 | 15 | 15/15 | 15/15 | 0 | 0 |

Every JSON records the winner's exact reservation in the Driver row, one
history row (active) and no phantom assignment. Example p95 (ms, three reps):
run2 N=10: 81.3/47.6/43.9; N=50: 260.1/206.1/216.6; N=100: 759.0/444.8/553.2.
Run 1 N=100 included host-load outliers (1.8–3.3 s); latency is not the claim
and is host-specific.

## 2. UNKNOWN rehearsal ×3 (B-W16-06, supports UNKNOWN release check)

Method: three independent invocations of
`ReservationReconciliationTests.CommitThenLostResponse_DurableR1BlocksD2_AndSameR1Reconciles`
on a fresh PostgreSQL container per run.

Each run asserts the timeline: claim/attempt persisted `IN_FLIGHT`; Driver
commit happens; the response is suppressed (`TimeoutException`); Matching
attempt becomes `UNKNOWN` with the same `ReservationId`; `StartAsync` for the
next ordinal is blocked (`LocalState`), the next attempt stays `READY` and the
next Driver stays `AVAILABLE`; reconciliation queries the original identity and
finalizes `RESERVED` with exactly one Driver history row and unchanged attempt
identities. Result: **3/3 PASS** (raw:
`raw/rehearsals/unknown/run{1,2,3}/`).

Operator-facing framing: UNKNOWN is “outcome not known yet”, never “rejected”;
the next candidate is intentionally blocked until authoritative reconciliation.

## 3. Stale release (B-W16-03 support)

`LateCompensationCannotReleaseANewerReservationOrRewriteHistory` (real
PostgreSQL): PASS. Raw: `raw/stale-release/` (console + TRX).

## 4. Progressive deterministic fixture (B-W16-04 support)

Two independent runs (`raw/progressive/`, `raw/progressive-run2/`), each
regenerating fixtures and 24 result JSONs, asserting invariants before export.

- Current-tree determinism: all four fixture files byte-identical between runs.
- Fixture SHA-256 (current): `4fa5ab73…` (50), `10b1240d…` (100), `7ec0a18e…`
  (300), `f99679dc…` (500).
- All non-timing metrics match the W13 corrected table exactly (0 mismatches,
  12 dataset/policy rows).
- **Recorded discrepancy:** the historical W13 fixture files contain a
  different embedded `Hash` label than the current harness recomputes, even
  though the seed/size/evaluatedAt/driver arrays are byte-identical (only the
  Hash line differs) and downstream metrics match. The cause of the historical
  label difference is not conclusively identified; this is recorded rather than
  hidden. It does not change the measured results, but the W16 report does not
  claim byte-for-byte fixture reproduction with W13.

## 5. Human and physical status

```text
B_W16_CONTENTION_REHEARSALS_3X: PASS (automated)
B_W16_UNKNOWN_REHEARSALS_3X: PASS (automated)
B_W16_HUMAN_DEMO_REHEARSAL: NOT_RUN
B_W16_HUMAN_ORAL_DRILL: PENDING
B_W16_PHYSICAL_DEVICE: NOT_RUN
```

Automated runs do not substitute for a human demonstration. The operator
runbook (`demo-runbook.md`) supports the real session once scheduled.

## 6. Provenance note

The E01 raw JSON `metadata.commit` is `"unknown"` in the three initial
rehearsals because the harness reads an optional `W13_COMMIT` environment
variable that was not set. The source is verified by Git: W16 parent `2dd0cf0`
(tree `cfc2b29`), source `e97dbaa` (tree `5271ebf`); the harness source is
unchanged from the reviewed tree. A separate CON-01 run with
`W13_COMMIT=e97dbaa…` is stored under `raw/con01/` so the release-gate record
is self-describing.
