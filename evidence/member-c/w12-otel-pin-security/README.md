# Member C Week 12 — observability, broker metrics and Pickup-PIN trust support

Status: **implementation + local verification complete for the C-owned surface**.
This is **not** a Core Gate declaration and not a two-device run.

> Historical counts in this file were captured before the W13/W14 tests were
> merged. The release re-run totals on the clean clone are in
> `../final/release-manifest.json` (Payment 114, Notification 36, Messaging 40,
> Security 13, Observability 8).

- Branch: `codex/member-c-w16`
- Base: `origin/main` = `f32aa6b14c441650242d603b039bf1f096861bd8`
- Normative docs `00`-`05C` are unchanged (`normative-docs-diff.txt`).
- Committed on `codex/member-c-w16`; the final release commit and checksums are
  recorded in `evidence/member-c/final/release-manifest.json`.
- Tests used a real Docker daemon exposed from WSL:
  `DOCKER_HOST=tcp://172.17.230.75:2375`. No Docker Desktop CLI is installed on
  the Windows host; this is the actual executed environment, not a mock.

## Implemented

### OTel resource identity and propagation

- New shared `RideHailing.Observability.ServiceTelemetry` sets
  `service.name`, `service.instance.id`, `deployment.environment` and
  `service.namespace=ride-hailing`.
- Payment, Notification and Gateway now use the same helper.
- Payment/Notification OTLP exporters are opt-in with
  `OTEL_EXPORTER_OTLP_ENDPOINT`.
- Existing transport propagation is preserved and now covered by tests:
  producer trace -> `traceparent` transport header -> consumer
  `messaging.process` parent; Payment event creation stores `trace_parent` and
  the outbox reparents publish to that creation trace.

### Spans and metrics

- Payment: `payment.command`, `payment.retry`, `payment.reconcile`,
  `payment.outbox` spans; command duration, provider outcome/state,
  idempotency hit, unknown, reconciliation and outbox metrics.
- Notification: `notification.intake`, `notification.deliver`,
  `notification.fcm.send` spans; intake, delivery, FCM outcome and duration
  metrics.
- Messaging: publish outcome/duration, consumer delivery/latency,
  redelivery, retry, DLQ and real queue-depth gauge.
- `BrokerQueueMetricsProbe` samples the service-owned queue family (root +
  retry/dead/reconcile/rejected) every 5 seconds on a dedicated channel.
  Sampling failure is diagnostic-only and never fails the business consumer.
- Failure diagnostic reasons redact 4–8 digit PIN-like sequences before they
  enter broker headers.

### Dashboard / local observability stack

- `compose.yaml` `obs` profile now contains OTel Collector, Jaeger,
  Prometheus and Grafana.
- Dashboard `infra/grafana/dashboards/ride-hailing-observability.json`,
  UID `ride-hailing-w12`, has 10 useful panels only: service identity,
  Payment outcomes/idempotency/unknown/reconcile, Payment latency,
  Notification intake/delivery/FCM, Notification latency, queue depth,
  redelivery/retry/DLQ, consumer latency and Payment outbox.
- All 18 panel targets were executed against Prometheus and returned
  `success` (`dashboard-query-check.json`). Payment panels had real series;
  Notification/broker panels were empty because only Payment was live during
  that local run.

### Pickup-PIN trust support (C-owned, A remains authority)

- `PickupPinAttemptPolicy`: bounded wrong-attempt count, attempt window,
  lockout, remaining attempts and successful-reset semantics. Storage and
  challenge lifecycle remain A-owned.
- `PickupPinPrivacy`: secret field-name detection, numeric-secret detection,
  redaction and trace attribute/baggage guard.
- FCM test proves the v1 data-only payload has only the four safe fields and
  that an injected `pickupPin` field is rejected by the strict signal contract.
- Source-sink scan covers backend structured logs, trace attributes/baggage,
  Android production logging, analytics, FCM model and generic Pickup error
  body: 0 clear-PIN references.

## Exact executed verification

### Build

```powershell
dotnet build backend/RideHailing.Backend.slnx -v:minimal
```

Result: `Build succeeded`, `0 Error(s)`. A full rebuild emits only
pre-existing warnings in A-owned `Trip.Tests` (EF1002/xUnit2000); see
`build.txt`.

### Test suites (real Postgres/RabbitMQ containers)

```powershell
$env:DOCKER_HOST='tcp://172.17.230.75:2375'
dotnet test backend/src/BuildingBlocks/Observability.Tests/Observability.Tests.csproj --no-build -v:minimal
dotnet test backend/src/BuildingBlocks/Security.Tests/Security.Tests.csproj --no-build -v:minimal
dotnet test backend/src/BuildingBlocks/Messaging.Tests/Messaging.Tests.csproj --no-build -v:minimal
dotnet test backend/tests/Payment.Tests/Payment.Tests.csproj --no-build -v:minimal
dotnet test backend/tests/Notification.Tests/Notification.Tests.csproj --no-build -v:minimal
dotnet test backend/tests/Trip.Tests/Trip.Tests.csproj --no-build --filter "FullyQualifiedName~DriverRuntimeHttpTests.Start_is_blocked_and_Driver_reads_and_commands_enforce_actor_session_and_assignment" -v:minimal
```

| Suite | Passed | Failed |
|---|---:|---:|
| Observability.Tests | 8 | 0 |
| Security.Tests (JWT/role negative suite included) | 29 | 0 |
| Messaging.Tests | 56 | 0 |
| Payment.Tests | 114 | 0 |
| Notification.Tests | 24 | 0 |
| A-owned Trip Start/assignment gate (cross-boundary check) | 1 | 0 |

Raw console output: `test-observability.txt`, `test-security.txt`,
`test-messaging.txt`, `test-payment.txt`, `test-notification.txt`,
`test-trip-pin-gate.txt`. Worker-focused reruns:
`test-payment-worker.txt` (3 passed) and `test-notification-worker.txt`
(1 passed).

### Real OTLP -> Collector -> Jaeger trace evidence

The Payment host was run with Development in-memory storage and:

```powershell
$env:OTEL_EXPORTER_OTLP_ENDPOINT='http://172.17.230.75:14317'
$env:OTEL_EXPORTER_OTLP_PROTOCOL='grpc'
dotnet backend/src/Services/Payment/bin/Debug/net10.0/Payment.dll
```

Real exported traces (Jaeger API JSON retained):

| Artifact | Trace ID | Observed shape |
|---|---|---|
| `jaeger-167e941ff0a393e403eca212fca0aada.json` | `167e941ff0a393e403eca212fca0aada` | HTTP 200 + child `payment.command` |
| `jaeger-c0c10788cd67e2bc43cb990020ddad25.json` | `c0c10788cd67e2bc43cb990020ddad25` | HTTP 504 failure + `payment.command` error |
| `jaeger-7bd5e9b25da2535580af8f8841b5927a.json` | `7bd5e9b25da2535580af8f8841b5927a` | idempotent replay HTTP 200 after the 504 |

Scope: this is a real local Payment HTTP->command trace, not a Trip->Payment
distributed Saga trace. The broker producer/consumer trace-parent proof is
`PaymentMessagingTests.Payment_commits_before_ack_and_carries_the_producer_trace`
and `PaymentOutboxTests.Creation_trace_is_persisted_and_outbox_publish_is_reparented_to_it`.

Real Prometheus observations (`prometheus-query-results.json`) show
`service_name="ride-hailing-payment"`,
`service_instance_id="ride-hailing-payment-duck-93341ad7b7cb4db5b52ec7407d96a5db"`,
`deployment_environment="Development"`, `payment_provider_outcome_total`
series for `Applied/Authorized` and `Pending/Authorizing`, and Payment command
histogram buckets. The Collector/Prometheus exporter exposes the resource
identity on `target_info` as `exported_job`/`exported_instance`; the dashboard
uses those target labels for the service-instance stat panel.

Grafana API proof: dashboard UID `ride-hailing-w12`, 10 panels, provisioned
under folder `Ride Hailing` (`grafana-dashboard.json`). Compose validation:
`docker compose --profile obs config --quiet` exit 0 and expected services
(`compose-validation.txt`).

### PIN secrecy proof

```powershell
pwsh -NoProfile -File evidence/member-c/w12-otel-pin-security/scan-pin-secrecy.ps1
```

Result: PASS, 0 matches in six production sinks (`pin-secrecy-scan.txt`).
The scan excludes test fixtures.

```powershell
wsl -d CodexDocker -e bash -lc 'cd "/mnt/c/Users/leanh/OneDrive/Documents/ChatGPT/Ride hailing app/ride-hailing-dispatch-platform" && bash scripts/security/scan-secrets.sh'
```

Result: `Secret scan passed` (`secret-scan.txt`).

Automated tests additionally prove: `pickupPin` cannot deserialize into the
notification signal, FCM data contains no clear PIN, trace headers propagate
only `traceparent`/`tracestate` (never baggage), failure reasons redact
PIN-like numbers, and the attempt policy locks/expires/resets correctly.

## Remaining gaps — do not read this as Core Gate green

1. **A-owned PickupChallenge is still absent from this checkout.** There is no
   `PickupChallenge` table/verifier/lifecycle to review. The Trip Start endpoint
   currently fails closed with `412 PICKUP_VERIFICATION_REQUIRED`; there is no
   positive current-PIN path. Therefore C-W12-M01 (storage/security review),
   C-W12-M04 (Rescue revokes old challenge), C-W12-M05 (stale Driver cannot
   verify) and the positive Start proof are **not closed**.
2. C provides the attempt/rate-limit policy and secrecy guards, but they are
   not wired into A's challenge verifier because A authority is not present.
3. No real two-device Rider PIN display / Driver PIN entry / Android logcat
   capture was run. D's Mobile integration remains external; C-W12-M07 is
   limited to production source scan.
4. No live Firebase project, device token or FCM delivery is claimed. FCM is
   proven only by the HTTP protocol fixture.
5. Notification spans/metrics are proven by automated tests, not by a live
   OTLP export. The local dashboard’s Notification/broker panels were empty
   during the Payment-only run.
6. Broker queue depth/consumer latency were proven with a real RabbitMQ
   Testcontainers path; no long-running production broker soak was performed.
7. **Core Gate / C-W12-12 is not claimed.** There is no A/B/D human review,
   no Android device evidence and no full Trip->Payment distributed trace.
   Local green suites do cover Payment idempotency, ACK/confirm/dedup,
   Outbox/Saga Payment tests, JWT/role negatives, DB credential isolation and
   secret/PIN scans, but that is not the complete shared Core Gate.

## Changed files

See `changed-files.txt` for the exact working-tree status and diffstat.
