# Member C W13 — experiment support and Mobile trust closure

Worktree: `codex/member-c-w13-resilience` based on `origin/main` (`f32aa6b`).
No canonical doc was changed. Committed on the W13 branch and merged into
`codex/member-c-w16`; the final release commit is recorded in
`evidence/member-c/final/release-manifest.json`.

## Status

| Item | Deliverable | Status |
|---|---|---|
| C-W13-01 | Frozen consumer profiles 1/2/4 (`infra/experiments/w13/consumer-profiles/`) | implemented; contract test PASS |
| C-W13-02 | Prefetch/topology/retry frozen; only count varies | enforced by contract test + harness plan |
| C-W13-03 | Broker/consumer metrics export | implemented and measured (raw only) |
| C-W13-04 | Controlled outage/backlog drain | implemented and measured (raw only) |
| C-W13-05 | No duplicate business effect after load | 12/12 scenario runs: zero duplicates, zero redelivery, zero DLQ |
| C-W13-06 | Raw metrics/run metadata | retained for 3 scaling + 3 backlog scenarios |
| C-W13-M01 | FCM failure cannot alter canonical Trip state (notification job/inbox/dedup not exercised) | automated proof PASS (`NotificationLossCanonicalConvergenceTests`); claim limited to Trip canonical state |
| C-W13-M02 | Capture failure/receipt while Trip COMPLETED | automated proof PASS (`CaptureFailureReceiptTests`) |
| C-W13-M03 | PIN privacy scan | scanner self-test PASS; evidence scan CLEAN, 0 matches |
| C-W13-M04 | Rider/Driver recovery signals | reviewed; Android absence/refetch proof exists; not rerun here |
| C-W13-M05 | Mobile evidence export | `gates.json` + SHA-256 `evidence-manifest.json` |
| C-W13-M06 | Security regression | JWT/role baseline 13/13 PASS; secret scan CLEAN |
| C-W13-07 | A/B/D review | not performed, not claimed |

## Executed proof

Validation bundle: `validation/20261125T000000Z/`.

```text
profile-contract       3 passed
security-baseline     13 passed
trip-trust-closure   144 passed (includes 6 new C-W13 tests)
payment-contracts     53 passed
notification-fcm-unit 13 passed
pin-privacy           self-test PASS; 0 matches in retained artifacts
secret-scan           CLEAN
profile-plan          PASS (inputs validated, not a measured run)
```

Overall: `PASS_WITH_UNEXECUTED_GATES`. See `gates.json` for commands, TRX
counters, environment, discovered raw runs and explicit unexecuted reasons.

PIN scan scope: no backend runtime log, OTLP trace or Android logcat artifact
exists in this worktree. The scan covers all retained evidence/test artifacts
and the FCM unit payload contract; the scanner has a planted-leak self-test.

### C-W13-M01 — notification loss and canonical convergence

`backend/tests/Trip.Tests/TrustClosure/NotificationLossCanonicalConvergenceTests.cs`
drives the real Trip aggregate to `COMPLETED`, forces the real `FcmSender`
through HTTP 503, HTTP 404 (permanent) and a network exception, then re-reads
the canonical `TripSnapshotDto` used by GET/manual refresh. It asserts the
snapshot is byte-identical and still `COMPLETED`, and that no command path is
entered. Existing `NotificationStoreTests` additionally prove a Notification
role cannot connect to Trip/Payment/Driver databases; that test needs Docker and
is not executed in this bundle.

### C-W13-M02 — capture failure receipt

`backend/tests/Trip.Tests/TrustClosure/CaptureFailureReceiptTests.cs` proves:

```text
CAPTURE_PENDING  -> receipt "Checking payment status", Trip remains COMPLETED
REQUIRES_REVIEW  -> receipt "Payment needs review", Trip remains COMPLETED
CAPTURED         -> receipt "Payment completed", Trip remains COMPLETED
```

The receipt statuses are the same wire values Android maps to
`PendingCapture` / `PendingReview`. The authenticated Rider receipt route and a
real device rendering remain A/D integration gates; the Driver snapshot already
exposes this payment projection.

## Raw performance support (not interpreted)

Executed with Docker engine 28.3.3 in WSL `CodexDocker`, Payment image
`ride-hailing-payment:c-w13` (`sha256:a3b1d224…`), PostgreSQL 18.6 and
RabbitMQ 4.3.6-management. Source commit `f32aa6b`; see
`raw/source-context.json`. Three measured scaling repetitions and one backlog
set are retained. **B owns every performance conclusion; this table is raw
measurement, not an interpretation.**

Scaling: 2000 preloaded `AuthorizePayment` commands, consumers attached after
the backlog was observed. Values are durable drain seconds (`operations`
observed by the audit), with queue-settle time recorded separately in each JSON.

| Run | 1 consumer | 2 consumers | 4 consumers |
|---|---:|---:|---:|
| scaling-run1 | 8.807 | 11.326 | 10.435 |
| scaling-run2 | 14.171 | 12.154 | 10.525 |
| scaling-run3 | 7.852 | 11.776 | 14.204 |

Backlog: 1000 messages published at 50 msg/s for 20 s with no consumer, then N
consumers attached after the 1000-message peak was observed.

| Consumers | Routed | Backlog peak | Durable drain s | Queue settle s |
|---:|---:|---:|---:|---:|
| 1 | 1000 | 1000 | 0.807 | 4.551 |
| 2 | 1000 | 1000 | 0.334 | 4.725 |
| 4 | 1000 | 1000 | 2.619 | 7.530 |

Across all 12 scenario runs:

```text
payment_operations = processed_messages = payment_events = expected
one provider effect per operation, one event per operation
duplicate operation keys / processed messages / effect ids = 0
business duplicates = 0, redelivery = 0, DLQ = 0
```

Some runs recorded 1–2 retry-queue transfers while still ending with exactly
one business effect; the raw per-run counters are retained. RabbitMQ management
reported consumer utilisation `0.0` in every sample; the raw field is retained
but is not interpreted.

## Reproduce

```bash
# Pure/contract gates, PIN scan, secret scan, profile plan and evidence export
python scripts/test/run-c-w13-gates.py --run-id <run>

# PIN scan alone
python scripts/security/scan-pin-privacy.py --self-test --path evidence --json

# Scenario harness (Docker + built Payment image required)
C_W13_PAYMENT_IMAGE=<image> python scripts/perf/run-c-w13-consumer-profile.py plan
C_W13_PAYMENT_IMAGE=<image> python scripts/perf/run-c-w13-consumer-profile.py scaling --run-id <run>
C_W13_PAYMENT_IMAGE=<image> python scripts/perf/run-c-w13-consumer-profile.py backlog --run-id <run>

# On Windows with the daemon in WSL, execute the harness inside WSL and pass
# C_W13_COMMIT/C_W13_BRANCH because WSL Git cannot follow a linked-worktree
# .git file that contains a Windows path.

# Optional real-DB checks when Docker is available
python scripts/test/run-c-w13-gates.py --with-containers --run-id <run>
```

`raw/20261125T000000Z/plan.json` is a validated plan only, not a result.
`raw/<run>/consumers-*.json` and `raw/backlog-run1/backlog-consumers-*.json`
contain the samples, counters, duplicate audit, consumer logs and metadata.

## Unavailable gates

- Notification cross-database isolation, Payment commit-before-ACK and Trip
  Saga capture integration container suites: not run.
- Android JVM/device and two-device execution: not run in this C worktree.
- Live FCM/device delivery: no Firebase project/device.
- Remote CI, A/B/D human review: not run/not claimed.

`performance conclusion`, `scaling improves throughput`, `live device receipt`
and `human review complete` are deliberately **not** claimed.

