# F-01 — Corrected consumer-absence accounting (B-W14-03 / B-W15-08)

Status: corrected interpretation. Original raw JSON is unchanged.

Raw source:
`../w14-ha-mobile/raw-results/run1/consumer-absence.json`
(3,226 bytes; SHA-256
`05a071bc9508edc83689259c1c01ebba1d63e262d255773778b9727e4a0037a0`).

Method: production Matching ordinary-intake image, real PostgreSQL 18.6,
Redis 8.10.2 and RabbitMQ 4.3.6 on a single node; `matching.intake.v1` was
declared `quorum` on that one node. Offered arrival 50/s for 20 s (1,000
messages). The consumer was absent for the first ~10 s and attached after its
own container startup. This is not a broker restart, quorum node loss or
three-node experiment.

## 1. Exact labels, source fields and formulas

| Label | Value | Source / formula | Nature |
|---|---:|---|---|
| `published_at_attach_snapshot` | 660 | `backlogAtAttach.publish` | sampled broker-management counter |
| `completed_inputs_at_attach_snapshot` | 180 | `published.routed` 1,000 − `observedBacklog` 820 | derived from raw fields; the raw JSON does not carry the attach input count directly |
| `observed_ready_at_attach` | 587 | `backlogAtAttach.ready` | sampled management gauge |
| `observed_unacked_at_attach` | 4 | `backlogAtAttach.unacked` | sampled management gauge |
| `observed_queue_depth_at_attach` | 591 | 587 + 4 | sampled management gauge |
| `published_after_attach_snapshot` | 340 | 1,000 − 660 | count difference; if the management publish counter lags, the configured-rate estimate is ≈379 |
| `remaining_total_work_at_attach_including_future_arrivals` | 820 | `observedBacklog` = 1,000 − 180 | exact-count accounting; includes messages not yet published |
| `attach_to_final_settlement_seconds` | 15.183 | `drainSeconds` | observed interval; includes ongoing publishing |
| `publisher_join_to_final_settlement_seconds` | 7.607 | `drain.drain_seconds` | sub-window starting after `publisher.join()` |
| `attach_to_publisher_join_seconds` | 7.576 | 15.183 − 7.607 | derived boundary; not a directly recorded timestamp |
| `completed_during_attach_to_final` | 820 | final inputs 1,000 − attach inputs 180 | exact count |
| `arrivals_during_attach_to_final` | 340 counter / ≈379 rate | final routed 1,000 − attach publish 660 | non-zero; the attach-to-final window included ongoing publishing |
| `observed_completion_throughput_msg_s` | 54.00609 | raw `serviceRatePerSecond`; recomputing from the published rounded 15.183 s gives 54.00777 | observed throughput over a mixed window |
| `independent_service_capacity` | `NOT_MEASURED` | — | no independent estimate exists |
| final durable inputs / rounds / receipts | 1,000 / 1,000 / 1,000 | raw `counts` | exact final counts |
| duplicate business effects | 0 | raw `duplicateBusinessEffects` + audit | exact |
| `redeliver_get` same broker lifetime | 0 | raw `redeliverGetDelta` | measured on one broker lifetime; not cross-restart |
| final queue | 0 ready / 0 unacked | raw `finalQueue` | final sample |
| invariant violations | none | raw `audit.violations` | audit |

## 2. Why the old reading was wrong

The previous report claimed:

```text
publisher finished before consumer attach
arrivals during drain = 0
backlog at attach = 820
```

The raw record contradicts these statements:

1. **660 messages had been published at the attach snapshot**, while the final
   routed count is 1,000. Therefore **340 messages were published after the
   attach snapshot** (≈379 at the configured 50/s rate if the management
   counter lagged). The attach-to-final window included ongoing publishing;
   arrivals were not zero.
2. **820 is not attach-time queue depth.** It is
   `final_routed − completed_inputs_at_attach = 1000 − 180`, i.e. total
   remaining work at attach including messages not yet published. The sampled
   queue depth at attach was 591 (587 ready + 4 unacked).
3. The 229 difference between 820 and 591 is not one “management-stat lag”
   quantity. A major part is the 340 future publications included in 820. On a
   management-counter basis, queue depth at attach is 660 − 180 = 480; the
   remaining 111 difference between 480 and 591 reflects non-atomic management
   sampling/lag, not missing work.
4. The 15.183 s interval is an attach-to-final settlement window, not a pure
   drain interval. The 7.607 s publisher-join sub-window starts after publishing
   completed, but the raw management gauge still lagged: the first sample at
   0.88 s already shows 809 inputs, inputs reached 1,000 at 3.108 s, yet the
   ready gauge remained at 150 until 6.518 s and only showed 0 at 7.607 s.
   A sampled zero is not an exact completion boundary.

The raw JSON, the harness formula and the observed counters are consistent with
this corrected reading. No raw field was changed.

## 3. Performance interpretation

The previous fixed-λ counterfactual:

```text
B / (mu - lambda) = T
```

is not an independent recovery prediction when `B`, `mu` and `lambda` are
derived from the same observed `T`. In addition, a completion rate computed over
a window with ongoing arrivals is not automatically an independently measured
steady-state consumer service capacity.

Use these distinct categories:

```text
Observed completion throughput:     54.00609 msg/s raw (54.00777 from rounded 15.183 s)
Observed drain interval:            15.183 s attach-to-final; 7.607 s publisher-join-to-final
Retrospective accounting:           arithmetic identity only
Independent service capacity:       NOT_MEASURED
Independent recovery prediction:    NOT_MEASURED
Production SLO:                     NOT_CLAIMED
```

Retrospective identity: 820 / 54.00609 = 15.18349 s, recorded as 15.183 s
(3-decimal rounding). The raw 54.00609 msg/s field and the 54.00777 msg/s
recomputation from the rounded seconds differ only because the published
duration is rounded to milliseconds. This is arithmetic accounting consistency,
not an independent recovery prediction, and neither value is a steady-state
service-capacity estimate.

The fixed-rate 205 s number in the raw JSON is retained only as a labeled,
invalid counterfactual. It must not be cited as recovery time. Do not
recalculate a replacement “prediction” from the corrected labels.

## 4. Valid findings retained

Confirmed from the raw record:

```text
Final inputs:            1,000
Final Matching rounds:   1,000
Final receipts:          1,000
Duplicate effects:       0
Invariant violations:    0
Final queue:             0 ready / 0 unacked
Same-lifetime redeliver: 0
```

The experiment still demonstrates durable intake recovery and identity
convergence on one broker during consumer absence. It does not demonstrate
broker failure, quorum tolerance, leader election, or production capacity.

## 5. Correction ledger

| Item | Record |
|---|---|
| Previous claim | Publisher finished before attach; arrivals during drain = 0; backlog at attach = 820. |
| Why it was incorrect | The attach snapshot had only 660 published; 340 messages arrived later. 820 is remaining total work including future arrivals, not queue depth. |
| Raw evidence | `backlogAtAttach.publish=660`, `observedBacklog=820`, `published.routed=1000`, `ready=587`, `unacked=4`, `drainSeconds=15.183`, `drain.drain_seconds=7.607`, final counts 1000/1000/1000. |
| Correct interpretation | Attach-time sampled queue depth 591; remaining total work 820 including 340 future publications; attach-to-final window 15.183 s with non-zero arrivals; observed throughput 54.00609 msg/s raw (54.00777 from rounded seconds); independent capacity NOT_MEASURED. |
| Impact on business correctness | None. Final identity, round/receipt counts and duplicate effects are unchanged. |
| Impact on performance conclusion | The old “zero arrivals”/“820 queue backlog” basis is withdrawn. No independent recovery prediction or SLO is claimed. |
| Impact on canonical task acceptance | B-W14-03 is accepted only with this corrected accounting; B-W15-08 report text is corrected; B-W15-10 manifest overlay records the change. No quorum, device or team gate changes. |

## 6. Reproduction

Run the small read-only checker:

```bash
python evidence/member-b/w14-w16-review-correction/recalculate_consumer_absence.py
```

It reads the original raw JSON, recomputes the values above and exits non-zero
if any published value, formula or preserved final count changes. It does not
write to the raw evidence.
