# F-02 — Broker-restart measurement errata (documentation only)

Raw record: `../w14-ha-mobile/raw-results/run1/broker-restart.json`
(3,006 bytes; SHA-256
`57eabd86de7944e4fe33b26604ef91dfe118cc7c9ffef573e571d84f83f0329c`).
The raw JSON was not edited.

## 1. Corrected labels

| Previous label | Corrected label | Evidence |
|---|---|---|
| “14.429 s broker outage (container stop grace + restart)” | 14.429 s **post-stop-to-API-ready** interval; the `docker stop` command itself took ≈1.707 s; derived stop-issue-to-API-ready ≈16.137 s | `outageWallSeconds=14.429`; `timeline.brokerStopIssued≈1.707`; `timeline.brokerRestarted≈14.429` |
| “0.737 s drain after reconnect” | **First zero-ready/unacked poll** after reattachment at t=0.737 s; the first sample already showed 0 ready, 0 unacked and inputs=400. This is an upper-bound observation, not a controlled drain duration. | `drain.samples` contains one sample at `t=0.737` with zero ready/unacked |
| raw `redeliverGetDelta=0` | **Reset-invalid**, not a measured no-redelivery result; cross-restart redelivery is `NOT_MEASURED` | RabbitMQ per-node statistics reset/lag across restart; post-restart deliver/ack/redeliver values are 0 |
| `timeline.publishStarted` | **Record-build time**, not the experiment publish start; use `startedAtUtc` for run start | `startedAtUtc=13:53:09.894`; `timeline.publishStarted=13:54:02.029`; `finishedAtUtc=13:54:03.301` |

The 0.737 s figure must not be presented as an independently bounded drain
measurement. The 14.429 s figure must not be described as including the stop
command; the stop command is additional. The actual 4-unacked-delivery replay is
proven by the exact final counts and the deterministic `Redelivered=true` test,
not by the reset counter.

## 2. What is still true

- 400 published/routed; 400 inputs / 400 rounds / 400 receipts.
- 194 ready + 4 unacked immediately before stop; one consumer.
- Consumer reattached; final queue 0 ready / 0 unacked.
- Zero duplicate business effects and zero audit violations.
- Cross-restart redelivery count: `NOT_MEASURED`.
- No quorum, leader-election or partition claim.

## 3. Future instrumentation

If a future experiment needs independent drain timing or cross-restart
redelivery, version the output schema (for example
`broker-restart-v2.json`) and record the sample boundary, stop-command duration,
management-counter reset time and an explicit `NOT_MEASURED` field. Preserve
this historical record unchanged.
