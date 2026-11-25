# Member C release verification (W12-W16)

Status: **code-complete and executed evidence attached.**
This is not a Core Gate declaration and not a two-device Android run.

- Branch: `codex/member-c-w16`
- Base: `origin/main` = `f32aa6b14c441650242d603b039bf1f096861bd8`
- Release code commit: `d434e865684a6cd994e83d65549a6445ba103486`
- Evidence commit: the commit that contains this file (see `git log`)
- Generated: 2026-11-25 (UTC)

## Executed verification

All suites below ran on a clean clone of `d434e86` at
`C:\Users\leanh\AppData\Local\Temp\opencode\c-release-clone2`. The
container-backed suites ran in `mcr.microsoft.com/dotnet/sdk:10.0` (SDK
10.0.402) with `--network host` and the Docker socket, against RabbitMQ 4.3.6
and PostgreSQL 18.6 Testcontainers.

| Suite | Result | Evidence |
|---|---:|---|
| Payment.Tests (full) | 114/114 | `release-tests/payment-clean.txt` |
| Notification.Tests (full) | 36/36 | `release-tests/notification-clean.txt` |
| Trip trust closure + domain + fixtures | 144/144 | `release-tests/trip-trust-clean.txt` |
| A-owned Trip Start/assignment gate | 1/1 | `release-tests/trip-start-gate.txt` |
| Messaging.Tests (full) | 74/74 | `release-tests/messaging-clean.txt` |
| Observability.Tests | 8/8 | `release-tests/observability-clean.txt` |
| Security.Tests (full) | 29/29 | `release-tests/security-clean.txt` |
| Final rehearsal (3 rounds x 3 scenario groups, 4 tests each) | 12/12 | `release-tests/rounds.txt`, `release-tests/*.trx` |

The full Payment suite exposed a real reconnect-budget fragility: a 6 s
RabbitMQ app restart could consume the three 5 s-spaced attempts. Commit
`d434e86` spaces worker reconnects by 10 s, so a short restart recovers while a
sustained outage still faults after three attempts. The sustained-outage test
still observes two warnings and one critical fault.

## W14 RabbitMQ 3-node quorum run

Run `local-w14-runtime-20261125-r10` (recorded base `f32aa6b` with the W14
working tree; that tree was committed as `207f3e6`, the evidence as `16add72`
and the merge as `3e4c067`), result **PASS**, 13/13 assertions:

| Phase | Observed |
|---|---|
| Start | 3 online nodes, RabbitMQ 4.3.6 |
| Critical queue | `payment.commands.v1` quorum, durable, 3 members |
| Signal queue | `notification.commands.v1` classic, durable |
| Node loss | Killed the quorum leader (`rabbitmq-1`); 2 nodes stayed online; leader moved to `rabbitmq-3` |
| Publisher | 754 attempts, 753 confirmed, 745 cumulative confirmed after first loss (5 additional post-loss publishes), 1 unknown outcome, 1 reconnect |
| Consumer | 758 deliveries, 758 unique, 0 duplicates, 1 reconnect |
| Backlog | 100 published with no consumer; high-water 100; 100/100 consumed; drained to 0/0 in 10.265 s; 0 duplicates |
| Restore | `rabbitmq-1` online in 8.562 s; 3 queue members |
| Post-restore | 3 confirmed, 3 consumed, 0 duplicates |
| Final audit | critical queue empty/quorum; retry/dead/rejected/reconcile empty |

Evidence: `../w14-rabbit-ha/runtime-local-20261125-r10/run.json` and
`summary.md`. The probe reconnect loop is probe-local and tries endpoints in a
bounded sequence; application-service reconnect and PostgreSQL/Redis/whole-system
HA are not claimed.

## W16 three-round rehearsal

Each round exercised the same four C-owned proofs:

1. `PaymentInboxTests.Commit_before_ack_failure_and_duplicate_publication_have_one_effect`
2. `PaymentOperationTests.Timeout_after_effect_can_be_reconciled_by_same_operation`
3. `NotificationPipelineTests.Failure_before_send_rolls_back_job_and_restart_can_deliver`
4. `TripSagaIntegrationTests.Authorization_failure_compensates_with_exact_release_and_no_void`

Observed: `r1/r2/r3` each `payment=0`, `notification=0`, `saga=0`; every TRX
reports the expected pass count and zero failures (2 payment tests + 1
notification test + 1 Saga test per round = 12 test executions across 9 TRX
files). This covers the commit-before-ACK/redelivery shape, Payment
unknown/idempotency, notification job rollback/restart and the Saga/Payment
compensation alternate.

FCM failure independence is proven separately by
`NotificationLossCanonicalConvergenceTests` inside the Trip trust suite
(144/144). The rehearsal's notification case is the pipeline job
rollback/restart test, not an FCM send-failure test.

The SDK container inherits the WSL/Windows hostname `Duck`, so the TRX run
names contain `@Duck`. The `/workspace/TestResults/...` paths and the container
invocation show the rehearsal ran in the SDK container, not on the Windows
worktree.

## Scans

| Scan | Result | Evidence |
|---|---|---|
| PIN privacy (self-test + evidence) | CLEAN, 149 files, 0 matches | `release-tests/pin-privacy.txt` |
| W14 payload/faultpoint/privacy checks | all checks pass | `release-tests/w14-privacy.txt`, `../w14-rabbit-ha/static-security-checks.json` |
| W12 source-sink PIN secrecy scan | PASS, 0 clear-PIN references | `release-tests/w12-pin-secrecy.txt` |
| Tracked secret/high-confidence token scan | PASS | `release-tests/secret-scan.txt` |

## W12 trace and dashboard evidence

The real OTLP -> Collector -> Jaeger traces and the Grafana/Prometheus query
results remain in `../w12-otel-pin-security/`:

- `jaeger-*.json` (three real traces);
- `prometheus-query-results.json` (18 dashboard targets executed);
- `dashboard-query-check.json`;
- `grafana-dashboard.json` and the repo-root `infra/` configuration.

They were captured at the W12 commit (`a143992`) on base `f32aa6b`. No
Payment/Notification span or resource code changed after that commit; W14
changed messaging metric tags and test scaffolding, which are covered by unit
tests rather than a new trace. The report must not describe these as traces
from `d434e86`.

## Clean-clone regression

The release tests above ran from a fresh `git clone --local` at `d434e86`
with a clean working tree. The clone was built and tested inside the SDK
container; it did not reuse the developer worktree's binaries. This satisfies
the W15 clean-clone regression for the C-owned surface. It does not boot the
whole service graph from the clone.

## Contribution table

| Week | Contribution | Evidence |
|---|---|---|
| W12 | OTel resource identity/context, Payment/Notification spans and metrics, queue metrics, Grafana, PIN attempt/privacy support | `../w12-otel-pin-security/` |
| W13 | Frozen 1/2/4 consumer profiles, scaling/backlog raw runs, notification-loss convergence, capture-failure receipt, PIN scanner, security bundle | `../w13-experiments/` |
| W14 | 3-node RabbitMQ 4.3 quorum profile, real node-loss/reconnect/backlog/restore run, payload/privacy/release-faultpoint checks | `../w14-rabbit-ha/` |
| W15 | Report sections, limitations, commit-before-ACK timeline, clean-clone test run, release manifest/checksums | this folder |
| W16 | Three-round rehearsal, Payment unknown/idempotency, notification job rollback/restart, Saga compensation, scans, oral defense; FCM failure independence cited from the Trip trust suite | this folder, `oral-defense.md` |

## Claim boundary

Allowed:

> The C-owned payment, messaging, notification, observability and PIN/privacy
> surfaces pass the recorded tests, and the tested RabbitMQ 4.3 quorum profile
> tolerated the demonstrated single-node loss under the recorded conditions.

Forbidden:

> The entire system is highly available, exactly-once, production-scale, or
> integrated with a live payment provider/Firebase device.

## Unexecuted or external gates

- Core Gate and A/B/D human review/sign-off.
- Live Firebase project, device token and two-device FCM delivery.
- Positive PickupChallenge/StartTrip path: A-owned challenge authority is absent
  from this checkout; the Trip Start gate still fails closed with
  `PICKUP_VERIFICATION_REQUIRED`.
- Live payment provider; Payment uses the deterministic local simulator.
- Whole-system HA, PostgreSQL/Redis HA, production capacity.
- Every hosted service's reconnect loop; the HA probe uses the shared
  publisher/consumer.
- GitHub Actions run ID for this commit is not used as acceptance evidence; see
  the PR checks.
- Performance conclusions; W13 data is raw measurement owned by B.
- Human privacy review of every structured log path.


## Review-loop reconciliation (2026-11-25)

- **Consumer/producer count difference.** The retained run has 754 publisher
  attempts, 753 confirmed, and 758 consumer deliveries/758 unique. The four
  extra deliveries are **not reconciled** by this run: the consumer phase may
  include rows published before the measured producer window. The invariant the
  evidence actually proves is uniqueness (no duplicate `MessageId`, zero
  redelivery), not equality between the 754-attempt window and 758 deliveries.
- **Dashboard artifact.** `evidence/member-c/w12-otel-pin-security/grafana-dashboard.json`
  is a summary pointer. The real provisioned dashboard is
  `infra/grafana/dashboards/ride-hailing-observability.json` (10 panels / 18
  targets, mounted read-only by `compose.yaml`, `obs` profile).
- **Grafana is unauthenticated.** `compose.yaml` enables anonymous Viewer and
  disables the login form. It is a loopback/obs-profile demo surface; this
  delivery does not claim an authenticated or production-hardened dashboard.
- **Notification reconnect budget.** `NotificationMessageWorker` now uses the
  same episodic budget as Payment: only consecutive failures count, a successful
  connect resets the episode, the third consecutive failure faults with
  LogCritical. `Notification.Tests/NotificationMessageWorkerTests` unit-tests the
  episodic budget; the worker wiring itself (reset after connect+topology) is
  code-reviewed, not seam-tested, and is not claimed as an automated regression
  test.

## Review-loop tag/checksum boundary (2026-11-26)

The release tag `member-c-w16-release` marks the audited baseline `073513d`
(manifest/checksum set generated there). The independent C review then found and
fixed the Notification reconnect lifetime-counter defect and scoped three
evidence claims; those commits are **after** the tag at head `ba6464a`. The tag
is intentionally left on the audited baseline rather than moved without
regenerating the 76-file checksum set and re-running the full C rehearsal.
Before merge, C must either (a) regenerate the manifest/checksum set at
`ba6464a` and re-tag, or (b) keep `073513d` as the release artifact and treat
`ba6464a` as a post-release patch. This document does not claim the post-tag
commits are covered by the existing manifest.


- **Checksum scope.** `final/checksums.sha256` contains 76 **evidence-file**
  entries only; it contains no `backend/` paths and no entry for the W13 README,
  so it neither verifies the full tag tree nor the review-loop worker fix. It is
  a partial evidence-integrity record. Re-generate/extend it (and the manifest)
  before moving the release tag.
- **Notification re-run.** `Notification.Tests` executed **38/38** at the
  post-review head (36 previous + 2 new reconnect-budget tests); the raw run log
  is retained as `final/release-tests/notification-review-loop.txt`.

