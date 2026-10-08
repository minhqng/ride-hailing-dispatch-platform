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
