# RabbitMQ v1 topology skeleton

`backend/src/BuildingBlocks/Messaging/RabbitTopologyV1.cs` is the declaration source.
Call `DeclareAsync` before starting consumers. CI invokes this against a real
broker. Payment commands use durable quorum queues, notification signals durable
classic queues. Each has `.retry` (5s TTL back to main) and `.dead` destinations.
Rejected main deliveries go to `.dead`. Consumers must bound attempts before
publishing to `.retry`; the W2 skeleton does not implement the later consumer
retry/ACK/publisher-confirm flow. A local single node is not HA evidence.

## Failure handling and safe redrive

RetryPolicy is the single source for maximum attempts (3), delay (5 seconds) and
prefetch (4). Transient failures retry twice then park in .dead. Unsupported
schema and auth/config failures park immediately. Domain conflicts go to .rejected;
unknown side effects go to .reconcile for their business owner, never blind retry.
Duplicate may ACK only after a durable dedup check. FailureRouter confirms transfer
before the caller ACKs; an uncertain transfer must leave the original unacked and
close its channel. Duplicate transfers are possible; W9 consumer dedup is still
required. No immediate requeue loop is implemented.

Inspect one parked message's identity/type/schema/attempt/class/timestamps and
correlation. Fix its cause, get owning-boundary approval, then redrive that exact
messageId and business key. Never replay everything or silently create new IDs.
Original event payloads must obey the no-secret contract; failure headers exclude
exception text and arbitrary headers. FCM failure is delivery retry, not Trip retry.

## W8 runtime lifecycle

`ConfirmedPublisher.CreateAsync` owns a confirm-tracking channel, serializes its
publishes, sets persistent/mandatory properties and propagates W3C headers. The
result is Confirmed, Nacked, Unroutable or Unknown. UNKNOWN is never evidence of
non-delivery: callers retain the original identity and reconcile/retry safely.

`ManualAckConsumer.RunAsync<T>` owns a manual-ACK channel. The awaited handler
must commit its local transaction before returning. Cancellation or uncertain
failure transfer faults/stops the run and disposes the channel without ACK, so
unacked work becomes redeliverable. Consumer cancellation is observable to the
host. Configure `RideHailing.Messaging` in the host's OTel sources to export spans.

Payment's hosted worker demonstrates AuthorizePayment -> PostgreSQL operation +
event -> ACK. It starts in Compose with broker settings and retries connection
setup at most three times with delay before host failure. Broker recovery is not
silently layered on business retries. Publisher confirm and consumer ACK protect
different boundaries. General consumer dedup/Outbox relay remains W9+ work.

A/B walkthrough: publish confirmed but consumer not committed; process killed
before commit; commit completed but ACK lost; transfer to DLQ confirmed but original
ACK lost. For each, preserve messageId/operationKey and identify who owns recovery.
Notification payloads remain resource hints for client refetch, never business truth.
## Critical dead-letter retention and existing volumes

Payment main/retry quorum queues use `x-dead-letter-strategy=at-least-once` and
`x-overflow=reject-publish`. A TTL expiry retains the original message until its
target accepts it, including when the target queue is temporarily missing.
Publisher confirmation into `.retry` alone does not prove this later transfer.
The integration test removes the target beyond TTL, restores it, and checks the
same payload/identity/attempt arrives. Notification classic queues retain their
weaker signal-delivery semantics and must not carry critical payment commands.
See [RabbitMQ's dead-letter guarantees](https://www.rabbitmq.com/docs/quorum-queues#dead-lettering).

These declaration arguments differ from the earlier W2/W7 dev topology. An
existing queue with different arguments fails declaration explicitly; do not
silently downgrade or delete a queue containing work. For a disposable empty dev
project recreate only its broker volume. For retained environments stop producers,
drain/inspect existing work and coordinate a queue migration with its owner before
starting this declaration version. CI always uses fresh disposable volumes.
