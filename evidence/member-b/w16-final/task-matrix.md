# B-W16 task matrix

Release baseline gate: the team release commit/tag is **absent**. PR #101 is
OPEN/unmerged at `8d4f596`; D PRs #102/#103/#104 are open, unmerged, stacked on
each other. Local validation checkpoint: W15 `2dd0cf0` (tree `cfc2b29`), source
tree `e97dbaa`. Therefore release-specific re-runs are marked
`PENDING_RELEASE_COMMIT` and the executed results are explicitly preliminary
local-checkpoint evidence.

| Task | Deliverable | Status | Evidence |
|---|---|---|---|
| B-W16-01 | CON-01 contention on release commit | **PENDING_RELEASE_COMMIT** (preliminary local PASS) | `release-regression.md`; rehearsal run1 E01 JSON |
| B-W16-02 | UNKNOWN scenario on release commit | **PENDING_RELEASE_COMMIT** (preliminary local PASS) | rehearsal unknown run1 |
| B-W16-03 | Stale release on release commit | **PENDING_RELEASE_COMMIT** (preliminary local PASS) | stale-release run |
| B-W16-04 | Progressive deterministic fixture | **PENDING_RELEASE_COMMIT** (preliminary local PASS; metric parity; historical label differs by EOL canonicalization) | progressive run; correction overlay |
| B-W16-05 | Contention demo rehearsal ×3 | **PASS (automated, local checkpoint)**; human demo **NOT_RUN** | `rehearsal-results.md`; 3 independent E01 runs |
| B-W16-06 | UNKNOWN demo rehearsal ×3 | **PASS (automated, local checkpoint)**; human demo **NOT_RUN** | 3 independent lost-response runs |
| B-W16-07 | Mobile Progressive Matching explanation | **PASS (contract)** / visual **TEAM_DEPENDENCY** | `mobile-walkthrough.md` |
| B-W16-08 | Oral defense drill | **PASS (material)** / human oral **PENDING** | `defense-q-and-a.md` (25 questions) |
| B-W16-09 | Performance evidence bundle | **PASS** (missing 3-node/device entries explicit) | `performance-bundle.md` |
| B-W16-10 | Contribution/checkpoint/tag verification | **VERIFIED** ancestry/authorship; tag **PENDING_RELEASE_COMMIT** | `contribution-ledger.md` |
| B-W16-11 | Backup evidence package | **PASS** after independent hash verification | `backup/` + `backup-index.md` |

## Acceptance

```text
B_W16_CON01_RELEASE: PENDING_RELEASE_COMMIT
B_W16_UNKNOWN_RELEASE: PENDING_RELEASE_COMMIT
B_W16_STALE_RELEASE: PENDING_RELEASE_COMMIT
B_W16_PROGRESSIVE_FIXTURE: PENDING_RELEASE_COMMIT

B_W16_CONTENTION_REHEARSALS_3X: PASS (automated) / human NOT_RUN
B_W16_UNKNOWN_REHEARSALS_3X: PASS (automated) / human NOT_RUN
B_W16_MOBILE_WALKTHROUGH: PASS (contract) / TEAM_DEPENDENCY
B_W16_DEFENSE_MATERIAL: PASS
B_W16_HUMAN_ORAL_DRILL: PENDING
B_W16_PERFORMANCE_BUNDLE: PASS
B_W16_CONTRIBUTION_AND_TAG: VERIFIED (tag pending)
B_W16_BACKUP: PASS
B_W16_B_PACKAGE_READY: YES
TEAM_M3: NOT_PROVEN
```

## Cross-team state (verified read-only)

```text
PR101: OPEN, head 8d4f596, 26 commits, not merged
PR102: OPEN, head 3843765, base main
PR103: OPEN, head 11bec18, base feature/D-W12-pin-entry-presentation
PR104: OPEN, head 1c6ad36, base feature/D-W13-process-death-api36
Remote/local tags: none
C_3NODE_QUORUM: BLOCKED_BY_C_TOPOLOGY
A_REVIEW: PENDING
D_REVIEW: PENDING
DEVICE_E2E: NOT_RUN
```

No merge, tag, approval or deployment occurred. Release proof remains pending
on the team's final commit.
