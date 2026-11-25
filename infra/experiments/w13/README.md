# C-W13 experiment support (consumer profiles)

This directory is the input contract for C's consumer-count experiments. It is
not a performance report and contains no measured result.

## Frozen input

`consumer-profiles/manifest.json` and the three profile files freeze:

```text
target            payment
queue             payment.commands.v1 (quorum / critical)
exchange          ride.commands.v1
routing key       payment.authorize
topology          v1
prefetch          4
retry             3 attempts / 5000 ms
consumer counts   1, 2, 4
```

Only `consumerCount` and `profileId` differ between profiles. The contract is
enforced twice:

- `ConsumerProfileContractTests` compares each profile with
  `RetryPolicy.Default` and `RabbitTopologyV1`;
- `scripts/perf/run-c-w13-consumer-profile.py plan` fails closed on any changed
  frozen value or on a changed workload.

`8` is explicitly excluded. On one shared host it adds contention without
answering a new correctness question.

## Run

The harness needs a built Payment image, Docker, PostgreSQL 18.6 and RabbitMQ
4.3.6-management. It creates only disposable containers/networks named with the
`c-w13-exp-` prefix and never writes credentials to evidence.

```bash
C_W13_PAYMENT_IMAGE=ride-hailing-payment:w13 \
  python scripts/perf/run-c-w13-consumer-profile.py plan

C_W13_PAYMENT_IMAGE=ride-hailing-payment:w13 \
  python scripts/perf/run-c-w13-consumer-profile.py scaling --run-id run1

C_W13_PAYMENT_IMAGE=ride-hailing-payment:w13 \
  python scripts/perf/run-c-w13-consumer-profile.py backlog --run-id run1
```

`scaling` preloads the frozen 2000-message backlog, waits until the broker
observes it, then attaches N Payment consumers. `backlog` publishes at the
frozen 50 msg/s for 20 s with no consumer, then attaches N consumers.

Each run writes raw samples to `evidence/member-c/w13-experiments/raw/<run>/`
with queue depth, ready/unacked messages, consumers, consumer utilisation,
publish/deliver/ACK counters, redelivery, retry-queue depth, DLQ depth,
processing rate and durable Payment counts. It also writes the Git commit,
profile hashes, image identity and host/version metadata. It does not interpret
the measurements.

`durableDrainSeconds` is the first sample where the Payment audit observes all
expected durable effects. `drainSeconds` additionally waits for RabbitMQ
management statistics to report zero ready/unacked messages; that queue-settle
time is dominated by the management stats interval and is reported separately.
The harness never uses the lagged management view as the authoritative effect
count.

## Duplicate-effect audit

The harness fails unless all of these hold after every run:

```text
payment_operations            = published backlog
processed_messages            = published backlog
payment_events                = published backlog
one provider effect per op    = published backlog
duplicate operation keys      = 0
duplicate processed message  = 0
duplicate provider effect ids = 0
events per operation          = 1
all operations Authorized     = true
```

This exercises the real Payment SQL inbox/Outbox path, not a mock.

## Boundaries

- Broker loss/replication is W14; this harness removes consumers only.
- Payment is the measured C-owned consumer. Notification shares the same
  `ManualAckConsumer`/topology/prefetch constants; its delivery dedup/failure
  isolation is covered by Notification tests, not by these profiles.
- B owns the performance conclusion. C supplies reproducible raw data only.
- No live FCM, device, production broker or production credentials are used.
