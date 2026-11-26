# E03 — Consumer Scaling (B-W13-05, B-owned supplementary)

Question: does the production Matching ordinary-intake consumer scale from one
to two and four instances against real RabbitMQ and PostgreSQL, without
duplicate business effects or redelivery?

Hypothesis: competing consumers on `matching.intake.v1` should increase
throughput while durable receipts and the per-`(tripId, round)` row keep the
business effect exactly once.

Environment: real Matching image `b-w13-matching:3f39fac`, PostgreSQL 18.6,
RabbitMQ 4.3.6-management, Redis 8.10.2, isolated Docker network. The consumer
is the B-owned production intake worker, not a mock. Each Matching instance also
runs its normal outbox/cancellation/execution workers; the execution authority
is deliberately unreachable so rounds remain `PROCESSING` and the measurement is
intake-focused.

Dataset / independent variable: preloaded backlog of 2000 valid `RideRequested`
messages (unique Trip, unique message id, `causationId=create-ride`), consumers
∈ {1, 2, 4}.

Controlled variables: same image, database, broker, message envelope, prefetch
(4 per consumer), host and backlog. No production broker or credentials.

Metrics: publish time, observed backlog, drain time, achieved consumption rate,
queue depth, redelivery count, PostgreSQL connection pressure, CPU/memory,
durable `matching_inputs`/`matching_rounds`/`matching_receipts` rows and
duplicate business effects.

Correctness assertion: inputs = rounds = receipts = 2000, duplicates = 0,
redelivery delta = 0.

Run count: 3 measured runs per consumer count (9 scenario runs); raw samples and
per-run dispersion are retained.

Raw output: `raw-results/run{1,2,3}/consumers-{1,2,4}.json`,
`raw-results/repetitions.csv`, and per-run resource/DB samples.

## Results

| Consumers | Backlog | Drain after attach (3 runs) | Total start→drain (mean) | Throughput (mean) | Observed rate (mean) | Duplicates |
|---|---|---|---|---|---|---|
| 1 | 2000 | 19.64 / 19.76 / 19.75 s | 25.28 s | 79.1 msg/s | 85.3 msg/s | 0 |
| 2 | 2000 | 10.24 / 10.27 / 10.23 s | 15.89 s | 125.9 msg/s | 150.9 msg/s | 0 |
| 4 | 2000 | 10.33 / 10.53 / 9.68 s | 15.96 s | 125.4 msg/s | 160.2 msg/s | 0 |

Across all nine scenario runs: `matching_inputs = matching_rounds =
matching_receipts = 2000`, zero duplicate effects, zero redeliveries, and
`roundsMatchInputs=true`.

Scaling observation: 1→2 improves throughput; 2→4 shows no further improvement
in this harness. At four consumers each Matching container sampled ~78–97% CPU,
PostgreSQL ~37%, and ~13 database sessions; the shared host and the additional
per-instance background workers (execution/outbox) are the likely bottleneck.
This is a measured limitation, not a claim that four consumers cannot help on
dedicated hardware.

## Team dependency

The canonical E03 target is C's Payment/Notification consumer topology. That
runtime topology, its credentials and scale-out policy are not available in this
session, so the canonical C-owned measurement is `TEAM_DEPENDENCY`. Prerequisites
to complete it: approved C consumer topology and configuration, a dedicated
environment with per-consumer resource isolation, permission to scale those
consumers, and an agreed duplicate-effect query for Payment/Notification.

This B-owned intake measurement is real-service/real-broker evidence and is not
presented as the C-owned result.
