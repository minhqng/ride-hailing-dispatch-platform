# Isolated transport lifetime

Driver and Matching compile these B-owned helpers separately. There is one hosted
worker, one serialized claim/publication and one transport owner per service host.
Activation remains disabled by default and restricted to disposable local sinks.

`PublishSeconds` (default 5) signals cancellation for connection/channel creation
and confirmation. It does **not** bound the entire RabbitMQ client call, retirement
or shutdown. RabbitMQ.Client 7.2.1 raises connection abort timeouts to five seconds
and ignores caller cancellation when closing an open connection. Channel disposal
uses its RPC continuation timeout; the common publisher does not expose cancellable
disposal. Connection disposal can also dispose channel zero. The socket handler
awaits its writer and pipe completion without cancellation. Consequently no universal
wall-clock upper bound is claimed for client termination, OS or runtime scheduling.
See pinned client [connection](https://github.com/rabbitmq/rabbitmq-dotnet-client/blob/v7.2.1/projects/RabbitMQ.Client/Impl/Connection.cs),
[channel](https://github.com/rabbitmq/rabbitmq-dotnet-client/blob/v7.2.1/projects/RabbitMQ.Client/Impl/Channel.cs)
and [socket handler](https://github.com/rabbitmq/rabbitmq-dotnet-client/blob/v7.2.1/projects/RabbitMQ.Client/Impl/SocketFrameHandler.cs).

`CleanupSeconds` (default 15) monitors retirement. Validation reserves at least
`5 + 2 * PublishSeconds`: the minimum abort interval and RPC allowance for both
publication channel and channel zero. These allowances do not turn uncancellable
internals into enforceable deadlines. At an overrun the adapter reports
`cleanup-overdue`, continues awaiting the **same owned task under its gate**, and
faults the operation when cleanup finishes. It never replaces a transport while
retirement is pending, hides a disposal exception or detaches a cleanup task.
Abort, common-publisher disposal and connection disposal execute once, in that
order; every step is attempted and errors are aggregated. `Retirement` exposes
the actual task; repeated `DisposeAsync` returns the same `Disposal` task and
permanently prevents new publication. Disposal cancels an active attempt and waits
for its gate, including any retirement already in progress.

`StopSeconds` (default 30) is the host/worker graceful drain budget. Validation
requires `StopSeconds >= PublishSeconds + CleanupSeconds + SettlementSeconds + 2`.
With test settings 2/15/2 this reserves at least 21 seconds; the tests use 30.
The final two seconds reserve worker/drain scheduling margin. Polling is cancellable,
and no next claim starts after cancellation. The worker's ExecuteTask includes
publisher disposal in `finally`. Successful StopAsync requires ExecuteTask completion
and propagates execution/cleanup faults. Cancellation before completion raises
OperationCanceledException and reports `stop-incomplete`; the still-running
ExecuteTask retains cleanup ownership. A later successful stop/disposal can observe
termination. A process supervisor may terminate a forced stop; the leased intent
then recovers by expiry. A three-second stop is deliberately tested as insufficient
under the real withheld-ACK fault, never called graceful completion.

Lease validation still requires publication + settlement + two seconds to fit
strictly inside the lease. Cleanup can outlast the lease: uncertain attempts never
settle, and every other settlement still uses the original worker/token/expiry CAS.
Reclaim by another host while retirement is pending is supported; the old token
cannot settle afterward. RetrySeconds must remain positive. Recovery backoff begins
after retirement completes; it cannot overlap retirement or create a second active
publisher. Concurrent workers across hosts coordinate through existing PostgreSQL
leases, not a new transport concurrency setting. No message identity is rewritten.

Readiness remains false for starting, stopping, incomplete and failed cleanup.
Only idle/Confirmed is ready. Host shutdown failure must be observed by the caller;
method return alone in the base BackgroundService was insufficient evidence.

Permanent proofs: [lifecycle tests](../../../tests/DriverMatching.Integration/RelayLifecycleTests.cs)
and [real ACK proxy](../../../tests/DriverMatching.Integration/RelayAckProxy.cs).
The original independent three-second RED test remains unchanged in external repair
evidence. Existing channel-close, mandatory-unroutable, disabled-host and CAS tests
remain part of the regression suite. Production routing, consumers, credentials,
shared recovery APIs and legacy lineage remain external dependencies.
