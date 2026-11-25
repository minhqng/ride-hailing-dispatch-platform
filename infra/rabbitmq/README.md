# RabbitMQ v1 topology skeleton

`backend/src/BuildingBlocks/Messaging/RabbitTopologyV1.cs` is the declaration source.
`FailureRouter.CreateAsync(connection, policy, cancellationToken)` declares the
topology using the same effective policy used for failure decisions. Startup
fails before routing if the declared TTL is incompatible. Standalone topology
bootstrap can call `DeclareAsync(channel, policy, cancellationToken)`; the original
`DeclareAsync(channel, cancellationToken)` overload uses defaults. CI invokes this against a real
broker. Payment commands use durable quorum queues, notification signals durable
classic queues. Each has `.retry` (configured TTL back to main; default 5s) and `.dead` destinations.
Rejected main deliveries go to `.dead`. Consumers must bound attempts before
publishing to `.retry`; the W2 skeleton does not implement the later consumer
retry/ACK/publisher-confirm flow. A local single node is not HA evidence.

## Failure handling and safe redrive

RetryPolicy is the single source for maximum attempts (3), delay (5 seconds) and
prefetch (4). With defaults, transient failures retry twice then park in .dead. Unsupported
schema and auth/config failures park immediately. Domain conflicts go to .rejected;
unknown side effects go to .reconcile for their business owner, never blind retry.
Duplicate may ACK only after a durable dedup check. FailureRouter confirms transfer
before the caller ACKs; an uncertain transfer must leave the original unacked and
close its channel. Duplicate transfers are possible; W9 consumer dedup is still
required. No immediate requeue loop is implemented.

Payment and Notification currently have no RabbitMQ consumer or configured
RetryPolicy wiring. This factory is the messaging integration boundary, exercised
against a real broker; it does not establish a running production consumer.
When consumers are added, resolve the policy once and pass that instance to this
factory; apply its prefetch when configuring the consumer channel.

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

## Changing retry delay on retained queues

RabbitMQ rejects a changed `x-message-ttl` with `PRECONDITION_FAILED` (406) even
when the queue is empty. Draining alone does not make a same-name redeclaration
compatible. The application fails closed and never deletes queues automatically;
messages already in `.retry` keep their original TTL and dead-letter destination.
Do not repeatedly restart with a changed delay expecting RabbitMQ to update it.

For a planned maintenance migration, the queue owner must:

1. Keep the old delay configured. Stop every publisher/failure router that can
   write to the affected retry queues and prevent automatic restarts. Pause
   consumers that could generate additional retries, resolving their unacked
   deliveries without losing original messages.
2. Keep main queues and their dead-letter routing available while old retry
   messages expire. Inspect both ready and unacknowledged counts, including
   retained quorum dead letters waiting for confirmation. Resolve blocked
   dead-letter transfers and account for each message before declaring a retry
   queue drained. Main, dead, rejected and reconcile queues retain their work.
3. Only after the owner confirms no writers, no in-flight transfers and no
   remaining messages, replace the empty retry queues under explicit operational
   change control, then declare the new delay before resuming producers/consumers.
   This is a broker administration step, not an application startup action.
   Never delete a retry queue while work may remain or a writer may reconnect.
4. Verify the actual queue arguments, durable flags, dead-letter routing, and
   one controlled retry to main and budget exhaustion to `.dead` before resuming.

If quiescence and complete drain cannot be proved, leave the old queues and delay
in place. A separately reviewed versioned topology migration must route new work
to new names while keeping old retry queues and their original main destinations
available until every old message is accounted for. Changing queue names in this
version without coordinating FailureRouter and consumers is not a safe migration.
Rollback before any resumed traffic can redeclare the original empty retry queues
with the original delay. After traffic resumes, rollback requires the same
quiescence/drain procedure; reverting application configuration alone fails 406.

## W14 disposable 3-node quorum profile

`compose.rabbit-ha.yaml` is a separate, disposable RabbitMQ-only profile. It is
not an overlay on the normal single-broker project and does not change
`compose.yaml`. Nodes use distinct volumes, loopback-only ports, an explicit
Erlang cookie and a deterministic first-boot join entrypoint
(`infra/rabbitmq/ha/join-cluster.sh`). `scripts/test/rabbit-ha-probe.py`
orchestrates one-node loss, publisher-confirm/reconnect, consumer reconnection,
consumer outage/backlog drain and node restoration through the production
publisher/manual-ACK building blocks. The probe's file dedup marker is test-only.

The resulting evidence is broker-profile evidence. PostgreSQL, Redis, the full
service graph and FCM remain explicit failure domains and must not be described
as highly available from this profile.
