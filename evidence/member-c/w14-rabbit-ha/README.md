# Member C W14 — RabbitMQ HA/reconnect validation + Mobile hardening

**Status: configuration and static/code checks executed; no passing runtime
broker result is retained. The native Docker CLI is not on PATH in this shell.**

This folder does not claim an executed HA result. A WSL Docker runtime was
discovered later (`W14_DOCKER` opt-in) and partial runtime attempts reached the
node-loss/reconnect phase, but the full backlog/restore sequence did not complete
on this workstation. Those partial attempts are not retained as acceptance
evidence. The CI workflow `.github/workflows/rabbit-ha.yml` runs the same probe
on a Docker-capable runner.

## Scope

- Disposable 3-node RabbitMQ 4.3 quorum profile: `compose.rabbit-ha.yaml`.
- Deterministic single-node loss, publisher-confirm/reconnect, consumer
  reconnection, consumer outage/backlog drain and node restoration:
  `scripts/test/rabbit-ha-probe.py`.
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

Allowed, only after the runtime probe actually passes:

> The tested RabbitMQ 4.3 quorum profile tolerated the demonstrated
> single-broker-node loss under the recorded conditions.

Forbidden:

> The entire system is highly available.

PostgreSQL, Redis, the backend services, FCM delivery and the Android client
remain separate failure domains. This probe does not exercise PostgreSQL/Redis
HA, every hosted service's reconnect loop, FCM delivery, device behavior,
exactly-once transport or production capacity.

## Runtime proof steps (not executed here)

Prerequisites: Docker Engine/Compose, .NET 10 SDK, Python 3, PyYAML.

Set `RABBITMQ_USER`, `RABBITMQ_PASSWORD` and `RABBITMQ_HA_COOKIE` in the
environment first. The cookie must be identical on all three nodes and distinct
from the broker password. Use a fresh isolated project/volumes for a
reproducible run; if a previous run was kept up, tear it down with
`docker compose -p ride-hailing-rabbit-ha -f compose.rabbit-ha.yaml down -v`
first.

```bash
python3 scripts/test/rabbit-ha-probe.py --execute \
  --evidence-dir evidence/member-c/w14-rabbit-ha/runtime
```

For a WSL/remote Docker command instead of a native `docker` executable:

```bash
export W14_DOCKER='wsl.exe -d CodexDocker -- docker'
python3 scripts/test/rabbit-ha-probe.py --execute \
  --evidence-dir evidence/member-c/w14-rabbit-ha/runtime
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
   connections are deliberately pinned to the target node; reconnection uses
   the full three-endpoint list through the shared `Messaging:Hosts` factory.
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
`processed_messages` transaction. Unknown publisher outcomes are never counted
as delivered; only positive confirms are.

## Evidence in this folder

| File | Meaning |
|---|---|
| `runtime-status.json` | Actual local readiness result: static profile passed, Docker unavailable, runtime `NOT_RUN`. |
| `probe-self-check.json` | Actual no-broker probe self-check: three endpoints, critical queue list, faultpoint release gating. |
| `static-security-checks.json` | Actual local payload/privacy, release-faultpoint, Android-release-source and tracked-secret checks. |
| `local-verification.md` | Exact local test commands and observed pass counts, with the runtime gap stated. |

Runtime files (`run.json`, `summary.md`, probe logs) are intentionally absent
until the probe is executed on a Docker-capable host. Do not add invented
metrics or synthetic pass results here.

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

- No Docker on the local evidence host, so no node-loss, reconnect, backlog or
  quorum-replication result is claimed locally.
- CI execution is configured but has not been run from this workspace; no
  GitHub run ID is claimed.
- This is a RabbitMQ-only profile. PostgreSQL/Redis persistence and the full
  service graph were not made HA.
- The probe does not run every hosted service's reconnect loop; it uses the
  shared Messaging publisher/consumer and the topology contract.
- C-W14-06's business invariant auditor was not run: this profile has no
  Trip/Driver/Payment data stores or service graph. Only a messaging-only final
  audit is implemented.
- The deterministic interruptions are a broker-node kill and a stopped
  consumer. No `tc`/Toxiproxy network emulation or arbitrary packet partition
  is claimed.
- FCM/Firebase and physical Android delivery, A/D receipt-copy sign-off and a
  human privacy review remain external.
