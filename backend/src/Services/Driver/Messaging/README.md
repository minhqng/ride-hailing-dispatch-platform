# Driver local transition intents

[DriverTransitionEvents.cs](DriverTransitionEvents.cs) defines the B-owned v1
DriverAvailable, DriverOffline, DriverReserved and DriverReservationReleased
contracts. The shared envelope and authoritative transaction own identity and
lineage. Production publication remains disabled. The optional
[relay worker](DriverOutboxWorker.cs) runs only in `OutboxRelayIsolatedTest`.
See the [Driver storage and activation gates](../README.md#local-authoritative-outbox).

## Disposable relay proof

`IsolatedOutboxRelay:Enabled` defaults to false. Enabling requires the exact
test environment, explicit local endpoint and credentials, a 32-character
lowercase hexadecimal IsolationId, and a disposable vhost/exchange named
`b-relay-test-{IsolationId}` with exact key `b-relay-test-{IsolationId}.sink`.
The explicit `ApprovedEvents` must contain only owned event names; there is
no default allowlist or production mode. The test fixture owns all declarations;
the adapter never declares shared topology or connects with default credentials.
See [options](../../DriverMatchingRelay/IsolatedRelayOptions.cs) for bounded
scan, attempt, lease, publish, settlement, backoff and scheduling settings.

`ClaimEligibleAsync` extends the store without changing `ClaimAsync` or
`SettleAsync`. It locks at most ScanLimit due rows, checks original JSON and
row identity in memory, then leases at most one eligible intent. A rotating
UUID cursor resumes after the last inspected row and wraps at the end. Invalid
rows retain state and attempts; an excluded page cannot permanently hide later
eligible work. This bounds work per poll, not the total time to scan a large
backlog; no production backlog SLA or durable hold/redrive is claimed.

The existing online/offline writers genuinely lack correlation and remain
excluded. Reservation round/correlation are never fabricated. Null causation
and null optional release reason are supported. Source timestamp comparison
accounts for PostgreSQL microsecond precision without editing stored JSON.
Correlation must also fit the pinned RabbitMQ client's 255-byte UTF-8 short-string
property. Overlength ASCII or Unicode lineage stays pending without attempts;
it is never truncated. The exact boundary is exercised against the actual shared
publisher and real broker.

The shared ConfirmedPublisher receives the stored envelope with JsonElement
payload. It preserves field names/types/values, including PascalCase Matching
fields, but whitespace/JSON representation need not be byte-identical.
Only actual Confirmed attempts a token/worker/expiry CAS to SENT. Unknown or
shutdown retains its lease for expiry/replay; negative known outcomes use the
existing retry/park policy. Failure abandons the affected connection/publisher,
with an owned retirement task and reconnect delay. One publication is in flight.
Readiness is unchanged while disabled; an enabled degraded relay reports 503.

Tests: [relay broker proofs](../../../../tests/DriverMatching.Integration/BoundedRelayBrokerTests.cs)
and [eligibility checks](../../../../tests/DriverMatching.Integration/RelayEligibilityTests.cs).
The disposable sink is not Trip acceptance. Production consumer compatibility,
routing, credentials, hold/redrive, synchronized clocks across hosts and the
shared channel recovery convention remain separate A/C/operations dependencies.
Disable the worker to roll back; retain all intent/lease/schema evidence.

Transport cleanup and shutdown follow the [explicit lifetime contract](../../DriverMatchingRelay/README.md); the publish timeout alone does not bound disposal.
