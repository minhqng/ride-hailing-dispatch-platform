# W14 broker topology and 3-node prerequisites

Date: 2026-11-21. Baseline: `8d4f596` (PR #101 reviewed head, unmerged).
This document records what exists in the repository, what Member C must provide
for the canonical quorum campaign, and the exact reproducible commands. It does
not claim a 3-node run.

## 1. Current canonical repository topology

The repository ships **one** RabbitMQ service (`compose.yaml`):

| Item | Value |
|---|---|
| Image | `rabbitmq:4.3.6-management` |
| Virtual host | `/` |
| Local dev TLS | none (plaintext on loopback; `Messaging__Tls=false`) |
| Production rule | `RabbitBrokerSettings` rejects non-TLS outside Development |
| Published ports | `127.0.0.1:5672` (AMQP), `127.0.0.1:15672` (management) |
| Credentials | `RABBITMQ_USER` / `RABBITMQ_PASSWORD` from untracked `.env` |
| Nodes | 1 (no cluster, no quorum fault domain) |

Queue declarations are code-owned in
`backend/src/BuildingBlocks/Messaging/RabbitTopologyV1.cs`:

| Queue | Critical | Type |
|---|---|---|
| `payment.commands.v1` | yes | quorum |
| `trip.driver.events.v1` | yes | quorum |
| `trip.matching.events.v1` | yes | quorum |
| `matching.commands.v1` | yes | quorum |
| `matching.intake.v1` | yes | quorum |
| `matching.cancellation.v1` | yes | quorum |
| `trip.payment.events.v1` | yes | quorum |
| `notification.events.v1` | no | classic |
| `notification.commands.v1` | no | classic |

Every queue also declares `.retry` (TTL 5,000 ms back to the main queue),
`.dead`, `.reconcile` and `.rejected` destinations. Critical queues use
`x-dead-letter-strategy=at-least-once` and `x-overflow=reject-publish`. Queue
arguments are immutable after declaration; changing a retry delay requires an
owner-coordinated queue migration.

## 2. Publisher and consumer boundaries (Driver/Matching)

- Publisher: `ConfirmedPublisher` uses a confirm-tracking channel, persistent
  messages, `mandatory=true`, and returns `Confirmed | Nacked | Unroutable |
  Unknown`. Outbox state is marked only after a confirmed publish.
- Consumer: `ManualAckConsumer` uses manual ACK, prefetch 4
  (`RetryPolicy.Default`), ACKs only after the handler's durable transaction,
  and closes the channel rather than ACKing when ACK/observer work fails after
  commit. A redelivery therefore retains the original message identity.
- Reconnection: `AutomaticRecoveryEnabled=false` on purpose. Each worker owns a
  bounded reconnect loop (5 s doubling to 60 s), re-declares topology, and
  re-subscribes. `MatchingIntakeWorker` marks health disconnected and retries.
- Failure routing: transient failures go to `.retry` with an attempt counter;
  permanent schema/auth go to `.dead`; domain conflicts to `.rejected`;
  unknown side effects to `.reconcile` for the business owner. No blind retry.
- Durable Matching state: `matching_inputs`, `matching_receipts`,
  `matching_rounds`, `matching_attempts`, `matching_outbox` exist before ACK.
- Durable Driver authority: PostgreSQL `drivers`, `driver_reservation_history`,
  `driver_reservation_decisions`, `driver_outbox`. Redis is derived only.

## 3. What the canonical 3-node campaign requires from C

`B_W14_REAL_3NODE: BLOCKED_BY_C_TOPOLOGY` until all of the following are
provided and authorized:

1. An isolated, approved RabbitMQ 4.3 **three-node** cluster (C-W14-01), never
   production or a shared developer broker.
2. Cluster membership, node names and roles (`/api/nodes`), queue type
   (`quorum`), leader/followers (`/api/queues/...`), and the approved fault plan
   (which node may be stopped/partitioned and for how long).
3. Management API endpoints and a least-privilege read credential for B's
   observer, plus the AMQP endpoint(s), vhost, TLS profile and service
   credentials used by Driver/Matching consumers.
4. An approved time window and explicit authorization to stop **one** node.
5. Access to the PostgreSQL databases for final-state audits, and an isolated
   environment in which B can run the bounded workload.
6. C's own C-W14-02..07 artifacts, or agreement that B's observations may be
   attached to C's campaign. B does not claim C's tasks.

No C cluster, credentials, or W14 C evidence exists in the repository at this
baseline (C evidence stops at W11). B therefore did not execute the 3-node
campaign and does not claim quorum tolerance.

## 4. Reproducible commands

All commands run from the W14 worktree. They must target only the approved
isolated cluster.

### 4.1 Read-only cluster snapshot (when C provides endpoints)

```bash
RABBIT_USER='<observer>' RABBIT_PASSWORD='<secret>' \
MATCHING_IMAGE='b-w14-matching:w14-8d4f596' RUN_ID='c-campaign' \
python scripts/test/w14-broker-failure.py --mode cluster-info \
  --rabbit-api http://node1:15672,http://node2:15672,http://node3:15672
```

This records node membership, `partitions`, queue type, leader, members and
consumer count into `evidence/member-b/w14-ha-mobile/raw-results/<run>/cluster-info.json`.

### 4.2 Node-loss fault window (only after C authorization)

1. Start the real Driver/Matching/Trip consumers against the cluster using the
   integration overlay with `Messaging__Host` pointing at the approved endpoint.
2. Publish the bounded ordinary workload (the W14 harness publisher format).
3. Record baseline queue stats, `/api/nodes`, consumers, unacked and redelivery.
4. Stop exactly the approved node container, wait the approved duration
   (start with one-node loss, no partition, no safe-assumption violation).
5. Record publisher-confirm outcomes, consumer disconnect/reconnect, queue
   leader change and redelivery counts.
6. Restore the node and observe re-election, consumer reattachment and drain.
7. Run the durable audit (section 4.3) against the real PostgreSQL state.

### 4.3 Durable audit (no broker-only claim)

```sql
-- Matching owns rounds/attempts; one input implies one round and one receipt.
-- matching_rounds/attempts use snake_case; inputs/receipts use quoted CLR names.
SELECT count(*) FROM matching_inputs;
SELECT count(*) FROM matching_rounds;
SELECT count(*) FROM matching_receipts;
SELECT count(*) FROM (SELECT "TripId", "MatchingRound" FROM matching_inputs
  GROUP BY 1,2 HAVING count(*) > 1) d;
SELECT count(*) FROM (SELECT "MessageId" FROM matching_receipts
  GROUP BY 1 HAVING count(*) > 1) d;
SELECT count(*) FROM matching_attempts a LEFT JOIN matching_rounds r
  ON r.trip_id=a.trip_id AND r.matching_round=a.matching_round
  WHERE r.trip_id IS NULL;
-- Driver authority (single active reservation per Driver).
SELECT count(*) FROM (SELECT driver_id FROM drivers
  WHERE status='RESERVED' GROUP BY 1 HAVING count(*) > 1) d;
SELECT count(*) FROM (SELECT reservation_id FROM driver_reservation_history
  WHERE released_at IS NULL AND completed_at IS NULL
  GROUP BY 1 HAVING count(*) > 1) d;
-- No duplicate Trip assignment is Trip-owned: inspect trips for one
-- current driver/reservation per trip in the Trip database.
```

Pass criteria: inputs = rounds = receipts; no duplicate logical input; no
attempt without round; no duplicate active Driver reservation; no ACK-visible
message missing from its owning durable store; no new `ReservationId` for the
same Trip/round/attempt.

## 5. B-local evidence boundary

The only real RabbitMQ failure executed in this checkpoint is a **single-node
container stop/restart** (`node-loss-experiment.md`,
`reconnect-redelivery.md`). It demonstrates reconnect, persistence and
duplicate-free redelivery handling on this broker; it is **not** node loss in a
quorum cluster and cannot establish quorum tolerance, leader election or
partition behavior.
