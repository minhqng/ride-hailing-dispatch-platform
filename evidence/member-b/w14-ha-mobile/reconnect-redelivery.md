# W14 reconnect and redelivery evidence

Date: 2026-11-21. Baseline `8d4f596`.

## Reconnect design (Driver/Matching)

- `RabbitBrokerSettings.CreateFactory` sets `AutomaticRecoveryEnabled=false`.
  Reconnection is explicit and owned by each worker, not hidden in the client.
- `MatchingIntakeWorker` (production ordinary intake) loops on connection
  failure: it re-creates the connection, re-declares the topology through the
  same `RabbitTopologyV1` contract, resolves the intake handler from a fresh DI
  scope, and retries with a 5 s delay doubling to 60 s. Health is marked
  disconnected while unavailable.
- `ManualAckConsumer` uses `autoAck=false`, prefetch 4, and ACKs only after the
  handler's durable transaction. An ACK/observer failure after commit closes
  the channel instead of lying with an ACK; the broker may redeliver and the
  owning service must converge by durable receipt/idempotency.
- `ConfirmedPublisher` uses a confirm-tracking channel with
  `mandatory=true` and maps outcomes to `Confirmed`, `Nacked`, `Unroutable`
  or `Unknown`. Outbox rows advance only on confirmed publication.
- No Redis or broker state is treated as business authority during recovery.

## A. Real single-node broker restart (system level)

Raw: `raw-results/run1/broker-restart.json`; method and limits:
`node-loss-experiment.md`.

Result: 400 durable inputs were published to `matching.intake.v1` (declared
`quorum` on a single node). With a consumer attached and 4 deliveries unacked,
the broker container was stopped for 8 s requested (14.429 s from
container-stopped to API-ready, plus ≈1.707 s for the stop command; derived
stop-issue-to-ready ≈16.137 s), then restarted. The production consumer reattached, and
the durable set converged to 400 inputs / 400 rounds / 400 receipts with zero
duplicate effects and no invariant violations; final ready/unacked were zero.

Limitations: single broker, not quorum node loss. RabbitMQ resets/lags
message statistics across restart, so `redeliver_get` for this scenario is
NOT_MEASURED; the queue's unacked deliveries at stop are the candidates that the
broker must redeliver, and their correct replay is demonstrated by the
deterministic tests below and the exact final counts.

## B. Deterministic transport redelivery (Matching intake)

Test: `backend/tests/DriverMatching.Integration/MatchingBrokerRedeliveryTests.cs`
(real PostgreSQL 18.6 + real RabbitMQ 4.3.6).

Scenario:

1. Publish one `RideRequested` to the real commands exchange.
2. The production `MatchingOrdinaryIntakeHandler` commits the receipt/input/
   round transaction.
3. The test transport is closed **before ACK**, so the delivery remains
   unacknowledged.
4. The real broker redelivers the same message; the raw consumer observes
   `Redelivered=true`.
5. The production handler replays; the receipt check makes the duplicate ACK
   eligible without a second round.

Assertions after replay: exactly one input, one round, one receipt with the
original `MessageId`, zero attempts/reservations minted and zero outbox rows.
Round remains `PROCESSING`; no new identity exists. Result: **1/1 passed**.

Command:

```bash
TESTCONTAINERS_RYUK_DISABLED=true dotnet test \
  backend/tests/DriverMatching.Integration/DriverMatching.Integration.csproj \
  -c Release --filter "FullyQualifiedName~MatchingBrokerRedeliveryTests"
```

## C. Reservation identity replay through the full production path

Test:
`OrdinaryMatchingProductionTests.Replayed_ride_requested_after_reservation_keeps_one_round_attempt_and_reservation`
(real PostgreSQL, Redis, RabbitMQ; in-process Trip/Driver/Matching Kestrel
hosts with the production DI graphs).

Scenario: a Rider creates a ride; Trip publishes `RideRequested`; Matching
admits and reserves a real Driver; the test captures the **exact committed
outbox body and message id** from a monitoring binding, then republishes the
same identity after `DRIVER_RESERVED`. The broker exposes
`matching.intake.v1` as `quorum`; delivery counters confirm the duplicate was
consumed.

Result: the duplicate delivery is treated as a replay; the trip remains
`DRIVER_RESERVED`, Matching still has exactly one round and one attempt, the
winning reservation and attempt reservation remain the original
`ReservationId`, and the Driver row still points to the same reservation/trip.
Result: **1/1 passed**.

## D. Counter and observability limits

- ACK-before-commit is excluded by construction (`handler` returns only after
  commit; ACK follows) and by durable-count equality after drains; the harness
  does not packet-inspect AMQP frames.
- `deliver_get`/`ack`/`redeliver_get` are broker-node counters; across a broker
  restart they reset. Cross-restart redelivery counts are therefore reported as
  NOT_MEASURED rather than reconstructed from logs.
- Internal Matching ACK/delivery is not C's Payment/Notification topology.
- No exactly-once claim is made; the guarantee is at-least-once delivery plus
  durable idempotency/identity convergence.
