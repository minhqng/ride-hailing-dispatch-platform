# W14 local verification record

Date: 2026-11-25 (host clock)
Commit examined: `f32aa6b14c441650242d603b039bf1f096861bd8` plus the W14
worktree, committed as `207f3e6` and merged into `codex/member-c-w16`.
Host: Windows, .NET SDK 10.0.100, Python 3.12.10, Docker engine 28.3.3 in WSL
`CodexDocker` (no Docker Desktop CLI on the Windows host).

## Probe and messaging contract build

```text
dotnet build backend/tests/RabbitHa.Probe/RabbitHa.Probe.csproj -c Release --nologo
Build succeeded. 0 warnings, 0 errors.
```

## No-Docker messaging contract, settings and faultpoint tests

```text
dotnet test backend/src/BuildingBlocks/Messaging.Tests/Messaging.Tests.csproj -c Release \
  --filter "FullyQualifiedName~RabbitBrokerSettingsTests|FullyQualifiedName~FaultPointTests|FullyQualifiedName~RabbitTopologyContractTests"
```

Observed: **24 passed, 0 failed, 0 skipped**. The suite covers the single
endpoint pinning helper used by the probe's bounded host loop.

## Probe self-check (no broker)

```text
dotnet backend/tests/RabbitHa.Probe/bin/Release/net10.0/RabbitHa.Probe.dll self-check \
  --result-file evidence/member-c/w14-rabbit-ha/probe-self-check.json
```

Observed: `PROBE_SELF_CHECK_PASS`. The probe accepted three endpoints, listed
the nine queue roots, rejected a production-enabled faultprovider and refused
to arm a default-disabled provider. No broker connection was used.

## Notification payload/privacy tests

```text
dotnet test backend/tests/Notification.Tests/Notification.Tests.csproj -c Release --no-build \
  --filter "FullyQualifiedName~W14PayloadPrivacyTests|FullyQualifiedName~FcmSenderTests"
```

Observed: **19 passed, 0 failed, 0 skipped**.

## Static 3-node profile readiness and probe helpers

```text
python scripts/test/rabbit-ha-probe.py --check
python -m unittest scripts.test.test_rabbit_ha_probe -v
```

Observed: **16 static profile checks passed** (three 4.3.6 nodes,
loopback-only ports, distinct node names/volumes, no auto-restart,
deterministic join entrypoint, required cookie, `.env.example` documentation)
and **5 probe-helper tests passed**.

## Executed 3-node runtime probe

Command (WSL Docker, evidence outside OneDrive, then copied into this folder):

```powershell
$env:W14_DOCKER = 'wsl -d CodexDocker -e docker'
python scripts/test/rabbit-ha-probe.py --execute `
  --run-id local-w14-runtime-20261125-r10 `
  --evidence-dir C:\Users\leanh\AppData\Local\Temp\opencode\w14-r10-evidence
```

Observed: `PROBE_EXIT=0`, run status **PASS**, 13/13 assertions true.

| Phase | Observed |
|---|---|
| Start | 3 online nodes, broker 4.3.6 |
| Critical queue | `payment.commands.v1` quorum, durable, 3 members |
| Signal queue | `notification.commands.v1` classic, durable |
| Node loss | `rabbitmq-1` (quorum leader) killed; 2 nodes online; leader moved to `rabbitmq-3` |
| Publisher | 754 attempts, 753 confirmed, 745 after first loss, 1 unknown, 1 reconnect |
| Consumer | 758 deliveries, 758 unique, 0 duplicates, 1 reconnect |
| Post-loss | 5/5 confirmed and consumed |
| Backlog | 100 published with no consumer; high-water 100; 100/100 consumed; drained to 0/0 in 10.265 s; 0 duplicates |
| Restore | `rabbitmq-1` online in 8.562 s; 3 queue members |
| Post-restore | 3 confirmed, 3 consumed, 0 duplicates |
| Final audit | critical queue empty and quorum; retry/dead/rejected/reconcile empty |

Retained under `runtime-local-20261125-r10/` (`run.json`, `summary.md`,
`runtime-status.json`, `probe/` and the redacted compose log).

### Reconnect caveat

The probe's reconnect loop tries each configured endpoint with a bounded
timeout. RabbitMQ.Client's multi-endpoint resolver blocked on the killed
endpoint in this WSL/Docker environment. The loop is probe-local scaffolding;
application-service reconnect behavior is not claimed.

## Privacy/payload and release-faultpoint static checks

```text
python scripts/security/check-w14-release-privacy.py
```

Observed: **12 checks passed**. Covered faultpoint environment gating and
default-off behavior, no production construction of an enabled fault provider,
Development-only `/dev/` routes in Payment and Gateway, the four-field FCM data
allowlist, no account ID in that allowlist, no clear PIN/business-success field
in the notification signal, no debug/fault harness in Android release sources,
no credential assignment or clear-PIN field in this evidence folder, and the
tracked-file high-confidence secret scan.

## Remaining unexecuted gates

- No GitHub Actions run ID is claimed.
- Application service reconnect under broker loss is not proven; the probe
  exercises the shared publisher/consumer, not every hosted service.
- PostgreSQL/Redis failure behavior is out of scope.
- No `tc`/Toxiproxy network partition is claimed.
- No live Firebase/device delivery, A/D receipt-copy sign-off or human privacy
  review is claimed.
