# C W10 Payment outbox and integration boundary

Payment's consumer executes Authorize/Capture/Void with stable operationKey and service-local inbox.
State, inbox receipt and staged result commit atomically. The shared OutboxDispatch rule permits sent
only after publisher confirm. PostgreSQL SKIP LOCKED serializes concurrent relays per event; publishing
is bounded to ten seconds. Unknown/nack/unroutable keeps the row pending with delayed retry. A crash
after confirm before sent causes same-id publication. Trace context/correlation/causation are persisted.
The Payment message worker supervises both consumer and relay; restart resumes durable staged rows.

Apply payment-schema.sql using the Payment owner for production upgrades; Development/Testing
initializes it automatically. Messaging:Enabled enables consumer and relay together. There is no
in-memory publication fallback. The provider remains the deterministic local simulator, not a live PSP.

Reproduce PaymentInboxTests, PaymentOutboxTests, PaymentConcurrencyTests and PaymentEventAtomicityTests
with the official SDK container, PostgreSQL and RabbitMQ. Tests cover pending retry budget,
rollback, confirms, crash-window replay, concurrent relay exclusion and real broker envelopes.

## Unavailable external acceptance dependencies
A remote is at W8 with Payment PendingWorkflow receipts, not persisted PAYMENT_AUTH_PENDING Saga;
B remote is at W7. Therefore C-W10-05/06/09/10/11/12 cannot be represented as full A/B/C production
integration proof. No fake READY_TO_START, direct foreign DB writes or simulated driver release was
added. Receipt wire types exist; authenticated end-user receipt ownership must come from A's Trip API.
A/B human review, actual Saga/Outbox integration, traces and restart rehearsal remain external gates.
