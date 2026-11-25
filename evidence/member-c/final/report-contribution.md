# Member C report contribution and defense notes

This chapter describes the Member C trust and reliability boundary. It is tied to
the release commit and executable evidence in this directory; claims about a
provider, Firebase device or whole-system availability require separate proof.

## Release evidence anchor

- Branch `codex/member-c-w16`, base `f32aa6b`, release code commit `d434e86`.
- Clean-clone verification in `release-verification.md` / `release-manifest.json`:
  Payment 114/114, Notification 36/36, Trip trust 144/144, Messaging 74/74,
  Observability 8/8, Security 29/29 and a three-round rehearsal (12/12 test
  executions, 9/9 TRX).
- RabbitMQ 3-node run `local-w14-runtime-20261125-r10`: PASS, 13/13 assertions.
- PIN privacy, W14 privacy and secret scans are clean in `release-tests/`.

## Payment and idempotency

Trip owns the durable intent to authorize, capture or void. Payment owns the
operation ledger, provider simulator result and payment event. The caller reuses
one `operationKey` for a logical effect; a broker `messageId` identifies a
particular integration message. A repeated key with changed immutable trip,
operation, amount, currency or authorization reference is a conflict. A lost
response after the simulator effect is an unknown outcome: reconciliation reads
the existing result under the same key. Timeout must never be treated as proof
that no charge occurred. The simulator persists its effect locally; it does not
prove behavior of an external payment provider.

Capture failure after physical completion leaves Trip `COMPLETED`. Payment may
remain `CAPTURE_PENDING` or require review; the receipt must describe that
status without rolling back the ride. Human resolution of a review state is a
separate workflow. The release evidence is
`release-tests/payment-clean.txt` (114/114), with the commit-before-ACK,
same-key timeout and Saga-compensation cases re-run three times in
`release-tests/` (`r1`-`r3`).

## RabbitMQ and Outbox reliability

Publisher confirm answers whether the broker accepted a publication. Consumer
ACK answers whether the broker may remove a delivery after processing. They
protect distinct boundaries. Business state and outgoing intent are committed
in one service-local transaction; the Outbox relay then publishes the stable
message and marks it sent only after confirm. A lost confirm can cause the same
message to be published again.

The consumer commits its local effect and processed-message receipt before ACK.
If it dies between commit and ACK, RabbitMQ redelivers. The receipt turns the
redelivery into a no-op business effect and the consumer can ACK it. The
project promises at-least-once transport with idempotent logical handling,
never exactly-once transport or global ordering.

```text
producer transaction: business state + Outbox row
relay: claim row -> publish -> broker confirm -> mark sent
consumer: receive -> local effect + dedup receipt commit -> ACK
crash before ACK: redelivery -> receipt found -> no second effect -> ACK
```

Transient transport failures receive bounded retry. A malformed or unsupported
message follows the poison/DLQ path. A retry of a payment side effect retains
its business operation key; transport redrive does not create a new effect.

The Payment worker uses a bounded episodic reconnect budget: three consecutive
failures, now spaced 10 seconds apart. The release-candidate run exposed a 6 s
RabbitMQ app restart consuming three 5 s-spaced attempts; commit `d434e86`
spaced them to 10 s, so a short restart recovers while a sustained outage still
faults observably after two warnings and one critical log.

The W14 3-node run killed the quorum leader, confirmed 753 publishes (745
cumulative after the first loss, plus 5 additional post-loss publishes with 1
unknown outcome), reconnected the publisher and consumer, drained a 100-message
backlog with zero duplicates, restored the node in 8.562 s and finished with an
empty quorum queue. This supports only the recorded broker-node failure, not
whole-system HA.

## Notification and mobile trust

Notification owns registration, delivery inbox and job state, not Trip, Driver
or Payment authority. It may send a small signal containing event type,
resource type, resource ID and notification ID. The app then fetches the
canonical resource. FCM may delay, duplicate or lose a signal; a resume or
manual refresh still reaches business truth. A failed send cannot roll back an
authoritative transaction. Device token and account identity are distinct;
logout and token rotation must not deliver a previous account's signal.

The clear pickup PIN must not enter FCM data, generic logs, trace attributes,
analytics fixtures or error bodies. Challenge identity, verifier, expiry,
attempt limit and current-assignment binding belong to Trip authority. Member C
reviews secrecy and abuse boundaries, while A owns the challenge transition
and D owns device entry behavior. Mainline at the start of this work still
marked the full PickupChallenge/StartTrip guard as W12 work; a security scan
alone cannot prove RHI-029/RHI-030 until that authority path exists.

## Observability and fault tooling

The trace ID explains an execution, correlation ID links a flow, message ID
identifies an integration message, and operation key identifies a Payment
effect. None substitutes for persisted Saga, Outbox, inbox or payment state.
Useful dashboard panels show queue depth, redelivery/retry/DLQ, consumer
latency and payment/notification outcomes without PIN, token or trip-specific
high-cardinality tags. Faultpoints are explicitly injected one-shot
Testing/Demo barriers; the production profile has no arm endpoint.

The retained Jaeger traces and Prometheus/Grafana results were captured at the
W12 commit (`a143992`). No Payment/Notification span or resource code changed
after that commit; the W14 messaging metric-tag changes are covered by unit
tests. They are cited as W12 release-candidate traces, not as fresh traces from
`d434e86`.

## Limits of the release claim

- Payment uses a deterministic local simulator, not a live provider.
- Delivery is at least once, with no global message ordering.
- FCM is a signal path and has no durable business delivery guarantee.
- A RabbitMQ quorum-node experiment supports only the failure conditions it
  records. PostgreSQL and Redis remain independent failure domains.
- Live Firebase device proof, peer approvals and any missing Trip PIN authority
  must be recorded as open gates until their evidence exists.

## Oral defense prompts

1. Explain publisher confirm and consumer ACK on the two timelines above.
2. Identify the commit-before-ACK crash window and the stable dedup identity.
3. Explain why a lost payment response requires reconciliation with the same
   `operationKey`.
4. Explain why a republished Outbox row may be safe while a new payment key is
   unsafe.
5. Show which service owns Trip state, payment state, notification delivery and
   PickupChallenge.
6. Explain why a trace or FCM callback is not workflow recovery state.
7. State the exact broker node failure tested and the PostgreSQL/Redis limits.

The final demo uses release-commit artifacts in the manifest. Do not substitute
an earlier CI run or a scripted success message for the final invariant state.
