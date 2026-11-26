# W14 node-loss experiment

Date: 2026-11-21. Baseline source `8d4f596`; Matching image
`b-w14-matching:w14-8d4f596` built from that tree.

## Canonical 3-node quorum campaign — `BLOCKED_BY_C_TOPOLOGY`

The canonical W14 experiment (one-node loss in an approved RabbitMQ 4.3
three-node quorum cluster) was **not executed**. No C-owned cluster,
credentials, authorization or W14 C evidence exists in this repository at the
baseline (Member C evidence stops at W11). Fabricating or booting an
unapproved look-alike cluster would not satisfy the canonical gate and could
mistake a single-host replication exercise for HA evidence.

`B_W14_REAL_3NODE: BLOCKED_BY_C_TOPOLOGY`.

Prerequisites, observation plan and exact commands are in
`cluster-topology.md` §3–4. When C provides the environment, the campaign must
record: cluster/node membership and roles, queue type and leader/followers,
confirm behavior, consumer count, disconnect/reconnect, redelivery, queue
depth, unacked count, PostgreSQL final states, Matching round/attempt final
states, and reservation identity history. One-node loss only; no partition or
fault beyond the cluster's approved assumptions.

## B-local single-node broker outage (supplementary, not quorum proof)

Executed with the bounded harness `scripts/test/w14-broker-failure.py
--mode broker-restart` against real PostgreSQL 18.6, Redis 8.10.2 and
RabbitMQ 4.3.6-management. The broker was a **single node**; the queue
`matching.intake.v1` was declared `quorum` by the production topology on that
node. This demonstrates reconnect/durability/duplicate-free replay on one
broker; it cannot demonstrate quorum tolerance, leader election or partition
behavior.

Raw record: `raw-results/run1/broker-restart.json`.

| Observation | Value |
|---|---|
| Published / routed | 400 / 400 (0.782 s) |
| Queue type / members | `quorum` / one member |
| Backlog before consumers | 400 ready, 0 unacked, 0 consumers |
| Immediately before stop | 194 ready, 4 unacked, 1 consumer, 327 delivered, 324 acked |
| Broker outage (post-stop to API-ready; requested 8 s) | 14.429 s; the `docker stop` command itself took ≈1.707 s; derived stop-issue-to-API-ready ≈16.137 s |
| Consumer reattached after restart | yes |
| Final queue | 0 ready, 0 unacked, 1 consumer |
| First zero-ready/unacked poll after reconnect | 0.737 s (first sample already zero; upper-bound observation, not a controlled drain duration) |
| Durable inputs / rounds / receipts | 400 / 400 / 400 |
| Duplicate business effects | 0 |
| Invariant violations | none |

`redeliver_get` across the restart is **NOT_MEASURED**: RabbitMQ resets
per-node/message statistics across a broker restart and the management values
observed after reconnect (deliver/ack/redeliver = 0) were reset/lagged, so the
post-minus-pre delta is not a valid redelivery count. The raw
`redeliverGetDelta: 0` field is reset-invalid and must not be read as a measured
no-redelivery result. The deterministic redelivery positive control is in
`reservation-identity-audit.md`: a real consumer restart before ACK yields
`Redelivered=true`, and the replayed message is ACKed only after the durable
receipt check.

## Measurement-boundary errata (post-review F-02)

- The 14.429 s `outageWallSeconds` is measured from container-stopped to
  management-API-ready and excludes the ≈1.707 s stop command.
- The 0.737 s value in `drain.samples` is the first poll and already shows zero
  ready/unacked; it is an observation upper bound, not a measured drain
  interval.
- `timeline.publishStarted` is record-build time, not the experiment publish
  start; use `startedAtUtc` for the run start. `timeline.brokerStopIssued` and
  `timeline.brokerRestarted` are durations, not timestamps.
- The raw JSON is preserved unchanged; a future experiment needing corrected
  timing should version its output schema. See
  `../w14-w16-review-correction/broker-restart-measurement-errata.md`.

The 4 unacked deliveries at stop are expected to be redelivered by the broker
after restart; their durable replay is proven by the exact counts and the
deterministic test, not by the reset counter.

## What this does and does not establish

- Establishes: the production consumer reconnects with its bounded retry loop,
  the durable quorum-typed queue retains the backlog across a broker process
  restart, the intake transaction precedes ACK, replay does not duplicate
  Matching identity, and the final durable set matches the published set.
- Does not establish: three-node quorum availability, one-node-loss tolerance,
  leader re-election, network-partition behavior, C's Payment/Notification
  consumer topology, or full system HA. PostgreSQL and Redis remain explicit
  failure domains.

Status matrix:

```text
B_LOCAL_SINGLE_NODE_BROKER_RESTART: PASS (supplementary)
CANONICAL_3NODE_ONE_NODE_LOSS: BLOCKED_BY_C_TOPOLOGY
REAL_HA_GATE: BLOCKED
```
