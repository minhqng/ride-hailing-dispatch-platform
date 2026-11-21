# B-W15 task matrix

Checkpoint parent: W14 `caced235e9195a84e9baa5ab3fdd00a49bdd4e18`
(tree `a040c360f24397d8cb96bb0fb892c8f810175152`), itself stacked on PR #101
reviewed `8d4f596` (still open/unmerged). W15 frozen validation source is
`e97dbaac539dc58e902f7ca77d8b5e308788b348` (tree
`5271ebfacf9c37c0af49745c1b44bf36f18d708b`): the W14 source plus one test-only
outbox settlement-wait correction. No production behavior changed.

| Task | Deliverable | Status | Evidence |
|---|---|---|---|
| B-W15-01 | Feature freeze / dead experiment cleanup | **PASS** | freeze-audit section in `README.md`; no unsafe deletion; one test-only outbox race corrected (`e97dbaa`) with 3/3 reruns; immutable W12/W13 evidence untouched |
| B-W15-02 | Clean-clone Driver/Matching regression | **PASS** | `clean-clone-regression.md`; clean clone at `e97dbaa`; Release build; 10 projects; Android JVM; Linux child-process class under WSL |
| B-W15-03 | Driver authority report | **PASS** | `driver-authority.md` |
| B-W15-04 | Redis derived-read-model report | **PASS** | `redis-projection.md` |
| B-W15-05 | Reservation/fencing report | **PASS** | `reservation-and-fencing.md` (stale-release timeline) |
| B-W15-06 | UNKNOWN reconciliation report | **PASS** | `unknown-reconciliation.md` |
| B-W15-07 | Progressive Matching report | **PASS** | `progressive-matching.md` |
| B-W15-08 | Performance methodology/results | **PASS** | `performance-methodology.md`, `performance-results.md` |
| B-W15-09 | Threats to validity | **PASS** | `threats-to-validity.md` |
| B-W15-10 | Evidence manifest audit | **PASS** | `evidence-index.md`, `evidence-manifest.json`; hashes verified |

## Acceptance

```text
B_W15_FEATURE_FREEZE: PASS
B_W15_CLEAN_CLONE: PASS
B_W15_DRIVER_REPORT: PASS
B_W15_REDIS_REPORT: PASS
B_W15_FENCING_REPORT: PASS
B_W15_UNKNOWN_REPORT: PASS
B_W15_PROGRESSIVE_REPORT: PASS
B_W15_PERFORMANCE_REPORT: PASS
B_W15_THREATS_TO_VALIDITY: PASS
B_W15_MANIFEST: PASS

B_W15_B_PACKAGE_READY: YES
TEAM_BACKEND_RC: PENDING (no team release commit/tag available)
```

## External gates

```text
C_3NODE_QUORUM: BLOCKED_BY_C_TOPOLOGY (carried from W14)
A_RIDER_REVIEW: PENDING
D_PLATFORM_REVIEW: PENDING
TEAM_RELEASE_CANDIDATE: PENDING
PHYSICAL_DEVICE_E2E: NOT_RUN
```

No A/C/D approval, remote CI green, release tag or deployment is claimed.
