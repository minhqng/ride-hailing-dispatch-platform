# Member B W12/W13 targeted repair - final report

Date: 2026-10-31, Asia/Saigon. Local Git only.

## A. Verdict

`B_W12_W13_R1_R8_FIXED_READY_FOR_FRESH_REVIEW`

All eight findings are repaired with discriminating controls. This means ready for a new independent review, not approval to merge or deploy. Detailed per-finding status, exact behavior-file lists and limitations: [findings-r1-r8.md](findings-r1-r8.md).

## B. Main before and after

| Ref | Before and after SHA | Before and after tree |
|---|---|---|
| Local main | c4cd1275f010a267891947d10bdca5190a95e491 | fb6aaa64e88f22b2b909954b38d372da954a3e41 |
| origin/main and live remote main read | f32aa6b14c441650242d603b039bf1f096861bd8 | 9f22c1a44f93c88e1dfc4bd755be74ee2a53188d |

No push, PR, merge, rebase, remote write or protected-ref update occurred. See [Git preservation](validation/git-preservation.json).

## C. Original identities and ancestry

W12: `f6372c4757a6a4e239e07e2cf6bc2f0f6d033337`, tree `05bc03b4ef7990633f12a2ee69f5781c47f804d0`.

W13: `1bf85164c19ea93419a030ab119572786069d217`, full tree `bde2e7d714632ce9eee808e8eb83e97ce60b5c71`. The supplied abbreviated tree was verified as its prefix.

The original five W12 and seven W13 commits remain unchanged ancestors. Both original branches/worktrees remain clean and untouched. [Audit](validation/original-artifact-audit.json).

## D. New branch, worktree and history

Branch: `leader/repair-b-w12-w13-review-findings`.
Worktree: `D:/ride-hailing-b-w12-w13-repair`.
Accepted final source: `5a10d8f04207ddb6dcc0d3d9e417220b8cf87df7`, tree `2760cd50e280ea72644bf869d57bc8a827d1e945`.
Final evidence-only commit is above this source; its exact SHA/tree is returned in the delivery message. No application, test or benchmark-runner source changes follow this source checkpoint.

```text
1bc1078 fix(matching): validate dependency replies before breaker success
370e12f fix(matching): fence circuit completions by admission generation
82e5562 fix(matching): reject incomplete reconciliation evidence
fc98b5f test(matching): cover registered recovery and shutdown ownership
4bf78a8 fix(observability): isolate telemetry from committed outcomes
297b5cb docs(observability): describe safe callbacks and breaker ownership
44d7101 docs(evidence): record integrated W12 repair validation checkpoint
c08293b docs(evidence): retain W12 regression and negative-control logs
d2814e3 test(perf): enforce progressive invariants before evidence export
290970d fix(perf): measure broker redelivery and enforce runner failure gates
617879d docs(perf): correct drain interpretation and distance statistics
030b810 fix(matching): distinguish dependency budget from caller cancellation
5a10d8f fix(observability): keep release logging nullable safe
```

## E. R1 - protocol classification

The old adapter reset health before parsing. Complete status/body/schema/required-field/outcome classification now records one completion. Repeated malformed/empty/unsupported/incomplete HTTP 200 replies open after five; invalid half-open replies reopen. Valid typed conflicts retain the existing reset policy. Protocol uncertainty cannot confirm rejection or create a fresh ReservationId. Explicit status-based 400 validation and reserve 404 behavior remains compatible.

The original eight malformed-body cases fail in `validation/r1-before.log`. The composed real-PostgreSQL test commits Driver R, returns malformed HTTP, opens the breaker, retains Matching UNKNOWN, and reconciles that exact R to RESERVED with one history row. [Proof](w12/malformed-protocol-proof.md).

## F. R2 - generation and cancellation ownership

Admissions are owner/generation-bound, single-completion leases. Opening, probe acquisition/cancellation and recovery advance generations. Old success/failure/cancellation/disposal cannot alter newer state; one current probe owns recovery. HTTP calls are not serialized globally and no stale-lease collection is retained.

Controlled HTTP tasks and manual time reproduce old failures. An additional final-audit regression distinguished the application's dependency-budget token from caller/shutdown cancellation. Two owned-budget cases fail before correction; all 23 focused cases pass afterward. The existing budget/retry owner is retained, with compatible default interface overloads and no wire-field change. [Generation proof](w12/breaker-generation-proof.md), [timeout proof](w12/timeout-provenance-proof.md).

## G. R3 - committed outcomes survive observers

A callback-only common boundary isolates meters, logging, Activity start and disposal. Business work, persistence and cancellation remain outside that boundary. Actual PostgreSQL reserve/release/query and both-service commit/lost-reply tests retain the original reservation, one history row and correct finalization. Actual PostgreSQL/Redis stage/reconciliation tests finish despite throwing observers. Unrelated business exceptions propagate; normal instruments retain their useful bounded labels.

Original Driver observer controls fail four cases and Matching fails one against original source. This reproduces synchronous observer failures, not an asynchronous production exporter outage. [Proof](w12/telemetry-failure-proof.md).

## H. W12 ancillary corrections

DependencyUnavailable now logs unknownOutcome=true. Frozen candidate distance/age and canonical stage are present in safe trace context. Direct detailed-ledger queries verify UNKNOWN and conclusive states without claiming current Trip authority. The versioned pickup addendum preserves authorized Rider PIN display while prohibiting generic/unauthorized disclosure. Current observability READMEs replace stale skeleton wording. Release logging is nullable-safe; the final clean build has no nullable warnings.

No diagnostics UI, PIN service, deployment/access policy, retry owner or hedging was added.

## I. Integrated W12 checkpoints

Initial evidence-bearing W12 gate: `c08293bdd1e56ba7247a256bcdd6815b0aa466b3`, tree `fdf93b3dff0dd5baee4dba6f509d81489ad3161d`: Driver 380, Matching 378, integration 173, no failures/skips.

The final audit's timeout-provenance follow-up was appended linearly in `030b810`, followed by nullable-safe logging in `5a10d8f04207ddb6dcc0d3d9e417220b8cf87df7`. The final integrated runtime checkpoint is `5a10d8f04207ddb6dcc0d3d9e417220b8cf87df7` / `2760cd50e280ea72644bf869d57bc8a827d1e945`; full final-source Driver 380, Matching 389 and integration 173 pass. Original W12/W13 history was not rearranged or duplicated.

## J. R4 - real redelivery

The revised queue-cumulative counter reads message_stats.redeliver and retains raw baseline/end JSON with bounded ACK/stat settling and polling latency. Missing data is NOT_MEASURED and fails.

Final-source real positive control: first delivery not redelivered, second delivery redelivered=true, measured counter delta 1, legacy broken lookup 0; temporary queue deleted. Separate actual Matching duplicate/redelivery control stores 1 input, 1 round and 1 receipt, with redelivery delta 1. Ordinary E03/E04 runs measure delta 0. Historical zeros are not backfilled. [Raw controls](w13/redelivery-positive-control/final-source/).

## K. R5 - truthful drain interpretation

The revised heading is consumer absence, not broker outage. Both fitted rates divide totals by the same observed T, so B/(mu-lambda_effective)=T is explicitly a retrospective accounting identity. Independent recovery prediction remains NOT_MEASURED. Publishing ceased during drain; early drain sampling is absent. RabbitMQ was not stopped; no W14 node/quorum/partition proof is claimed. Durable intake recovery remains supported. [Corrected interpretation](w13/corrected-backlog-interpretation.md).

## L. R6 - unconditional invariants

The simulation asserts before optional export I/O. Absent, empty, valid and blocked export paths are exercised, including duplicate assignment, bad outcome/attempt accounting and stale/ineligible Driver selection. Original no-export source accepts a deliberately invalid duplicate outcome; repaired controls reject it. Final export-enabled run passes 10 cases and executes 36 policy rows. Four fixtures reproduce byte-for-byte; 24 JSON aggregates and all 36 CSV non-timing rows match historical results. Assignment-time quantiles remain unmeasured. [Audit](validation/fixture-and-simulation-audit.json).

## M. R7 - executable exits and controls

The exact shared validator enforces thresholds, HTTP failure value, drops, offered/achieved work, response categories, current/history/active-history counts, duplicate active ownership, complete receipts, queue/unacked state, bounded drain and measured counter data. Corrupt/missing data fails with a diagnostic audit. Shell failure cannot be hidden by its final echo.

All 18 component controls pass, including every requested invalid class. Extracted original shell function returns 0 for actual k6 exit 99. Repaired final-source real threshold failure exits 99; actual bounded consumer timeout exits 1 with an INVARIANT_FAILURE audit and actual timed_out=true. Failed raw artifacts remain separate. [Controls](w13/runner-negative-controls/), [final campaign exits](validation/final-campaigns.json), [execution ledger](validation/execution-corrections.md).

## N. R8 - correct statistics and limits

At 500 Drivers, nearest mean of run mean distances is 720.2031374937065 m; mean of run medians is 820.6963115638541 m. They are separately labeled. Progressive/nearest mean-compute ratios are 1.3528022408011366, 1.8364455369986423, 1.6061870296730514 and 1.525154574812018 for 50/100/300/500 Drivers.

Every revised field is regenerated from the named source field and checked. Pooled medians and per-trip assignment-time quantiles are NOT_MEASURED. The experiment measures policy computation; one geography family and three authority seeds are not three independent geographies. Actual pre-consumption buckets are 45/256, 30/256, 181/256. Equal-attempt comparison is primary; uncapped nearest is a different-cost sensitivity series. The null result is preserved, with no Progressive superiority claim. [Corrected publication](w13/corrected-progressive-summary.md).

## O. Original raw data and manifest lineage

Original manifests remain unchanged: W12 15 records / 136146 bytes; W13 245 / 865518 bytes. Their authored worktree bytes match every record. A pre-existing 66-file W13 CRLF-versus-Git-LF distinction is documented rather than hidden. Byte-exact archives plus a dual-hash ledger retain both subjects; every difference is exclusively line endings. Original committed blobs are unchanged. [Lineage](lineage/README.md).

The new manifest inventories exact captured bytes, source context and execution environment. Local evidence attributes prevent new normalization drift. No original measurement was silently rewritten.

## P. New real measurements and comparison

One final-source campaign per configuration supplements the historical three-run data; timings are host-specific and do not establish improvement or production SLOs.

| Consumers | Historical 3-run mean msg/s | Final-source total-start msg/s | Inputs/rounds/receipts | Measured redelivery delta |
|---|---:|---:|---|---:|
| 1 | 79.103429 | 96.525179 | 2000/2000/2000 | 0 |
| 2 | 125.866970 | 130.580930 | 2000/2000/2000 | 0 |
| 4 | 125.382534 | 126.938902 | 2000/2000/2000 | 0 |

Final E04 count-derived backlog B=585; management snapshot=591; observed drain=10.207143600s; final inputs/rounds/receipts=1000/1000/1000. Final ready/unacked queues are empty. The two backlog subjects are not conflated.

| k6 50/s | Iterations / reserved | Achieved/s | p95 ms | Current/history/active history | HTTP errors / drops / duplicates |
|---|---|---:|---:|---|---|
| r50 | 501/501 | 50.051019 | 10.523630 | 501/501/501 | 0/0/0 |
| confirmation | 500/500 | 50.002859 | 8.735588 | 500/500/500 | 0/0/0 |

Fresh confirmation threshold is 16 ms, derived from the fresh baseline; confirmation p95 is below it. These are authenticated internal Driver reserve calls, not full CreateRide/mobile assignment latency. Raw records: [final measurements](w13/final-measurements.json), [consumer records](w13/corrected-consumer-results/final-source/), [k6 records](w13/k6-results/final-source/).

## Q. Test-quality audit

Each R1-R8 has original reproduction, cause-aligned correction, focused regression and negative control in [the complete audit](findings-r1-r8.md). No test, concurrency level, assertion, retry identity, fixture authority or production DI graph was weakened. Controlled task barriers/manual time prove breaker races; actual database state proves commits. Correctness assertions are independent of export. Component corruption controls are not counted as real performance measurements. Distinct final test totals exclude focused repetitions and expected failures. Retained setup/test-oracle/coverage-discovery corrections are explained in the execution ledger; none substitutes for final passing checks.

## R. Backend Release and full suites

`dotnet build RideHailing.Backend.slnx -c Release --no-incremental -m:1` passes: 0 errors, 17 existing analyzer warnings, no nullable warnings. All ten solution test projects pass unfiltered at the same final source:

| Project | Passed | Failed | Skipped |
|---|---:|---:|---:|
| Driver.Tests | 380 | 0 | 0 |
| DriverMatching.Integration | 173 | 0 | 0 |
| Gateway.Tests | 2 | 0 | 0 |
| Identity.Tests | 2 | 0 | 0 |
| Matching.Tests | 389 | 0 | 0 |
| Messaging.Tests | 52 | 0 | 0 |
| Notification.Tests | 21 | 0 | 0 |
| Payment.Tests | 112 | 0 | 0 |
| Security.Tests | 13 | 0 | 0 |
| Trip.Tests | 386 | 0 | 0 |

Total: **1530 passed, 0 failed, 0 skipped**. This is the actual final total, not the previous 1493 baseline. Raw logs and ten TRX reports are under validation; [summary](validation/backend-tests-summary.json). Reproducible validation discovers tests from solution/package metadata, including BuildingBlocks tests under src. Remote CI was not run; its billing waiver did not waive any local check.

## S. Android

`:domain:test :data:testDebugUnitTest --no-daemon --max-workers=1 --no-build-cache --rerun-tasks -Pkotlin.compiler.execution.strategy=in-process` passes: 61+190=251, failures/errors/skips=0. Source unchanged. Forty XML reports are retained in `validation/android-test-results.zip`. These are JVM tests; D's diagnostics screen and connected/physical device instrumentation did not run. [Summary](validation/android-relevant-summary.json).

## T. Infrastructure and evidence levels

Actual PostgreSQL 18.6, RabbitMQ 4.3.6-management and Redis 8.10.2 were executed. Final Driver/Matching images are built from the final source with immutable IDs and source labels in [image identities](validation/final-image-identities.json). Actual server versions and host/runtime details are in campaign metadata and [environment](validation/final-environment.json).

Real DB/consumer/broker controls are REAL_POSTGRESQL / REAL_RABBITMQ / REAL_REDIS as applicable. k6 is REAL_SERVICE_HTTP + K6_LOAD. HTTP adapter races and executable gate corruption are UNIT/COMPONENT; fixture policy evaluation is DETERMINISTIC_SIMULATION. REAL_DEVICE is NOT_RUN.

## U. Telemetry, credentials, privacy and cardinality

No new metric identity/coordinate labels, raw PIN, JWT, payment secret or production credentials were introduced. Observer failure handling does not recursively instrument itself or suppress business work. Test secrets are generated per run; no signing key/token is written to benchmark artifacts. High-confidence scans cover new evidence, archived entries and changed tracked source; no credential/JWT finding was observed. Synthetic fixture coordinates remain experiment input, not production telemetry. Production trace retention/access remains external deployment review, not a completed operational claim. [Security audit](validation/security-audit.json).

## V. Commit and author integrity

Original commits/trees, member authorship and protected branches are intact; original team worktrees were not edited. Repair commits use the configured human identity, with no artificial Co-authored-by trailer. No merge commit was created. The repair is linear, including the late timeout follow-up. New evidence-only commits preserve the final tested source. Git preservation and original-archive audits provide exact identities and checks.

## W. Cross-team boundaries

A/C PickupChallenge remains TEAM_DEPENDENCY. D mobile diagnostics remains TEAM_DEPENDENCY. C Payment/Notification topology remains TEAM_DEPENDENCY. A/C interpretation review is PENDING. Team G1/M2 remain NOT_PROVEN. No W14 node/quorum campaign, W15 freeze, W16 defense, deployment, production relay activation or physical-device acceptance is claimed.

## X. Final readiness matrix

```text
R1_PROTOCOL_VALIDATION: PASS
R2_BREAKER_GENERATION: PASS
R3_TELEMETRY_ISOLATION: PASS
R4_REDELIVERY_METRIC: PASS
R5_BACKLOG_INTERPRETATION: PASS
R6_UNCONDITIONAL_ASSERTIONS: PASS
R7_RUNNER_FAILURE_GATES: PASS
R8_STATISTICS: PASS
W12_RUNTIME_REGRESSION: PASS
W13_HARNESS_REGRESSION: PASS
REAL_POSTGRESQL: PASS
REAL_RABBITMQ: PASS
REAL_REDIS: PASS
K6_CORRECTED_RUN: PASS
BACKEND_RELEASE: PASS
BACKEND_TESTS: PASS
ANDROID_RELEVANT: PASS
EVIDENCE_MANIFEST: PASS
RAW_ORIGINALS_PRESERVED: YES
EXPERIMENT_INTERPRETATION: PASS
ORIGINAL_W12_SHA_PRESERVED: YES
ORIGINAL_W13_SHA_PRESERVED: YES
MEMBER_HISTORY: PASS
MAIN_UNCHANGED: YES
TEAM_G1: NOT_PROVEN
TEAM_M2: NOT_PROVEN
A_C_PICKUP: TEAM_DEPENDENCY
D_MOBILE_DIAGNOSTICS: TEAM_DEPENDENCY
C_CONSUMER_TOPOLOGY: TEAM_DEPENDENCY
A_C_INTERPRETATION: PENDING
PRODUCTION_RELAY: NOT_AUTHORIZED
PHYSICAL_DEVICE_E2E: NOT_RUN
READY_FOR_FRESH_REVIEW: YES
```

## Y. Next action

`START_FRESH_B_W12_W13_REPAIR_REVIEW`

## Z. Final Git/worktree state

Final candidate is committed locally on the repair branch with a clean repair worktree. Exact final evidence-commit SHA/tree is supplied in the delivery message; `git log 1bf8516..HEAD` resolves the complete final history. Protected refs/trees and original worktrees are unchanged. The primary W07 checkout and its pre-existing untracked directory were preserved. Owned runtime processes/containers are stopped; cached task images are local evidence, not deployed services. No remote main mutation or authorization change occurred. The final manifest and staged blob hashes were verified, and maintained source passed git diff --check before delivery. Raw evidence retains captured CRLF/trailing whitespace; the unrestricted evidence diff reports those bytes, which were deliberately preserved and verified against the manifest.
