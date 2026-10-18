# Payment runtime and Mobile contract

Development simulator routes are local controls, not authenticated Mobile APIs.
Trip/Saga owns creation and durable storage of `operationKey` before sending any
Authorize/Capture/Void command. Redelivery preserves that key. Reusing a key with
changed trip/type/amount/currency/authorization reference returns conflict.
Ordinary POST replay returns the canonical current result and never retries work.

`Contracts/PaymentContracts.cs` defines six v1 events and a safe receipt view.
Events are recorded in `payment_events` in the same transaction as state; event
identity is stable for an operation/state. With Messaging:Enabled, the durable Outbox relay publishes these events and marks sent only
after confirm. Unknown results retain the same messageId for delayed replay.

Receipt PENDING/CAPTURE_PENDING means checking status, never definite failure.
The amount/currency originate in the trusted Trip/Fare request, not mobile input.
Trip decides Trip transitions; these events never write its database. A/D still
need to approve the wire contract and connect the authenticated receipt route.

## Reconciliation and explicit retry

GET `/dev/payment/operations/{key}/reconcile` reads durable outcome without calling
the provider. POST `/dev/payment/operations/{key}/retry` with `{"mode":"SUCCESS"}`
executes pending work under its existing key and immutable request. Both require
PostgreSQL and Development. A missing operation returns 404; retry response is
current state (inspect the body, not HTTP 200 alone). A lost response after effect
commit reconciles to that existing result. This is the transactional simulator,
not an external financial provider. Saga scheduling belongs to A.

`RideHailing.Payment` Meter exposes idempotency, unknown, reconciliation and mode
outcome counters without per-trip/operation tags. N=10/50/100 tests synchronize
callers and assert operation/event counts in PostgreSQL for all three effect types.

`python scripts/test/payment-smoke.py` requires a disposable Compose project: it
sends SIGKILL to Payment for authorize/capture/void, restarts the service and checks
stable provider/result identity. Do not run it against a shared demo instance.

Capture recovery in the simulator has a durable budget of three provider attempts
(initial attempt included). Timeout, transient failure or decline on the final
attempt transitions to REQUIRES_REVIEW and stages PaymentRequiresReview atomically.
Replay does not spend the budget; further automatic retries cannot perform an
effect after review is required. Human resolution is a later owned workflow.
This business budget is separate from broker delivery attempts. Trip completion
is unchanged. Existing rows migrate to a lower bound of one attempt because old
versions did not retain retry counts; exact historical counts cannot be recovered.
