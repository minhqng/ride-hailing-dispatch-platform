# Member C oral defense drill

Use the release evidence manifest and live commands for every demonstration. This
sheet is an answer key, not a substitute for a peer or examiner rehearsal.

| # | Question | Answer to demonstrate |
|---|---|---|
| 1–2 | Publisher confirm vs consumer ACK; why independent? | Confirm says the broker accepted a publish. ACK says a consumer finished a delivery and the broker may remove it. One does not prove the other. |
| 3–5 | At least once, commit before ACK, ACK before commit? | A lost ACK triggers redelivery. Commit plus dedup receipt before ACK makes that replay harmless. ACK before commit can lose work permanently after a crash. |
| 6–8 | `messageId` vs `operationKey`? | `messageId` identifies an integration message for transport dedup. `operationKey` identifies one Payment business effect across retries and reconciliation. Republished messages may retain one message ID; separate messages may request the same payment operation. |
| 9–12 | Lost confirm and Outbox transaction? | A lost confirm leaves the publisher unsure, so the Outbox may republish the stable message. State and Outbox intent commit atomically in the local DB. Publishing only after commit can lose the event if the process dies between those steps. |
| 13–15 | Payment timeout and `TIMEOUT_AFTER_EFFECT`? | Timeout is unknown, not failed. Keep the original operation key; query/reconcile the stored operation and provider result. A new key risks a second charge. |
| 16 | Capture failure after Trip completion? | Physical completion stays `COMPLETED`; the receipt displays pending/review payment status. Payment resolution is separate from ride completion. |
| 17–21 | Poison message, bounded retry, DLQ and redrive? | Poison means a delivery cannot be handled under the current contract. Retry only transient failures with a bound so one item cannot starve healthy traffic. Keep bounded error class, message identity, routing and attempt metadata in DLQ; redact secrets. Redrive only after the cause is fixed and idempotency is intact. |
| 22–24 | FCM and process recovery? | FCM is a hint to fetch canonical Trip/Payment state. It may be lost or duplicated. Resume/manual refresh and backend persisted state provide recovery; `onMessageReceived` is not workflow authority. |
| 25–26 | Trace context vs business identity? | Trace context links producer/consumer spans via message headers. It is diagnostic and may be sampled or absent. Persisted Saga, inbox, Outbox, message ID and operation key remain the correctness identities. |
| 27–28 | Quorum validation boundary? | The recorded three-node RabbitMQ 4.3 test can prove a specific quorum queue and node-loss/reconnect sequence, including confirms and drain if those assertions pass. It does not prove PostgreSQL, Redis, services, FCM, Android or whole-system HA. |
| 29–30 | PIN secrecy and Rescue? | Clear PIN stays out of logs, traces, baggage, FCM, analytics and generic errors. Trip must bind a protected challenge verifier to the current assignment with expiry and bounded attempts. Rescue must revoke the old challenge and reject the stale Driver; those end-to-end claims require A's Trip authority path. |

## Demo order

1. Show source commit, clean working tree, container/service health and evidence checksums.
2. Run normal publish/consume; show broker confirm and consumer ACK independently.
3. Arm the one-shot crash before ACK; show durable local effect, redelivery and one logical effect.
4. Run Payment timeout/reconciliation under the same operation key; show final ledger and Trip state.
5. Force FCM failure; fetch the canonical resource by API and show correct state.
6. Show one real trace, one metric and the privacy scan output; state every open gate.
