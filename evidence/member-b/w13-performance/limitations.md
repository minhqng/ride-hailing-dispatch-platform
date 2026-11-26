# Limitations

```text
A_C_INTERPRETATION_REVIEW:
PENDING
```

No A/C interpretation review has occurred. This bundle is a review-ready
candidate, not an approved cross-team result.

## Experiment-level limits

- **E01/E02** run on one Docker Desktop host with one Driver process. Latency
  includes local scheduling and, for E01, in-process lock queueing. Neither is a
  production network or multi-replica measurement.
- **E02** pre-seeds AVAILABLE Drivers and calls only the authenticated reserve
  endpoint. It excludes Trip admission, Matching discovery/execution, gateway
  routing, TLS, mobile radio and multi-region effects. The measured 100 req/s
  ceiling was not a saturation point; higher rates were not attempted.
- **E03** measures the B-owned Matching ordinary-intake consumer, not C's
  Payment/Notification consumer topology. The canonical C-owned measurement is
  `TEAM_DEPENDENCY`. Four-consumer scaling showed no gain on this shared host;
  per-container CPU reached ~78–97%, PostgreSQL ~37%, and ~13 DB sessions.
- **E04** removed the consumer; it did not kill RabbitMQ. Broker quorum/failure
  behavior is W14 scope. The observed drain matched the formula only when the
  effective arrival rate during the drain window was used; the naive λ=50
  prediction does not apply after publishing stops.
- **M01–M05** is a deterministic simulation. Authority conflict/rejection
  probabilities are fixed, not calibrated from production; eligibility, ranking
  and stage policy are production code, but no real Driver/PostgreSQL authority
  or network latency is exercised. The equal-attempt-budget result shows that
  staging adds bookkeeping rather than success in this uniform workload; the
  uncapped sensitivity series shows a success/attempts/distance trade-off.

## Evidence-level separation

| Claim | Level |
|---|---|
| Contention winner/conflicts/latency | Real PostgreSQL integration |
| k6 arrival-rate/latency/correctness | Real service/API + real PostgreSQL/Redis |
| Consumer scaling | Real service + real RabbitMQ + real PostgreSQL (B-owned intake) |
| Backlog recovery | Real service + real RabbitMQ + real PostgreSQL (consumer absence) |
| Nearest vs Progressive | Deterministic simulation |

No claim mixes these levels. No production SLO is asserted; the k6 threshold is
a regression guard for this measured environment.

## Repetition coverage

- E01 and M01–M05: 3 measured repetitions per configuration, per-run data and
  dispersion retained.
- E02: 3 measured runs per offered rate (12 rate runs) plus a post-baseline
  confirmation at 50 req/s.
- E03/E04: 3 measured repetitions per configuration. Earlier harness runs with
  identity/path defects were retained and excluded; they are not counted as
  evidence.

## Product and environment limits

- PickupChallenge remains unimplemented by A/C; Start is fail-closed. No W13
  experiment covers pickup verification.
- No physical two-device execution, production relay, production broker, FCM,
  deployment or live customer data was used.
- Remote GitHub Actions remains `WAIVED_DUE_TO_BILLING`; it is not reported
  green.
- Android device instrumentation was not run; no B-owned Android production code
  changed in W13. The relevant Android JVM gates (domain 61 + data 190) passed,
  but they are not device or two-device evidence.
