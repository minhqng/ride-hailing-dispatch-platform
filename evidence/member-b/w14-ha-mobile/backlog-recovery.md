# W14 backlog recovery interpretation (B-W14-03)

Date: 2026-11-21. Source `8d4f596`; Matching image `b-w14-matching:w14-8d4f596`.

## Scenarios are distinct

| Scenario | What changes | What it can prove | W14 evidence |
|---|---|---|---|
| Consumer absence | Consumers detached; broker healthy; publishing continues | Durable intake backlog and drain; not broker failure | new run below + W13 E04 |
| Broker process restart (single node) | Broker unavailable, then restored; consumers reconnect | Durability/reconnect/replay on one broker; not quorum | `raw-results/run1/broker-restart.json` |
| Quorum node loss | One of three cluster nodes lost; leader/followers | Quorum tolerance under C's approved assumptions | **NOT_RUN** — `BLOCKED_BY_C_TOPOLOGY` |
| Queue drain | Actual ready/unacked reaching zero | Throughput/recovery observation | both measured runs |

## New consumer-absence run (same corrected accounting model)

Raw: `raw-results/run1/consumer-absence.json`. Method: production Matching
ordinary intake image, real PostgreSQL 18.6, Redis 8.10.2, RabbitMQ 4.3.6
(`matching.intake.v1` declared `quorum` on one node). Offered arrival 50/s for
20 s (1,000 routed); the consumer was absent for the first ~10 s and took its
own container startup time to attach.

| Observation | Value |
|---|---|
| Published / routed | 1,000 / 1,000 |
| Count-derived backlog at attach | 820 (`routed_so_far` 1,000 − attached-consumed 180) |
| Management snapshot at attach | 591 messages (587 ready + 4 unacked), lagging |
| Drain (attach → ready=0, unacked=0, inputs=1,000) | 15.183 s |
| Completed during drain / arrivals during drain | 820 / 0 |
| Derived μ (over this window) | 54.006 msg/s |
| Final durable inputs / rounds / receipts | 1,000 / 1,000 / 1,000 |
| Duplicate business effects | 0 |
| Measured `redeliver_get` (same broker lifetime) | 0 |
| Final queue | 0 ready, 0 unacked |
| Invariant violations | none |

Retrospective identity: B/μ = 820/54.006 = 15.183 s = observed T because
completed−arrivals = B and no arrivals occurred during this drain (publishing
had already finished before the consumer attached). This is **arithmetic
accounting consistency, not an independent recovery prediction**.

The raw JSON also contains a fixed-λ (`50/s`) counterfactual showing
B/(μ−50) ≈ 205 s. That number is **not** a valid estimate for this run: arrivals
had ceased before the drain window, and applying a continuing 50/s stream is
exactly the error corrected in W13 R5. It is retained only as a labeled
counterfactual and must not be cited as recovery time.

Management statistics lag publishing/consumption and are not atomic with
database counts; the count-derived backlog (820) and the management snapshot
(591 ready + 4 unacked) differ. Both are reported; neither is silently chosen
to fit the other.

## W13 consumer-absence history (unchanged, corrected interpretation)

| Run | Observed backlog | Drain s | Completed | Arrivals during drain | μ | λ_eff |
|---|---:|---:|---:|---:|---:|---:|
| run1 | 599 | 14.648 | 926 | 327 | 63.216 | 22.323 |
| run2 | 599 | 15.002 | 924 | 325 | 61.592 | 21.664 |
| run3 | 594 | 14.832 | 922 | 328 | 62.163 | 22.114 |

Each was a retrospective identity (both rates divide by the same observed T);
independent prediction remains NOT_MEASURED. Original raw files and manifests
are unchanged (`../w12-w13-review-repair/w13/corrected-backlog-interpretation.md`).

## Broker restart is not a drain-capacity measurement

The single-node outage run stopped the broker with 198 queued (194 ready + 4
unacked) and measured a 0.737 s drain after consumer reattachment. That window
is too short and its start boundary (reconnect) is not a controlled publish
cutoff, so no μ/λ estimate is reported. Its purpose is durability/replay
identity, not capacity.

## Redelivery and duplicates

- Consumer-absence run: measured `redeliver_get` delta 0 on the same broker
  lifetime; duplicate business effects 0.
- Broker-restart run: `redeliver_get` is NOT_MEASURED across the restart
  (RabbitMQ resets/lags per-node statistics on restart). The 4 unacked
  deliveries are the redelivery candidates; final durable counts are exact.
- Deterministic positive control (W13 R4, retained): actual broker redelivery
  measured with queue-scoped counters and a real duplicate handler control.
- W14 deterministic transport redelivery (`Redelivered=true`) is in
  `reconnect-redelivery.md` §B.

## Non-claims

- No RabbitMQ quorum node loss, partition tolerance, or system-wide HA claim.
- No exactly-once claim; at-least-once delivery plus durable identity
  convergence.
- No production SLO; single-host Docker Desktop and synthetic uniform arrivals.
- C Payment/Notification consumer topology remains a team dependency.
