# B-W15 — Feature freeze, clean-clone regression and report package

Branch: `feature/B-W15-freeze-report-evidence`
Worktree: `D:/ride-hailing-b-w15`
Frozen source: W14 checkpoint `caced235e9195a84e9baa5ab3fdd00a49bdd4e18`
(tree `a040c360f24397d8cb96bb0fb892c8f810175152`), stacked on the unmerged
PR #101 reviewed head `8d4f596` (Case A). Remote `main` remains
`f32aa6b14c441650242d603b039bf1f096861bd8`.

W15 adds one **test-only reproducibility correction** plus documentation and
evidence. No production, service or harness behavior changed. Frozen validation
source: `e97dbaac539dc58e902f7ca77d8b5e308788b348` (tree
`5271ebfacf9c37c0af49745c1b44bf36f18d708b`); the correction adds a bounded wait
for eventual outbox settlement to an existing test whose SENT assertions are
unchanged.

## Status

```text
B_W15_FEATURE_FREEZE: PASS
B_W15_CLEAN_CLONE: PASS
B_W15_REPORTS (driver/redis/fencing/unknown/progressive/performance/threats): PASS
B_W15_MANIFEST: PASS
B_W15_B_PACKAGE_READY: YES
TEAM_BACKEND_RC: PENDING (no team release commit/tag)
C_3NODE_QUORUM: BLOCKED_BY_C_TOPOLOGY
A/D_REVIEWS: PENDING
DEVICE_E2E: NOT_RUN
```

## B-W15-01 — Feature-freeze audit

Inventory scope: production and experiment paths introduced W12–W14, tracked
artifacts, diagnostics endpoints, test-only dependencies and duplicate
harnesses. Checks performed at the frozen tree:

| Candidate | Finding | Decision |
|---|---|---|
| Tracked build outputs (`bin/`, `obj/`) | 0 tracked files | Nothing to remove |
| Large tracked files (>1 MB) | 5, all historical evidence (3 k6 container logs, 2 TRX) | Retain; immutable evidence |
| Tracked secrets (`.env`, keys, credentials) | none | Nothing to remove |
| `.env` / local secrets | untracked; not present in clean clone | Correct |
| W14 test additions | current W14-04 evidence | Retain |
| NoDriver outbox assertion race | observed once in the first clean-clone run; relay claims by MessageId so terminal delivery can precede a progress row | **Corrected** in `e97dbaa`: bounded eventual-SENT wait; assertions unchanged; 3/3 focused reruns pass |
| `scripts/test/w14-broker-failure.py` | reproducible HA harness | Retain |
| W13 benchmark/harness sources | reproducible benchmark + repair lineage | Retain (must not delete) |
| W12/W13 evidence, manifests, lineage zips | immutable historical evidence | Retain; untouched |
| `/dev/matching/diagnostics/...` | `app.Environment.IsDevelopment()` only; W12-required diagnostics | Retain; not a production endpoint |
| Test-only packages | confined to `*.Tests` projects; not in service images | No release-output change needed |
| Duplicate benchmark scripts under review-repair lineage | copies are evidence of reviewed execution, not dead code | Retain |
| Dead/unreachable experiment code | none identified beyond retained evidence harnesses | No deletion |

Cleanup action: **none**. Every deletion candidate is either reproducible
evidence, required diagnostics, or historical lineage whose removal would
violate the freeze rules. The only executable change in W15 is the test-only
outbox wait correction described above (with focused regression), which does
not alter production behavior.

## Documents

| File | Purpose |
|---|---|
| `task-matrix.md` | 10-task status and acceptance |
| `driver-authority.md` | FSM, PostgreSQL authority, OCC, unsafe SELECT-then-UPDATE |
| `redis-projection.md` | derived discovery vs authoritative reservation |
| `reservation-and-fencing.md` | identity tuple, claim/finalize fencing, stale-release timeline |
| `unknown-reconciliation.md` | UNKNOWN lifecycle, circuit/timeout/redelivery interactions |
| `progressive-matching.md` | deterministic ordering, S0/S1/S2, monotonicity, null result |
| `performance-methodology.md` | load/measurement separation, corrected accounting |
| `performance-results.md` | E01–E04, progressive/nearest, W14 HA observations |
| `threats-to-validity.md` | explicit limits, reporting language |
| `clean-clone-regression.md` | exact clean-clone procedure and totals |
| `evidence-index.md` | artifact/source/provenance map |
| `evidence-manifest.json` | sizes and SHA-256 for every package artifact |
| `raw/clean-clone/` | initial W14-source campaign and discovered test race |
| `raw/clean-clone-final/` | final campaign at `e97dbaa`: build, 10 projects, TRX/log/exits, WSL child run, Android zip |

## Reproduction

```bash
# Clean clone at the frozen source
git clone --no-hardlinks D:/ride-hailing-b-w14 D:/rh-w15-clean
cd D:/rh-w15-clean && git checkout --detach caced235

# Backend
cd backend
dotnet build RideHailing.Backend.slnx -c Release --no-incremental -m:1
TESTCONTAINERS_RYUK_DISABLED=true dotnet test tests/<Project>/<Project>.csproj -c Release

# Android JVM
cd android
ANDROID_HOME=... ./gradlew :domain:test :data:testDebugUnitTest :presentation:testDebugUnitTest \
  --no-daemon --max-workers=1 --no-build-cache --rerun-tasks \
  -Pkotlin.compiler.execution.strategy=in-process
```

## Boundaries

The package is evidence for B-owned code and the local frozen checkpoint. It is
not a team release, does not claim quorum HA, physical device execution,
cross-team approval, remote CI green, a published tag or deployment. Remote CI
remains `WAIVED_DUE_TO_BILLING`.
