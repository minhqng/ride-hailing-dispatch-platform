# Matching observability and dependency backpressure

[MatchingTelemetry](../Application/MatchingTelemetry.cs) records stage, candidate,
attempt, reconciliation, pass and Redis-discovery observations. Candidate events
carry frozen distance in metres and age in seconds; identities remain outside
metric labels. Attempt counts include local circuit fast failures and are not
counts of distinct reservations. The durable ledger owns operation counts.

The process-local singleton [Driver breaker](../Infrastructure/DriverAuthorityCircuitBreaker.cs)
classifies complete HTTP/protocol replies. Malformed successful-status bodies
count as dependency failures. Supported business denials retain the existing
reset policy. Five consecutive failures open the circuit for ten seconds;
only one current generation-bound lease owns a half-open probe. Old success,
failure or cancellation cannot alter a newer generation. There is no added
HTTP retry or hedging layer; uncertainty still reconciles the original identity.
The application dependency-budget token travels separately from caller/shutdown
cancellation. A budget timeout counts as a dependency failure; caller cancellation
releases only its owned admission without judging dependency health.

[Safe telemetry](../../DriverMatchingRelay/SafeTelemetry.cs) isolates callbacks
from durable stage/attempt finalization and business outcomes. Diagnostic ledger
queries are read-only and do not establish current Trip assignment authority.
PINs, credentials, payloads and coordinates are excluded. Production trace
retention and access policies remain deployment review requirements.
