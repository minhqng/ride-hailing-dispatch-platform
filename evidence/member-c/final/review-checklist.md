# Member C independent review checklist (docs 00-05C)

Scope: `codex/member-c-w16` at release code commit `d434e86`, evidence in this
folder. "PASS" means an executed artifact exists in this tree. "PARTIAL" means
the C-owned portion is proven but an external/host-dependent part is not.
"OPEN" means no proof is claimed.

## W12 - observability and PIN trust support

| Item | Status | Evidence / gap |
|---|---|---|
| OTel resource identity, instance id, environment | PASS | `../w12-otel-pin-security/`, Observability 8/8 |
| Payment/Notification span + metric emission | PASS | Payment Jaeger traces + Notification unit tests (W12 commit) |
| Trace-context transport propagation | PASS | Messaging/Payment tests + Jaeger traces |
| Broker queue depth/latency probe | PASS | unit tests, real queue metric in W12 run |
| Grafana/Prometheus/Jaeger stack | PASS | 18 dashboard targets executed; empty Notification/broker series noted |
| Pickup-PIN attempt policy/privacy guards | PASS | Security 29/29, PIN scans clean |
| Positive PickupChallenge/StartTrip path | OPEN | A-owned authority absent; Start fails closed `PICKUP_VERIFICATION_REQUIRED` |
| Live FCM/device delivery | OPEN | no Firebase project/device token |

## W13 - resilience experiments and Mobile trust closure

| Item | Status | Evidence / gap |
|---|---|---|
| Frozen 1/2/4 consumer profiles + contract | PASS | `../w13-experiments/`, profile contract 3/3 |
| Scaling/backlog raw runs | PASS (raw) | three scaling + backlog runs; conclusions owned by B |
| No duplicate business effect under load | PASS | 12/12 scenario runs, zero duplicates/DLQ |
| Notification-loss canonical convergence | PASS | `NotificationLossCanonicalConvergenceTests` |
| Capture failure receipt while Trip COMPLETED | PASS | `CaptureFailureReceiptTests` |
| PIN privacy scan | PASS | self-test + CLEAN 149 files |
| Security regression | PASS | Security 29/29, secret scan clean |
| Rider/Driver recovery signals | PARTIAL | Android absence/refetch proof; no device rerun |
| A/B/D review | OPEN | not performed |

## W14 - RabbitMQ quorum/reconnect + Mobile hardening

| Item | Status | Evidence / gap |
|---|---|---|
| Boot 3-node RabbitMQ 4.3 quorum profile | PASS | `local-w14-runtime-20261125-r10`, 3 nodes |
| Critical quorum / signal classic queues | PASS | 3 members; `notification.commands.v1` classic |
| Publisher behavior with leader killed | PASS | 753 confirmed, 745 cumulative after first loss (5 additional post-loss), 1 unknown outcome, 1 reconnect |
| Consumer behavior during node loss | PASS | 758 unique, 0 duplicates, 1 reconnect |
| Restore node and record recovery | PASS | 8.562 s, 3 members |
| Interruption -> reconnect -> backlog drain | PASS | 100/100, 10.265 s, 0 duplicates |
| Final invariant auditor | PARTIAL | messaging-only audit; no business data stores |
| Claim boundary | PASS | broker-profile only; no whole-system HA |
| M01 payload/privacy | PASS | 4-field allowlist, PIN field rejected |
| M02 receipt/payment copy | OPEN | A/D sign-off and device run external |
| M03 release faultpoint gate | PASS | static checks + FaultPointTests |
| M04 optional P1 | NOT ATTEMPTED | gates not all green |

## W15 - freeze, evidence and report

| Item | Status | Evidence / gap |
|---|---|---|
| Freeze Rabbit/Payment/OTel config | PASS | no package/framework upgrade; one test-only PyYAML pin |
| Clean-clone regression | PARTIAL | fresh clone at `d434e86`, C-owned suites in SDK container; whole service graph not booted |
| Payment suite | PASS | 114/114 |
| Broker/dedup/DLQ suite | PASS | Messaging 74/74 + W14 + rehearsal |
| Final happy trace | PARTIAL | W12 trace at `a143992`; no fresh `d434e86` trace |
| Final failure trace | PARTIAL | W12 evidence; failure paths covered by tests |
| Metrics/dashboard snapshots + raw config | PASS | W12 Prometheus/Grafana/collector files |
| Payment/idempotency report section | PASS | `report-contribution.md` |
| Rabbit reliability, commit-before-ACK, retry/DLQ | PASS | `report-contribution.md` |
| Notification/FCM and Pickup-PIN sections | PASS | `report-contribution.md` |
| Observability/fault tooling section | PASS | `report-contribution.md` |
| Limitations review | PASS | claim boundary in report/manifest |

## W16 - release, demo and oral defense

| Item | Status | Evidence / gap |
|---|---|---|
| Clean-clone/bootstrap rehearsal | PARTIAL | clone + suites; no full compose boot |
| Commit-before-ACK proof on release commit | PASS | 3 rounds x 3 scenario groups (4 tests each), TRX in `release-tests/` |
| Payment unknown/idempotency proof | PASS | 3 rounds + Payment 114/114 |
| FCM failure independence proof | PASS | Trip trust 144/144, `NotificationLossCanonicalConvergenceTests`; the rehearsal notification case covers job rollback/restart |
| Reliability demo 3x | PASS | 3 rounds x 3 scenario groups; 12/12 test executions, 9/9 TRX |
| Saga/Payment alternate compensation | PASS | 3 rounds |
| Oral defense drill | PASS (answer key) | `oral-defense.md`; no human examiner |
| Privacy/secret scan final | PASS | PIN CLEAN, W14 checks, secret scan |
| Fallback evidence package | PASS | `release-manifest.json`, `checksums.sha256` |
| Tag/checksum/contribution table | PASS (documented boundary) | manifest + contribution table; `member-c-w16-release` marks the audited baseline `073513d`; review-loop head `ba6464a` is post-tag. The 76-file `checksums.sha256` set is archival to `073513d`, not an integrated-tree checksum. Boundary recorded in `release-verification.md`; leader review accepted it (see `docs/INTEGRATION-2026-11-26-evidence-addendum.md`). |
| A/B/D human review | WAIVED (leader decision) | delivery leader is primary reviewer; external A/B/D sign-off waived for this delivery (see `docs/INTEGRATION-2026-11-26-evidence-addendum.md`). |
| Human privacy review of every structured log path | OPEN | external |

## Cross-team checklists (docs 21)

### C <-> A (Trip/Saga/Payment)

Trip owns lifecycle, Payment owns result: reviewed. Same `operationKey` and
stable message identity: tested. Duplicate payment message cannot double
transition: Payment inbox tests + rehearsal. Saga intent persists before
dispatch: A-owned tests, cited not claimed. Compensation uses exact identities:
rehearsal. Capture failure forward recovery: tested. Outbox ID stable: tested.
No clear PIN in Trip/Payment telemetry: scans clean. **A sign-off OPEN.**

### C <-> B (Matching/Driver/MQ)

Retry ownership, no fresh reservation ID, shared confirm semantics, manual ACK,
redelivery/dedup counters: reviewed in Messaging/Payment/HA evidence. Performance
runs preserve broker config: W13 profiles frozen. **B sign-off OPEN.**

### C <-> D (Notification/PIN/Mobile)

Payload contract, token registration behavior, no clear PIN, receipt copy
mapping: reviewed. Two-device FCM and positive PIN entry: **D sign-off/device
run OPEN.**

## Normative docs

`git diff f32aa6b..HEAD -- docs` is empty; canonical docs `00`-`05C` were not
changed. See `normative-docs-diff.txt`.

## Forbidden claims check

No evidence file claims whole-system HA, exactly-once transport, global
ordering, live provider/Firebase delivery, production capacity or Core Gate.
The W14 run and report state the broker-profile boundary explicitly.
