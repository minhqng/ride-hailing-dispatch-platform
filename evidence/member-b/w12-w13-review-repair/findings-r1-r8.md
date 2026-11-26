# R1-R8 final quality audit

Accepted source: `5a10d8f04207ddb6dcc0d3d9e417220b8cf87df7`. Full source tests and final-source real campaigns are separate from old-source discriminators.

## R1

Original reproduction: PASS. Production or harness fix: YES. Focused regression: PASS. Negative control: PASS. Real infrastructure: PASS.

Protocol health was recorded before parsing. Complete status/body/typed-field classification now precedes the single lease completion; malformed replies remain uncertain.

Proof: Five malformed responses open; empty/unsupported/incomplete reserve/query bodies cannot reset; real commit + malformed HTTP reply reconciles the original R.

Original/control records: `validation/r1-before.log; validation/budget-provenance-before.log`.

Changed behavior files (exact paths):

- `backend/src/Services/Matching/Infrastructure/ReplacementTransport.cs`
- `backend/tests/Matching.Tests/DriverAuthorityCircuitBreakerTests.cs`
- `backend/tests/DriverMatching.Integration/DriverAuthorityProtocolTests.cs`

Residual limitations: No full end-to-end assignment latency claim.

## R2

Original reproduction: PASS. Production or harness fix: YES. Focused regression: PASS. Negative control: PASS. Real infrastructure: PASS.

Unowned completions could clear newer state. Owner/generation-bound single-completion leases fence success/failure/cancellation and own one half-open slot. Caller provenance is separate from the existing dependency budget.

Proof: Controlled overlapping HTTP adapters, registered singleton seam, old success/failure/cancellation, current probe success/failure, timeout/shutdown/disposal; 23 focused cases.

Original/control records: `validation/r2-before.log; validation/budget-provenance-before.log`.

Changed behavior files (exact paths):

- `backend/src/Services/Matching/Infrastructure/DriverAuthorityCircuitBreaker.cs`
- `backend/src/Services/Matching/Infrastructure/ReplacementTransport.cs`
- `backend/src/Services/Matching/Application/IDriverReservationAuthority.cs`
- `backend/src/Services/Matching/Application/MatchingReservationExecutionService.cs`
- `backend/tests/Matching.Tests/DriverAuthorityCompletionTests.cs`

Residual limitations: Process-local breaker; no distributed dependency-health authority is introduced.

## R3

Original reproduction: PASS. Production or harness fix: YES. Focused regression: PASS. Negative control: PASS. Real infrastructure: PASS.

Synchronous observer exceptions escaped committed results or interrupted finalization. A shared callback-only boundary isolates Activity start/stop, meters and logs without enclosing business/persistence work.

Proof: Actual PostgreSQL reserve/release/query and both-service identity/history checks; actual PostgreSQL/Redis stages and reconciliation finalize despite observers; business exceptions propagate.

Original/control records: `validation/r3-before.log; validation/r3-driver-negative.log; validation/r3-matching-negative.log`.

Changed behavior files (exact paths):

- `backend/src/Services/DriverMatchingRelay/SafeTelemetry.cs`
- `backend/src/Services/Driver/Application/ReserveDriverService.cs`
- `backend/src/Services/Driver/Application/ReleaseDriverService.cs`
- `backend/src/Services/Driver/Application/QueryReservationOutcomeService.cs`
- `backend/src/Services/Driver/Api/DriverRuntimeEndpoints.cs`
- `backend/src/Services/Matching/Application/MatchingReservationExecutionService.cs`
- `backend/src/Services/Matching/Application/ProgressiveMatchingService.cs`
- `backend/src/Services/Matching/Application/MatchingWorkflowRunner.cs`
- `backend/src/Services/Matching/Infrastructure/CandidateDiscoveryAdapter.cs`
- `backend/tests/Driver.Tests/DriverTelemetryTests.cs`
- `backend/tests/Matching.Tests/MatchingTelemetryTests.cs`
- `backend/tests/DriverMatching.Integration/TelemetryFailureTests.cs`

Residual limitations: A synchronous throwing observer was reproduced; asynchronous production exporter outage and operational retention/access were not.

## R4

Original reproduction: PASS. Production or harness fix: YES. Focused regression: PASS. Negative control: PASS. Real infrastructure: PASS.

The old field redeliver_get did not measure RabbitMQ redelivery. The versioned runner reads queue-cumulative redeliver, waits for ACK/stat settling, retains raw JSON and fails on absent measurement.

Proof: Actual requeue: redelivered=true and measured delta=1 while legacy lookup=0. Separate real intake replay/redelivery stores one input/round/receipt.

Original/control records: `w13/redelivery-positive-control/final-source/broker-control.json`.

Changed behavior files (exact paths):

- `evidence/member-b/w12-w13-review-repair/w13/scripts/run-consumer-experiments.py`
- `evidence/member-b/w12-w13-review-repair/w13/scripts/benchmark-gates.py`

Residual limitations: Historical zero values remain NOT_MEASURED; no fabricated backfill.

## R5

Original reproduction: PASS. Production or harness fix: YES. Focused regression: PASS. Negative control: PASS. Real infrastructure: NOT_APPLICABLE.

Rates fitted from the same observed drain time made the formula circular. Publications and new runtime fields now label retrospective accounting; independent prediction is NOT_MEASURED.

Proof: All three raw identities recomputed; a false independent-prediction publication fails --check.

Original/control records: `w13/corrected-backlog-accounting.csv`.

Changed behavior files (exact paths):

- `evidence/member-b/w12-w13-review-repair/w13/scripts/check-backlog-accounting.py`
- `evidence/member-b/w12-w13-review-repair/w13/scripts/run-consumer-experiments.py`
- `evidence/member-b/w12-w13-review-repair/w13/corrected-backlog-accounting.csv`
- `evidence/member-b/w12-w13-review-repair/w13/corrected-backlog-interpretation.md`

Residual limitations: Consumer absence only; RabbitMQ was not stopped, publishing ceased during drain, early drain samples are absent, and no W14 claim is made.

## R6

Original reproduction: PASS. Production or harness fix: YES. Focused regression: PASS. Negative control: PASS. Real infrastructure: NOT_APPLICABLE.

An early return skipped invariant assertions when export was absent. Invariants now run before optional I/O, with direct checks for duplicate/stale/ineligible assignments and attempt/accounting errors.

Proof: Original invalid duplicate outcome exits 0 without export. Repaired absence/empty/valid/blocked paths and invalid outcomes are tested; final enabled fixture run passes 10 cases and all 36 policy rows.

Original/control records: `validation/r6-original-invalid-outcome.json`.

Changed behavior files (exact paths):

- `backend/tests/Matching.Tests/ProgressiveExperimentTests.cs`

Residual limitations: Deterministic simulation; blocked optional export intentionally exits nonzero.

## R7

Original reproduction: PASS. Production or harness fix: YES. Focused regression: PASS. Negative control: PASS. Real infrastructure: PASS.

Original shell echo and informational audit fields hid failures. Revised shell preserves actual k6 status; shared CLI gates enforce workload, HTTP/drop/response/DB/queue/drain/counter requirements.

Proof: 18 executable controls reject every required failure class; real final-source threshold exits 99 and real bounded consumer timeout exits 1 with INVARIANT_FAILURE. Raw invalid inputs/results remain.

Original/control records: `w13/runner-negative-controls/legacy-k6-exit/reproduction.json`.

Changed behavior files (exact paths):

- `evidence/member-b/w12-w13-review-repair/w13/scripts/benchmark-gates.py`
- `evidence/member-b/w12-w13-review-repair/w13/scripts/run-open-model.sh`
- `evidence/member-b/w12-w13-review-repair/w13/scripts/reserve-open-model.js`
- `evidence/member-b/w12-w13-review-repair/w13/scripts/run-consumer-experiments.py`
- `evidence/member-b/w12-w13-review-repair/w13/scripts/test-benchmark-gates.py`

Residual limitations: Gate fixture corruption is UNIT/COMPONENT; live load/timeout controls are separately labeled. Exploratory failed attempts are not accepted measurements.

## R8

Original reproduction: PASS. Production or harness fix: YES. Focused regression: PASS. Negative control: PASS. Real infrastructure: NOT_APPLICABLE.

Published p50 distance came from AvgFinalDistanceM and the universal compute interval excluded size 100. A reproducible checker generates precisely labeled means of run means/medians/p95s and actual compute ratios.

Proof: Eight historical mean-as-median rows and the incorrect interval are detected. Revised table checks pass; corrupted mean-as-median publication fails. Four fixtures and all 24 non-timing JSON aggregates reproduce.

Original/control records: `validation/r8-historical-negative.json`.

Changed behavior files (exact paths):

- `evidence/member-b/w12-w13-review-repair/w13/scripts/check-progressive-statistics.py`
- `evidence/member-b/w12-w13-review-repair/w13/corrected-progressive-statistics.csv`
- `evidence/member-b/w12-w13-review-repair/w13/corrected-compute-ratios.csv`
- `evidence/member-b/w12-w13-review-repair/w13/corrected-uncapped-statistics.csv`
- `evidence/member-b/w12-w13-review-repair/w13/corrected-progressive-summary.md`

Residual limitations: Pooled distance quantiles and assignment-time quantiles remain NOT_MEASURED. Historical uncapped individual observations/JSON are unavailable; rounded CSV lineage is explicit.

All new/changed evidence artifacts are individually inventoried in evidence-manifest.json; the complete repository path list is validation/changed-files.txt. Original historical directories are untouched. The new versioned W13 runners supersede the archived defective runners.
