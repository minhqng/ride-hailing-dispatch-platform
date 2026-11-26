# E04 — Broker Outage and Backlog Recovery (B-W13-06)

Question: when the consumer is unavailable while requests keep arriving, how
large is the backlog, how fast does one consumer drain it, and do redelivery or
duplicates create extra business effects?

Hypothesis: with no consumers the backlog grows as λ×T; after one consumer
starts, service rate μ exceeds λ and the backlog drains without duplicate
inputs. The simple approximation is only valid while arrivals continue at λ.

Environment: real Matching image `b-w13-matching:3f39fac`, PostgreSQL 18.6,
RabbitMQ 4.3.6-management, isolated network. Production Matching intake
consumer; no production broker or data.

Workload: λ = 50 messages/s published for 20 s; consumer intentionally absent
for the first part; one consumer started while publishing continued; publishing
stopped at 20 s; measurement continued until the queue drained.

Metrics: routed messages, backlog at consumer attach, outage duration until
attach, drain time from attach, consumer service rate, effective λ during drain,
redelivery delta, durable inputs/rounds/receipts, duplicate effects.

Correctness assertions: inputs = rounds = receipts = published, duplicates = 0,
redelivery delta = 0, no new reservation identity and no terminal-round reopen
(intake does not mint Driver reservations or write Trip/Driver databases).

Run count: 3 measured outage scenarios; raw queue samples and dispersion are
retained in `raw-results/run{1,2,3}` and `raw-results/repetitions.csv`.

Raw output: `raw-results/backlog-recovery.json`,
`raw-results/resources.csv`, `raw-results/db-connections.csv`.

## Results

Three-run dispersion (means):

```text
published (routed)             1000 per run
observed backlog B             597.3 (594–599)
outage until attach            ~13.6 s
drain from attach              14.83 s (14.65–15.00)
consumer service rate μ        62.3 msg/s (61.6–63.2)
effective λ during drain       22.0 msg/s (21.7–22.3)
duplicates                     0 (all runs)
redelivery delta               0 (all runs)
final inputs/rounds/receipts   1000 / 1000 / 1000 (all runs)
```

Approximation comparison:

- `B ≈ λT` using the **actual** outage (50 × 13.65 s = 683 routed; observed
  backlog 599 after subtracting the 74 messages already consumed at attach)
  is consistent with the model within startup/measurement effects.
- `T_drain ≈ B / (μ − λ)` with λ = 50 and μ = 63.2 predicts 45.3 s, but the
  publisher stopped at t = 20 s, so arrivals did **not** continue at 50/s for
  the whole drain. The effective arrival rate during the drain window was
  22.3/s, and `B / (μ − λ_eff) = 14.65 s`, which matches the observed 14.65 s.
  The naive prediction is retained to show exactly why it is the wrong
  comparison for this schedule.

No consumer ACK preceded a durable intake commit: the intake transaction must
commit before the manual ACK, and all 1000 messages are present in
`matching_inputs`/`matching_rounds`/`matching_receipts` after the drain. No new
`ReservationId` exists because intake never creates reservations; no terminal
round was reopened because intake only admits rounds.

## Limitations

- One matching host and one consumer; RabbitMQ was not killed, only the consumer
  was absent. This measures backlog recovery, not broker quorum loss (W14).
- The execution worker's authority calls are deliberately unreachable, so
  rounds remain PROCESSING; this keeps the intake path isolated.
- Management statistics lag; the harness waits for a stable backlog before
  starting consumers and uses the durable input count for business assertions.
