# C W9 consumer contract and evidence

Base: A-W8 `3d6bc8f` (which includes C-W8). Keep PR stacked on A-W8 until its dependencies merge.

Payment owns `processed_messages`, keyed by consumer + messageId. The request fingerprint excludes
trace/correlation metadata and includes business envelope identity and typed payload. The receipt,
operation and result event commit in the same Payment transaction. Changed content conflicts; a
transport duplicate never spends the provider attempt budget. OperationKey idempotency remains
independent of transport identity. The transactional provider is the documented simulator.

`Consumer.AfterBusinessCommitBeforeAck` is an explicitly injected one-shot test barrier. Production
cannot enable it; there is no remote fault endpoint. Cancellation/timeouts bound blocked handlers.
A post-commit fault closes the consumer channel without transferring a committed message to retry.

Reproduce in the official SDK 10.0 container with Docker socket and real PostgreSQL/RabbitMQ:
`dotnet test backend/tests/Payment.Tests --filter FullyQualifiedName~PaymentInboxTests`
`dotnet test backend/src/BuildingBlocks/Messaging.Tests`

Proofs: concurrent duplicate, changed-content conflict, receipt-insert rollback, commit-before-ACK
transport failure/restart and same-id duplicate publication. Shared counters: consumer_duplicate_total,
consumer_redelivery_total, consumer_process_fail_total, consumer_ack_total. No business identifiers in tags.

## External exit dependencies
A/B Outbox relays do not exist on the available remote branches (A W8, B W7). C-W09-07/08 review and
C-W09-10 human peer rerun cannot be claimed complete. Existing Rider invalidation tests prove signal
refetch semantics; actual Notification delivery integration is implemented in C W11. Never mark the
whole week accepted solely because C's local tests pass. No canonical requirements were changed.
