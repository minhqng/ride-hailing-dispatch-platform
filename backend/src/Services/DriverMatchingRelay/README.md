# DriverMatchingRelay

Shared source files compiled into both the Driver and Matching services (linked
from each `.csproj`); it is not a deployable service and has no database.

| File | Purpose |
|---|---|
| `IsolatedRelayOptions.cs` | Validated options for the test-only isolated outbox relay (scan size, attempts, lease, publish/cleanup/stop timeouts, backoff) |
| `IsolatedRelayPublisher.cs` | RabbitMQ publisher used by that relay: one publication at a time, broker confirms, owned connection retirement |
| `IsolatedRelayHealth.cs` | Readiness signal; the service reports not-ready while the relay is degraded |
| `SafeTelemetry.cs` | Wraps metrics, tracing and logging so an observer failure cannot change a committed business result |

`IsolatedOutboxRelay:Enabled` is off by default and is used only by
`backend/tests/DriverMatching.Integration` against a disposable broker vhost.
Production publishing uses `DriverFactRelay` (Driver) and the Matching outbox
worker instead; the two relay kinds cannot be enabled together.

Timeout rules enforced by validation: the lease must exceed publish + settlement
+ 2 s, and `StopSeconds ≥ PublishSeconds + CleanupSeconds + SettlementSeconds + 2`.
