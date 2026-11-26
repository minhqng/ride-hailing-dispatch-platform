# E01 — Contention Curve (B-W13-01)

Question: for one AVAILABLE Driver and N concurrent reservations with the same
expected version, does exactly one caller win while every loser receives a
typed business conflict, and how do latency and durable state scale?

Hypothesis: the Driver row lock plus exact reservation-history arbitration
permits exactly one winner; losers serialize behind the lock and see
`different-reservation`; latency grows with queueing but no invariant fails.

Environment: real PostgreSQL 18.6 (Testcontainers, `max_connections=300`),
in-process production `ReserveDriverService`; serialized test collection to
avoid host CPU competition. No HTTP or Matching attempt ledger is involved.

Dataset / independent variable: fixed one Driver per run, N distinct
reservations and trips, expected version 0, N ∈ {1, 10, 25, 50, 100}.

Controlled variables: same process, same database image, same service, no
Redis projection dependency (deferred projection), three repetitions per level.

Metrics: winner count, conflict count, per-call wall-clock p50/p95, final
Driver row/version/reservation, history rows, invariant violations.

Run count: 3 per level (15 measured runs). The first N=1 run includes warmup
(JIT/connection pool) and is retained, not discarded.

Raw output: `raw-results/nNNN-runR.json`, `raw-results/vstest.log`.

## Results

| N | p50 ms (runs) | p95 ms (runs) | winners | conflicts | invariant violations |
|---|---|---|---|---|---|
| 1 | 136.3 / 19.2 / 15.7 | same per run | 1 | 0 | 0 |
| 10 | 54.1 / 42.8 / 39.5 | 96.1 / 72.3 / 65.5 | 1 | 9 | 0 |
| 25 | 99.3 / 98.7 / 94.4 | 166.2 / 190.1 / 153.5 | 1 | 24 | 0 |
| 50 | 208.1 / 158.7 / 159.7 | 348.4 / 286.4 / 285.9 | 1 | 49 | 0 |
| 100 | 394.2 / 329.5 / 351.3 | 658.0 / 592.3 / 622.7 | 1 | 99 | 0 |

Every run's durable state: one `RESERVED` Driver row at version 1, exactly one
active history row for the winner, exactly one active reservation, and the
losers' permanent decisions only. Expected OCC conflicts are control flow, not
infrastructure failures.

## Limitations

- Single-host Docker Desktop; latency includes row-lock queueing and the test
  process, not network or gateway cost.
- One Driver per run measures contention on one row, not fleet-wide throughput.
- Matching attempt state is not involved at this layer; the W13-M simulation
  covers Matching attempts.
