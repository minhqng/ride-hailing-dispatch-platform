# B-W16 — Final validation and defense package

Branch: `feature/B-W16-final-validation-defense`
Worktree: `D:/ride-hailing-b-w16`
Parent: W15 `2dd0cf07f5dc5078c6e22d264d07d8e211f2d1df`
(tree `cfc2b297020dff70c3bb558202fd0a14bba773a9`); source `e97dbaa`
(tree `5271ebf`). Stacked on the reviewed PR #101 head `8d4f596`; PR #101 is
merged, with its delivery content integrated as `e4cd079`.

No remote mutation by this package. No B release tag exists or was created.

## Status

```text
B_W16_CON01_RELEASE: NOT_RERUN_AT_ba89548 (preliminary local PASS at the B checkpoint)
B_W16_UNKNOWN_RELEASE: NOT_RERUN_AT_ba89548 (preliminary local PASS at the B checkpoint)
B_W16_STALE_RELEASE: NOT_RERUN_AT_ba89548 (preliminary local PASS at the B checkpoint)
B_W16_PROGRESSIVE_FIXTURE: NOT_RERUN_AT_ba89548 (preliminary local PASS at the B checkpoint)
B_W16_CONTENTION_REHEARSALS_3X: PASS (automated) / human NOT_RUN
B_W16_UNKNOWN_REHEARSALS_3X: PASS (automated) / human NOT_RUN
B_W16_MOBILE_WALKTHROUGH: PASS (contract) / TEAM_DEPENDENCY
B_W16_DEFENSE_MATERIAL: PASS / human oral PENDING
B_W16_PERFORMANCE_BUNDLE: PASS
B_W16_CONTRIBUTION_AND_TAG: VERIFIED (no B tag; delivery merged)
B_W16_BACKUP: PASS
B_W16_B_PACKAGE_READY: YES
TEAM_M3: NOT_PROVEN
```

Release baseline gate (2026-11-26): the integrated baseline is `main`
`ba89548` (code tree `bd01832`), tagged `v1.0.0`; no B tag exists. PR #101
(W12-W13) and PR #105 (W14-W16) are merged; their delivery content is integrated
as `e4cd079` and `a9c4a2c`; no PR is open. B W16 introduced no production source
change beyond the reviewed head (test/harness/evidence only). The four
release-specific reruns were not re-executed at `ba89548`; they remain
preliminary checkpoint evidence, not an integrated-baseline PASS.

## Result highlights

- CON-01 self-describing run: 15/15 trials (N=1…100 ×3) one winner/N−1
  conflicts, zero violations, exact durable final state (`raw/con01/`).
- Contention rehearsals: 3 independent runs × 15 trials = 45/45 valid, zero
  violations; host latency dispersion recorded.
- UNKNOWN rehearsals: 3 independent runs, 3/3 pass (commit → lost reply →
  UNKNOWN → next blocked → same R reconciles).
- Stale release: pass (`stale-reservation`; newer binding untouched).
- Progressive fixture: two current runs byte-identical; primary non-timing
  metrics match W13 at published precision (8 rows exact; 4 uncapped rows within
  rounded historical precision); the historical embedded-Hash label differs by
  LF/CRLF canonicalization. See `../w14-w16-review-correction/README.md`.
- Clean-clone regression (W15): 1532/1532 suite pass across environment split,
  643 Android JVM tests.
- Backup package: hash-verified.

## Files

| File | Purpose |
|---|---|
| `task-matrix.md` | 11-task status and acceptance matrix |
| `release-regression.md` | release gate, CON-01, UNKNOWN, stale release, fixture |
| `rehearsal-results.md` | 3× contention / 3× UNKNOWN / human status |
| `demo-runbook.md` | operator sequence (real + deterministic lanes) |
| `defense-q-and-a.md` | 25-question oral defense pack |
| `mobile-walkthrough.md` | searching/expanding/unknown/recovering/no-driver flow |
| `performance-bundle.md` | E01–E04/M/W14 bundle audit and missing entries |
| `contribution-ledger.md` | ancestry, authors, PRs, tag state |
| `final-evidence-index.md` | artifact/source map |
| `backup/backup.zip` + `backup/backup.sha256` + `backup/README.md` | portable verified backup |
| `raw/` | rehearsal logs/TRX/JSON, stale release, progressive runs, CON-01 |
| `evidence-manifest.json` | sizes/SHA-256 for this package |

## Reproduction

```bash
bash scripts/test/w16-rehearsals.sh           # 3× contention + 3× UNKNOWN
# CON-01 self-describing
W13_COMMIT=e97dbaa… W13_EVIDENCE_DIR=<dir> dotnet test \
  tests/Driver.Tests/Driver.Tests.csproj -c Release \
  --filter "FullyQualifiedName~E01_ContentionCurve_ExactlyOneWinner_AtEveryLevel"
# Stale release and progressive fixture commands are in release-regression.md
```

## Boundaries

This package created no release tag and performed no merge, deployment or
production relay; the leader integrated the reviewed delivery into `ba89548`.
No 3-node quorum, physical device, A/C/D approval or human rehearsal is claimed.
Remote CI is `WAIVED_DUE_TO_BILLING`.
