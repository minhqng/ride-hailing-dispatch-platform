# Execution and negative-control ledger

Log names are relative to this validation directory; `w13/` paths are relative to the repair evidence root.

Final acceptance uses the frozen final-source runs and explicit expected-failure
controls. Earlier exploratory or failed setup records remain distinguishable.

| Retained record | Meaning and disposition |
|---|---|
| `r1-before.log`, `r2-before.log`, `r3-before.log` | Original defects reproduced: eight protocol failures, two stale-completion failures, and a synchronous observer escaping reserve. |
| `r3-driver-negative.log`, `r3-matching-negative.log` | Original-source exports reject the new throwing-observer oracles: four Driver failures and one Matching failure. These are expected discriminators. |
| `w12-integration-full.log` | The new lost-reply test initially expected Unresolved; the existing typed contract returns DependencyUnavailable. The assertion was aligned with `ReservationEvidence`; UNKNOWN/identity/database assertions remain. Corrected full integration passes. |
| `w12-matching-final.log` | The initial cancellation handler ignored its token and threw InvalidOperationException. A handler honoring cancellation now exercises the transport contract. Corrected full Matching passes. |
| `budget-provenance-before.log` | Two additional owned-budget regressions failed during final audit. Separate caller provenance fixes them; `budget-provenance-after.log` passes all 23 focused cases. |
| `pre-timeout-provenance-audit/` | Intentionally interrupted earlier final run, including the nullable release-log warning. It is not final acceptance. Remaining owned test containers were identified/stopped; the corrected source was rebuilt and fully retested. |
| `r6-original-invalid-outcome.json` | Original no-export simulation exited 0 after deliberately corrupting assignment cardinality. This reproduces missing invariant enforcement. |
| `r6-final-unwritable.log` | Deliberate export I/O failure exits nonzero after invariant enforcement. The normal absent/empty/valid-export paths pass. |
| `w13/k6-results/repair-run1/` | An overly strict short-warmup rate tolerance rejected the allowed boundary iteration. The revised declared gate accounts for one boundary iteration; the rejected raw run is retained. |
| `w13/corrected-consumer-results/drain-timeout-negative/` | The first live timeout exposed an incorrect measurement-error classification for a negative input-count difference. Its nonzero-only control receipt is insufficient for class validation. The corrected numeric-difference gate and v2/final controls explicitly require INVARIANT_FAILURE and an actual drain timeout. |
| `w13/runner-negative-controls/component-v1/`, `component-v2/` | Revisions of executable gate controls using mutated copies of real results. V2 records the corrected gate hash; every required invalid case exits nonzero. These are UNIT/COMPONENT, not synthetic load measurements. |
| `w13/runner-negative-controls/legacy-k6-exit/` | Extracted original function returns 0 although actual k6 exits 99. Original source is untouched. Repaired live threshold controls preserve exit 99. |
| `backend-tests-summary-initial-discovery.json` | Eight test projects under `backend/tests` passed, but discovery was incomplete. Solution metadata also owns Messaging/Security tests under `src/BuildingBlocks`; both were executed before final aggregation. The reproducible validation script now uses solution metadata. |
| `environment-failures/` | The supplemental Messaging command initially lacked the Docker socket, causing 28 fixture failures. The same 52 tests were rerun unfiltered with the proper Docker context and passed. No product/test assertion was changed. |
| `original-artifact-audit-initial-checkout.json` | Original W13 authored CRLF hashes differ from normalized Git/checkout LF bytes. Byte-exact original snapshots and a dual-hash ledger account for all 66 differences; original worktree manifests validate all 15/245 entries. |

All original benchmark artifacts and commits remain unchanged. Deliberately
invalid benchmark inputs/results are retained, not edited into passing runs.
Passing normal-suite totals count each final test identity once and exclude
expected-failure controls, earlier attempts and repeated focused executions.

## Captured whitespace

The unrestricted staged diff check reports CRLF and trailing whitespace in preserved raw logs, captures and extracted historical controls. These bytes are evidence subjects and were not reformatted. Maintained application source and repair scripts are checked separately; the manifest and index blob comparison verify exact captured bytes.
