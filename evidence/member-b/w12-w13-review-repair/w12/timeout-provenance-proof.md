# Dependency budget versus caller cancellation

The final source audit identified an additional instance of the requested R1/R2
cancellation distinction: Matching's existing five-second authority budget was
passed as the HTTP adapter's only cancellation token. A budget expiration could
therefore look like user/shutdown cancellation and avoid a breaker failure.

Two deterministic query/reserve regressions reproduce that behavior in
`validation/budget-provenance-before.log`. They use an already-canceled owned
budget and a still-active caller, without sleeps. Both fail against the previous
adapter behavior. The corrected focused run passes all 23 breaker/protocol cases
in `validation/budget-provenance-after.log`.

The application now carries the operation-budget token and caller token
separately. Compatible default interface overloads retain existing adapter
implementations; the production HTTP authority implements the explicit context.
Caller/shutdown cancellation releases its admission without failure and still
propagates. Dependency-budget or HttpClient timeout counts one failure and stays
unavailable/uncertain. The existing application budget and retry owner remain;
there is no new timer, retry, hedge, reservation identity or wire field.

The initial final-validation attempt at source `617879d` was intentionally stopped
before delivery. Its partial results and original nullable warning are retained
under `validation/pre-timeout-provenance-audit/`. Owned test resources were
identified and stopped; that attempt is not accepted as final validation.
The follow-up is appended linearly, preserving all earlier checkpoints.
