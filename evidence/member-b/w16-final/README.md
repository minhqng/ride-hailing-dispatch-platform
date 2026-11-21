# B-W16 — Final validation and defense package

Branch: `feature/B-W16-final-validation-defense`
Worktree: `D:/ride-hailing-b-w16`
Parent: W15 `2dd0cf07f5dc5078c6e22d264d07d8e211f2d1df`
(tree `cfc2b297020dff70c3bb558202fd0a14bba773a9`); source `e97dbaa`
(tree `5271ebf`). Stacked on the unmerged PR #101 reviewed head `8d4f596`.

No remote mutation. No release tag exists or was created.

## Status

```text
B_W16_CON01_RELEASE: PENDING_RELEASE_COMMIT (preliminary local PASS)
B_W16_UNKNOWN_RELEASE: PENDING_RELEASE_COMMIT (preliminary local PASS)
B_W16_STALE_RELEASE: PENDING_RELEASE_COMMIT (preliminary local PASS)
B_W16_PROGRESSIVE_FIXTURE: PENDING_RELEASE_COMMIT (preliminary local PASS)
B_W16_CONTENTION_REHEARSALS_3X: PASS (automated) / human NOT_RUN
B_W16_UNKNOWN_REHEARSALS_3X: PASS (automated) / human NOT_RUN
B_W16_MOBILE_WALKTHROUGH: PASS (contract) / TEAM_DEPENDENCY
B_W16_DEFENSE_MATERIAL: PASS / human oral PENDING
B_W16_PERFORMANCE_BUNDLE: PASS
B_W16_CONTRIBUTION_AND_TAG: VERIFIED (tag pending)
B_W16_BACKUP: PASS
B_W16_B_PACKAGE_READY: YES
TEAM_M3: NOT_PROVEN
```

Release baseline gate: no team release commit/tag; PR #101 OPEN/unmerged; D
PRs #102–#104 open/unmerged; production source diff since the reviewed head is
empty (test/harness/evidence only). Release-specific reruns remain pending.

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

No release tag, no merge, no deployment, no production relay. No 3-node quorum,
physical device, A/C/D approval or human rehearsal is claimed. Remote CI is
`WAIVED_DUE_TO_BILLING`.
