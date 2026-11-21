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

| Observation label | Value | Source / formula | Nature |
|---|---:|---|---|
| `published_at_attach_snapshot` | 660 | `backlogAtAttach.publish` | sampled broker-management counter |
| `completed_inputs_at_attach_snapshot` | 180 | 1,000 − `observedBacklog` 820 | derived; direct attach input count is not stored |
| `observed_ready_at_attach` | 587 | `backlogAtAttach.ready` | sampled management gauge |
| `observed_unacked_at_attach` | 4 | `backlogAtAttach.unacked` | sampled management gauge |
| `observed_queue_depth_at_attach` | 591 | 587 + 4 | sampled management gauge |
| `published_after_attach_snapshot` | 340 | 1,000 − 660 | count difference; ≈379 at configured rate if the counter lagged |
| `remaining_total_work_at_attach_including_future_arrivals` | 820 | 1,000 − 180 | exact-count accounting; includes future publications |
| `attach_to_final_settlement_seconds` | 15.183 | `drainSeconds` | observed interval; includes ongoing publishing |
| `publisher_join_to_final_settlement_seconds` | 7.607 | `drain.drain_seconds` | sub-window starting after `publisher.join()` |
| `completed_during_attach_to_final` | 820 | final inputs 1,000 − attach inputs 180 | exact |
| `arrivals_during_attach_to_final` | 340 counter / ≈379 rate | 1,000 − 660 | non-zero |
| `observed_completion_throughput_msg_s` | 54.00609 | raw `serviceRatePerSecond`; 54.00777 from rounded 15.183 s | observed throughput over a mixed window |
| `independent_service_capacity` | `NOT_MEASURED` | — | no independent estimate |
| Final durable inputs / rounds / receipts | 1,000 / 1,000 / 1,000 | raw `counts` | exact |
| Duplicate business effects | 0 | raw + audit | exact |
| Measured `redeliver_get` (same broker lifetime) | 0 | raw | same-lifetime only |
| Final queue | 0 ready, 0 unacked | raw | final sample |
| Invariant violations | none | raw `audit.violations` | audit |

**Correction (F-01).** The earlier claim that publishing had finished before
attach and that arrivals were zero is withdrawn. **660 messages had been
published at the attach snapshot and 340 were published afterwards** (≈379 by
the configured rate if the management counter lagged). The attach-to-final
window therefore included ongoing publishing. **820 is remaining total work at
attach including future arrivals**, not queue depth; the sampled queue depth was
591. The 229 difference is not one lag quantity: 820 includes 340 future
publications; on a management-counter basis queue depth at attach is
660−180=480, and the residual 111 between 480 and 591 is non-atomic management
sampling/lag.

Retrospective identity: 820 / 54.00609 = 15.18349 s, recorded as 15.183 s
(3-decimal rounding) = observed T. This is **arithmetic accounting consistency,
not an independent recovery prediction**. The raw 54.00609 msg/s field and the
54.00777 msg/s recomputation from the rounded seconds differ only because the
published duration is rounded to milliseconds; both describe observed
completion throughput over a mixed window, not an independently measured
steady-state service capacity. Independent service capacity and independent
recovery prediction are `NOT_MEASURED`.

The raw JSON also contains a fixed-λ (`50/s`) counterfactual showing
B/(μ−50) ≈ 205 s. It is **not** a valid estimate: the window did not have a
ceased arrival stream, and the configured rate is not an observed arrival
pattern. It is retained only as a labeled counterfactual and must not be cited
as recovery time. Do not compute a replacement prediction from the corrected
labels.

Management counters/gauges and application counts are not atomic. The sampled
queue depth (591) and the count-derived total remaining work (820) measure
different quantities; neither is silently chosen to fit the other. The first
drain sample at 0.88 s already shows 809 inputs; inputs reach 1,000 at 3.108 s
while the ready gauge remains 150 until 6.518 s and shows 0 at 7.607 s, so the
sampled zero is not an exact completion boundary.

Full correction: `../w14-w16-review-correction/corrected-consumer-absence-accounting.md`.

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
unacked). The 0.737 s value is the **first zero-ready/unacked poll** after
reattachment (the queue was already at 0 ready/0 unacked at that poll), not an
independently bounded drain duration. Its start boundary (reconnect) is not a
controlled publish cutoff, so no μ/λ estimate is reported. Its purpose is
durability/replay identity, not capacity. See
`../w14-w16-review-correction/broker-restart-measurement-errata.md`.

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
