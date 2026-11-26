# Threats to validity (B-W15-09)

The correct reporting unit is: “zero invariant violations were observed across
the executed controlled runs.” It is **not**: “the algorithm/system is proven
correct or highly available for all production workloads.”

## 1. Infrastructure and scale

- **Course-scale hardware.** All runs used one Windows 11 host (12 logical
  processors) with Docker Desktop; latencies include Docker/host scheduling,
  and throughput plateaus (e.g., E03 2→4 consumers) are host-specific.
- **Single-host containers.** PostgreSQL, Redis and RabbitMQ shared the host;
  no real network partitions, cross-AZ latency, broker rebalancing or
  multi-host failover are represented.
- **Limited independent repetitions.** Three runs per main condition; E01 N=1
  includes retained warmup. Percentiles from 15 E01 runs are indicative, not
  stable tail estimates. E02 has 3 runs per rate plus one confirmation.
- **Load-generator pressure.** k6 and the service shared the host; generator
  CPU could cap achieved load or affect p99. Dropped iterations are reported so
  generator saturation is visible.
- **Environment-specific thresholds.** The 15 ms p95 confirmation threshold
  derives from this host’s 50 req/s baseline; it is not a production SLO.
- **Version skew.** Versions are pinned (PostgreSQL 18.6, Redis 8.10.2,
  RabbitMQ 4.3.6, .NET 10.0.403, k6 0.54.0); different versions may behave
  differently.

## 2. Workload and data

- **Synthetic geography.** One generated geography family at four sizes; the
  four sizes are not independent geographic studies, and real road networks,
  traffic and ETA are absent.
- **Bounded Driver population.** 50–500 synthetic Drivers; no full marketplace,
  no real demand model, no burst arrivals beyond configured rates, no
  cancellations/rejections by real drivers.
- **Experimental authority buckets.** Pre-consumption SHA-256 bucket
  probabilities are 45/256 conflict, 30/256 rejection, 181/256 success; later
  consumption changes observed outcomes. This is a simulator rule, not a model
  of the production Driver mix.
- **Fixed stage configuration.** S0/S1/S2 radii/budgets/freshness are frozen
  v1 defaults; sensitivity to different stage settings is not measured.
- **Equal-budget comparison.** The primary Progressive/nearest comparison caps
  attempts at 35 to make work comparable; the uncapped nearest series has
  different work cost and is not an equal-cost comparison.
- **Simulation vs real execution.** M01–M05 is deterministic simulation of
  policy computation; it excludes network, authority latency and Trip
  finalization. It cannot prove real-world dispatch quality.

## 3. Measurement interpretation

- **Mean/median/percentile mixing.** W13 corrected mean-of-run-mean vs
  mean-of-medians and averaged quantiles; per-trip assignment-time and pooled
  distance quantiles are NOT_MEASURED. Do not present policy compute as
  assignment latency or pooled medians as direct measurements.
- **Retrospective accounting.** E04’s `B/(μ−λ_eff)` is an identity, not a
  prediction; arrival, gauge-sampling and measurement boundaries make
  independent recovery forecasting NOT_MEASURED. In the W14 consumer-absence
  run the attach-to-final window included ongoing publishing: 820 is remaining
  total work including future arrivals, not queue depth, and the sampled queue
  depth was 591.
- **Broker counters.** Redelivery counters are broker-node scoped; they reset
  on restart. W14 reports cross-restart redelivery as NOT_MEASURED and uses
  deterministic broker redelivery controls for the behavioral claim.
- **Conflict vs error.** OCC conflicts are expected control flow; treating
  them as failures would misstate correctness and latency.

## 4. Mobile and cross-team

- **No physical-device proof.** `adb devices` is empty; instrumented/API 36
  tests, accessibility on hardware and process-death device behavior are
  NOT_RUN. JVM tests (643) cover state/recovery semantics only.
- **No visual map implementation.** M02 is a contract review; no marker/map
  rendering, screenshot or device layout was exercised.
- **Missing cross-team observations.** A Rider-copy review, C quorum campaign,
  D platform review and A/C interpretation review remain PENDING/BLOCKED; no
  cross-team approval is claimed.
- **No real release commit/tag.** W15 validates a local W14 checkpoint stacked
  on the unmerged PR #101; final release validation is separate.

## 5. Statistical caution

Small repetition counts and deterministic simulators can make results look
more precise than they are. Differences of a few attempts, or ratios of
sub-millisecond compute times, are exploratory host measurements; they do not
establish policy superiority. The honest W13 null result under equal budget is
retained rather than forced into a success narrative.
