# W15 evidence index and manifest audit (B-W15-10)

Frozen source: `caced235e9195a84e9baa5ab3fdd00a49bdd4e18`
(tree `a040c360f24397d8cb96bb0fb892c8f810175152`). Parent W14 checkpoint;
stacked on unmerged PR #101 reviewed `8d4f596`.

## 1. Artifact inventory

| Artifact | Role | Source / command | Provenance |
|---|---|---|---|
| `README.md` | package/status/freeze audit | this checkpoint | committed W15 |
| `task-matrix.md` | 10-task status | this checkpoint | committed W15 |
| `driver-authority.md` | B-W15-03 report | Driver code at frozen tree | committed W15 |
| `redis-projection.md` | B-W15-04 report | Driver/Matching projection code | committed W15 |
| `reservation-and-fencing.md` | B-W15-05 report | claim/finalize/release code | committed W15 |
| `unknown-reconciliation.md` | B-W15-06 report | reconciliation code + W12 R1–R3 | committed W15 |
| `progressive-matching.md` | B-W15-07 report | progressive policy/service | committed W15 |
| `performance-methodology.md` | B-W15-08 method | W13 corrected evidence | committed W15 |
| `performance-results.md` | B-W15-08 results | W13 + W14 measured data | committed W15 |
| `threats-to-validity.md` | B-W15-09 | measured scope | committed W15 |
| `clean-clone-regression.md` | B-W15-02 | clean clone at frozen SHA | committed W15 |
| `raw/clean-clone/build.log`, `build.exit` | Release build proof | `dotnet build ... -c Release --no-incremental -m:1` | captured in clean clone |
| `raw/clean-clone/` | initial W14-source campaign (found the outbox race) | first clean clone | retained findings |
| `raw/clean-clone-final/` | final campaign at `e97dbaa`; per-project logs, TRX, exits, WSL child run, Android zip | final clean clone | committed W15 |
| `raw/clean-clone-final/wsl/` | Linux-only child-process tests at the same tree | WSL Ubuntu | committed W15 |
| `raw/clean-clone-final/android-jvm-results.zip` | 643 JVM XML reports | final clean clone | committed W15 |
| `evidence-manifest.json` | sizes/SHA-256 | generated from committed bytes | verified against Git blobs |
| `../w14-ha-mobile/` | W14 HA/mobile evidence | W14 checkpoint | immutable |
| `../w13-performance/`, `../w12-w13-review-repair/` | performance/repair evidence | W12/W13 | immutable historical |
| `../w12-observability-resilience/` | W12 telemetry/resilience evidence | W12 | immutable historical |
| `../../scripts/test/w14-broker-failure.py` | HA harness | W14 source commit | immutable |

## 2. Manifest audit rules applied

1. Every manifest path exists in the committed tree (verified via `git show`).
2. Sizes and SHA-256 are computed over the exact captured bytes; the package's
   local `.gitattributes` (`* -text`) prevents Git EOL conversion from changing
   the hash subject.
3. Historical evidence is referenced, not copied or rewritten; original W12/W13
   raw files and manifests are unchanged.
4. Missing evidence remains explicit: no 3-node quorum campaign, no device run,
   no team release commit, no remote CI result.
5. New W15 runs are stored separately under `raw/`; they never replace
   historical measurements.

### Historical manifest audit (read-only)

| Manifest | Artifacts | Missing | Hash matches | Notes |
|---|---:|---:|---:|---|
| W12 observability/resilience | 15 | 0 | 15 | exact |
| W13 performance | 245 | 0 | 179 exact, 66 EOL-only | the 66 differences are exclusively CRLF↔LF checked-out bytes; LF→CRLF normalization reproduces every recorded SHA; no content mismatch |
| W12/W13 review repair | 606 | 0 | 606 | exact |

This confirms the W13 lineage note and does not rewrite any original file.

## 3. Layer labels

| Claim | Layer |
|---|---|
| Driver FSM/OCC/authority | code + real PostgreSQL tests |
| Redis projection | code + real Redis tests; derived-only |
| Reservation/fencing/UNKNOWN | real PostgreSQL + controlled transport faults |
| Progressive policy | deterministic simulation; not real-service |
| E01/E03/E04 | real PostgreSQL/RabbitMQ; in-process or container service |
| E02 | real Driver image HTTP + k6 open model |
| W14 broker restart | real RabbitMQ single node, not quorum |
| Mobile | JVM only; device NOT_RUN |

## 4. Verification commands

```bash
# Recompute manifest hashes from the committed tree
python - <<'PY'
import hashlib, json, subprocess, pathlib
root = pathlib.Path('evidence/member-b/w15-freeze-report')
m = json.loads((root/'evidence-manifest.json').read_text())
for a in m['artifacts']:
    blob = subprocess.run(['git','show','HEAD:evidence/member-b/w15-freeze-report/'+a['path']],capture_output=True,check=True).stdout
    assert len(blob)==a['bytes'] and hashlib.sha256(blob).hexdigest()==a['sha256'], a['path']
print('manifest OK', len(m['artifacts']))
PY
```

## 5. External references

- PR #101: https://github.com/minhqng/ride-hailing-dispatch-platform/pull/101
  (OPEN, not draft, not merged at verification; head `8d4f596`).
- Team release commit/tag: **absent**; `TEAM_BACKEND_RC: PENDING`.
- C 3-node cluster: **absent**; `BLOCKED_BY_C_TOPOLOGY`.
- Remote CI: `WAIVED_DUE_TO_BILLING`; no green claim.

## 6. Post-review correction overlay

F-01/F-02/F-03/F-04 corrections are recorded in
`../w14-w16-review-correction/README.md`. The historical W15 manifest remains
bound to the original W15 checkpoint; the correction manifest is canonical for
the corrected report bytes. The original W15 raw evidence is unchanged.
