# W14 local verification record

Date: 2026-11-25 (host clock)
Commit examined: `f32aa6b14c441650242d603b039bf1f096861bd8` plus uncommitted W14 work.
Host: Windows, .NET SDK 10.0.100, Python 3.12.10, **no Docker CLI/daemon**.

## Commands and observed results

### Probe and messaging contract build

```text
dotnet build backend/tests/RabbitHa.Probe/RabbitHa.Probe.csproj -c Release --nologo
Build succeeded. 0 warnings, 0 errors.
```

### No-Docker messaging contract, settings and faultpoint tests

```text
dotnet test backend/src/BuildingBlocks/Messaging.Tests/Messaging.Tests.csproj -c Release \
  --filter "FullyQualifiedName~RabbitBrokerSettingsTests|FullyQualifiedName~FaultPointTests|FullyQualifiedName~RabbitTopologyContractTests"
```

Observed: **23 passed, 0 failed, 0 skipped**. The first run exposed one
test-only assertion gap where a multi-endpoint TLS factory exposed its SSL
option only on endpoints; `CreateFactory` now also sets the factory-level SSL
option and the final run is green.

### Probe self-check (no broker)

```text
dotnet backend/tests/RabbitHa.Probe/bin/Release/net10.0/RabbitHa.Probe.dll self-check \
  --result-file evidence/member-c/w14-rabbit-ha/probe-self-check.json
```

Observed: `PROBE_SELF_CHECK_PASS`. The probe accepted three endpoints, listed
the seven critical queue names, rejected a production-enabled faultprovider and
refused to arm a default-disabled provider. No broker connection was used.

### Notification payload/privacy tests

```text
dotnet test backend/tests/Notification.Tests/Notification.Tests.csproj -c Release --no-build \
  --filter "FullyQualifiedName~W14PayloadPrivacyTests|FullyQualifiedName~FcmSenderTests"
```

Observed: **19 passed, 0 failed, 0 skipped**.

### Static 3-node profile readiness and probe helpers

```text
python scripts/test/rabbit-ha-probe.py --check
python -m unittest scripts.test.test_rabbit_ha_probe -v
```

Observed: **16 static profile checks passed** (three 4.3.6 nodes,
loopback-only ports, distinct node names/volumes, no auto-restart,
deterministic join entrypoint, required cookie, `.env.example` documentation)
and **5 probe-helper tests passed**. The native Docker CLI was not found on
PATH, so the default readiness result is `NOT_RUN`. A WSL Docker runtime was
discovered later and used for partial exploratory attempts via `W14_DOCKER`;
those attempts reached node-loss/reconnect but did not complete the full
backlog/restore sequence, so no passing runtime artifact is retained or claimed.

### Privacy/payload and release-faultpoint static checks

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

## Runtime steps intentionally not executed

No Docker result is claimed. The following are configured but unexecuted on
this host:

- `docker compose -p ride-hailing-rabbit-ha -f compose.rabbit-ha.yaml up`;
- real three-node quorum replication;
- one-node kill/recovery;
- publisher-confirm/reconnect and consumer reconnect;
- consumer outage, 100-message backlog growth and drain;
- quorum leader election/rejoin observations;
- post-restore publish/consume.

Run `.github/workflows/rabbit-ha.yml` or the documented `--execute` command on a
Docker-capable host to produce `run.json` and `summary.md`. This record must not
be updated with metrics from a run that did not occur.

## Mobile review notes

- M01: FCM data payload allowlist and unknown-field rejection are tested; live
  Firebase/device delivery is not claimed.
- M02: existing Android unit/UI tests already cover truthful
  `CAPTURE_PENDING`/`REQUIRES_REVIEW` copy without rolling back `COMPLETED`;
  A/D sign-off and a device run remain external.
- M03: release faultpoint checks above are green. The optional P1 (M04) was not
  attempted because not all gates are green.
