# Member C W14 - RabbitMQ HA/reconnect validation + Mobile hardening

**Status: runtime PASS on the isolated 3-node profile.**

The WSL Docker runtime (`W14_DOCKER='wsl -d CodexDocker -e docker'`) executed
the complete probe on 2026-11-25. All 13 final assertions are true. The run is
retained under `runtime-local-20261125-r10/`.

- Run: `local-w14-runtime-20261125-r10`
- Recorded base: `f32aa6b14c441650242d603b039bf1f096861bd8` with the W14 working
  tree. That tree was committed as `207f3e6`; evidence commit `16add72`; merge
  `3e4c067`.
- Broker: RabbitMQ `4.3.6` management image
- Result: **PASS** (`runtime-local-20261125-r10/runtime-status.json`)

## Scope

- Disposable 3-node RabbitMQ 4.3 quorum profile: `compose.rabbit-ha.yaml`.
- Deterministic single-node loss, publisher-confirm/reconnect, consumer
  reconnection, consumer outage/backlog drain, node restoration and a final
  messaging audit: `scripts/test/rabbit-ha-probe.py`.
- Probe implementation uses the production publisher-confirm and manual-ACK
  building blocks: `backend/tests/RabbitHa.Probe`.
- Critical/non-critical queue declaration contract:
  `RabbitTopologyV1` plus `RabbitTopologyContractTests`.
- Optional multi-endpoint broker configuration for hosts that need it:
  `Messaging:Hosts` in `RabbitBrokerSettings`.
- W14-M01 payload/privacy checks: `W14PayloadPrivacyTests` and
  `scripts/security/check-w14-release-privacy.py`.
- W14-M03 release faultpoint gating: `FaultPointTests` and the same static
  security script.

## Claim boundary

Allowed:

> The tested RabbitMQ 4.3 quorum profile tolerated the demonstrated
> single-broker-node loss under the recorded conditions.

Forbidden:

> The entire system is highly available.

PostgreSQL, Redis, the backend services, FCM delivery and the Android client
remain separate failure domains. This probe does not exercise PostgreSQL/Redis
HA, every hosted service's reconnect loop, FCM delivery, device behavior,
exactly-once transport or production capacity.

## Measured result (r10)

| Phase | Observed |
|---|---|
| Start | 3 online nodes, broker `4.3.6`, topology declared through the shared publisher |
| Critical queue | `payment.commands.v1` = `quorum`, durable, 3 members |
| Signal queue | `notification.commands.v1` = `classic`, durable |
| Node loss | Killed `rabbitmq-1`, the quorum leader; 2 nodes remained online; leader moved to `rabbitmq-3` |
| Publisher | 754 attempts, 753 confirmed, 745 cumulative confirmed after first loss (5 additional post-loss publishes), 1 unknown outcome, 1 reconnect, 0 failed reconnect attempts |
| Consumer | 758 deliveries, 758 unique, 0 duplicates, 1 reconnect |
| Post-loss publishes | 5/5 confirmed and consumed |
| Backlog | 100 published while no consumer; depth high-water 100; 100/100 consumed; drained to ready=0/unacked=0 in 10.265 s; 0 duplicates |
| Restore | `rabbitmq-1` back online in 8.562 s; queue has 3 members |
| Post-restore | 3 confirmed, 3 consumed, 0 duplicates |
| Final audit | Critical queue empty and quorum; retry/dead/rejected/reconcile queues empty |

The single `Unknown` publisher outcome is retained, not hidden. Only positive
confirms are counted as delivered.

### Reconnect implementation note

The probe's reconnect uses a bounded, per-endpoint host loop. RabbitMQ.Client's
multi-endpoint resolver kept waiting on the killed endpoint in this WSL/Docker
environment instead of moving to a healthy survivor. The probe therefore tries
each configured endpoint with a bounded timeout. This is probe-local
scaffolding: it does not claim that every hosted application service reconnects
identically. The shared `ConfirmedPublisher` and `ManualAckConsumer` building
blocks are still the code under test.

## Evidence in this folder

| File | Meaning |
|---|---|
| `runtime-local-20261125-r10/run.json` | Actual executed phases, assertions, claim boundary and measurements. |
| `runtime-local-20261125-r10/summary.md` | Human-readable result of the same run. |
| `runtime-local-20261125-r10/runtime-status.json` | Machine-readable `runtime=EXECUTED`, `result=PASS`. |
| `runtime-local-20261125-r10/probe/` | Raw publisher/consumer results, delivery logs, topology and compose log. |
| `runtime-status.json` | Current readiness/result (copied from the passing run). |
| `probe-self-check.json` | No-broker probe self-check: three endpoints, critical queue list, faultpoint release gating. |
| `static-security-checks.json` | Payload/privacy, release-faultpoint, Android-release-source and tracked-secret checks. |
| `local-verification.md` | Exact commands and observed pass counts. |
| `mobile-hardening.md` | W14-M01/M02/M03 review notes and external gates. |

No password, cookie, payload or token is written to the evidence. The probe
redacts the broker password and cookie from the compose log.

## Reproduce

Prerequisites: Docker Engine/Compose, .NET 10 SDK, Python 3, PyYAML.

```powershell
$env:W14_DOCKER = 'wsl -d CodexDocker -e docker'
python scripts/test/rabbit-ha-probe.py --execute `
  --run-id local-w14-runtime-<id> `
  --evidence-dir <fresh-directory-outside-the-repo>
```

The script:

1. Validates the isolated Compose profile and refuses a conflicting Compose
   project identity.
2. Boots `rabbitmq-1..3`, waits for three online nodes, and declares the
   versioned topology through the real `ConfirmedPublisher` path.
3. Asserts `payment.commands.v1` is a three-member quorum queue and
   `notification.commands.v1` remains a classic signal queue.
4. Starts a consumer on the current quorum leader and a publisher loop on the
   same node, then kills that node with `docker compose kill`. The initial
   connections are deliberately pinned to the target node; reconnection tries
   the configured endpoints in a bounded sequence.
5. Requires a publisher outcome observation of loss, a reconnect, and at least
   one confirmed publish after the loss. Requires the consumer to reconnect and
   consume confirmed post-loss messages.
6. Stops the consumer, confirms a 100-message backlog while no consumer is
   present, restarts the consumer, drains to ready=0/unacknowledged=0, and
   compares every confirmed backlog message ID with the probe's durable local
   log.
7. Restarts the killed node, waits for three online nodes and three quorum
   members, then confirms and consumes messages again.
8. Writes `run.json`, `summary.md`, probe logs and per-phase delivery logs. It
   tears the isolated project down unless `--keep-up` is passed.

The probe's file-backed dedup marker is probe-local. It demonstrates the
manual-ACK/dedup shape but is not a replacement for a service-owned PostgreSQL
`processed_messages` transaction.

## Mobile hardening reviews

- **M01 payload/privacy:** the notification signal is an ID-only signal; the
  FCM data map is exactly `notificationId`, `resourceType`, `resourceId`,
  `eventType`; account routing context is excluded. Unknown PIN/business fields
  are rejected by JSON unmapped-member policy. No live FCM project/device is
  claimed.
- **M02 receipt/payment copy:** existing Android tests already distinguish
  `CAPTURED`, `CAPTURE_PENDING`, `REQUIRES_REVIEW`, `AUTHORIZED`, and
  `UNAVAILABLE` without rolling a completed Trip back. This review does not
  substitute for A/D sign-off or a device run.
- **M03 release faultpoints:** faultpoints are explicitly injected, disabled by
  default, rejected outside Testing/Demo, and `/dev/` routes are gated behind
  Development. No Android release source references a debug/fault harness.
- **M04 optional P1:** not attempted; gates are not all green.

## Remaining gaps

- No GitHub Actions run ID is claimed. The workflow is configured; the retained
  result is the local WSL Docker run.
- This is a RabbitMQ-only profile. PostgreSQL/Redis persistence and the full
  service graph were not made HA.
- The probe does not run every hosted service's reconnect loop; it uses the
  shared Messaging publisher/consumer and the topology contract.
- C-W14-06's business invariant auditor is messaging-only: this profile has no
  Trip/Driver/Payment data stores or service graph.
- The deterministic interruptions are a broker-node kill and a stopped
  consumer. No `tc`/Toxiproxy network emulation or arbitrary packet partition
  is claimed.
- FCM/Firebase and physical Android delivery, A/D receipt-copy sign-off and a
  human privacy review remain external.
