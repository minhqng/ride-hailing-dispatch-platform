# B-W16 release regression (local checkpoint)

Date: 2026-11-21. W16 branch `feature/B-W16-final-validation-defense`,
parent W15 `2dd0cf07f5dc5078c6e22d264d07d8e211f2d1df`
(tree `cfc2b297020dff70c3bb558202fd0a14bba773a9`); source tree `e97dbaa`.

## 1. Release baseline gate

| Gate item | Result |
|---|---|
| Team release commit | **ABSENT** — no frozen team backend release SHA provided |
| Team release tag | **ABSENT** — local and remote tag lists empty |
| PR #101 | OPEN, not draft, not merged, head `8d4f596`, 26 commits, 900 files |
| D PRs #102/#103/#104 | OPEN, unmerged, stacked D branches (heads 3843765 / 11bec18 / 1c6ad36) |
| Production-equivalent config | compose/integration overlay unchanged since `8d4f596` |
| Source after review | no production source changes; diff `8d4f596..2dd0cf0` touches tests/harness/evidence/plans only |
| Exact checkpoint | `2dd0cf0` / tree `cfc2b29`; source `e97dbaa` / tree `5271ebf` |

Because the team release commit is unavailable, every release-specific result
below is **PENDING_RELEASE_COMMIT**; the executed runs are preliminary evidence
on the latest correct local checkpoint, not final release proof. No tag was
fabricated.

## 2. B-W16-01 — CON-01 contention

Scenario: one Driver `AVAILABLE`, N simultaneous reserves with distinct
`(trip, reservation)` identities and the same expected version; real
PostgreSQL, production `ReserveDriverService`; N = 1, 10, 25, 50, 100; three
repetitions per level. Executed three independent times (one per rehearsal) via
`ContentionCurveTests.E01_ContentionCurve_ExactlyOneWinner_AtEveryLevel`.

Assertions (per run): exactly one winner, exactly N−1 typed conflicts, Driver
row RESERVED with the winner's reservation, exactly one active history row, no
phantom assignment, no corrupted version, zero invariant violations.

Preliminary result: **PASS** on the local checkpoint. The self-describing
CON-01 run (`raw/con01/`, `W13_COMMIT=e97dbaa…`) recorded 15/15 trials with
one winner and N−1 typed conflicts at every level, zero invariant violations,
zero durable-state failures, and the winner's exact reservation in the Driver
row. p95 at N=100 was 635.5/374.5/320.0 ms across the three repetitions; at
N=10 78.0/51.2/66.5 ms (host-specific, not a SLO). Release rerun remains
pending.

## 3. B-W16-02 — UNKNOWN after commit

Scenario: Driver reserve commits, response is suppressed (controlled transport
fault), Matching records UNKNOWN, the next candidate/stage is blocked, no new
identity is minted; reconciliation queries the original identity and finalizes
one legal assignment with one Driver history row. Executed via
`ReservationReconciliationTests.CommitThenLostResponse_DurableR1BlocksD2_AndSameR1Reconciles`
(real Driver + Matching PostgreSQL) three independent times.

Preliminary result: **PASS**; raw logs/TRX in `raw/rehearsals/unknown/run{1,2,3}/`.
Release rerun remains pending.

## 4. B-W16-03 — stale release

Executed `DriverCompensationTests.LateCompensationCannotReleaseANewerReservationOrRewriteHistory`
(real PostgreSQL): old reservation released, newer reservation active, late
cleanup for the old identity returns `stale-reservation`, the newer binding and
version are untouched, no ON_TRIP release, no resurrection of the old
reservation; a query for the old identity reports historically released while
the current one remains active.

Preliminary result: **PASS** (`raw/stale-release/`). Release rerun remains
pending.

## 5. B-W16-04 — Progressive deterministic fixture

Executed `Matching.Tests.ProgressiveExperimentTests.M01_M05_FrozenDatasets_NearestOnly_Versus_Progressive`
with `W13_EVIDENCE_DIR` pointed at `raw/progressive/`. The harness regenerates
the four frozen dataset files and 24 result JSONs, asserts invariants before
export, and compares equal-budget behavior.

Fixture SHA-256 regenerated on the current tree (CRLF):
`4fa5ab73…` (50), `10b1240d…` (100), `7ec0a18e…` (300), `f99679dc…` (500);
two independent W16 runs produced byte-identical fixtures. The 8 primary
nearest/progressive non-timing rows are equal at published 4-decimal precision;
the 4 uncapped sensitivity rows agree within the historical rounded reporting
precision (attempts ≤0.0033; mean distance ≤0.0353 m) and are not numerically
exact. Historical W13 fixtures are LF, so their file SHA-256 and embedded Hash
differ exactly by LF/CRLF canonicalization; parsed driver content matches after
EOL normalization and the original W13 frozen file remains valid. No raw
byte-for-byte cross-version reproduction is claimed. See
`../w14-w16-review-correction/fixture-hash-provenance.md` and
`../w14-w16-review-correction/sensitivity-precision-audit.md`.

Preliminary result: **PASS**; release rerun remains pending. Simulation does
not prove real-world dispatch quality.

## 6. Not executed at release scope

- No release-SHA rerun of the four scenarios (no release commit).
- No real 3-node quorum campaign (C dependency).
- No physical device demonstration.

Status: `B_W16_RELEASE_PROOF: PENDING`.
