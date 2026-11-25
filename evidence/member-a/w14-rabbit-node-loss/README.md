# Member A W14 - Trip Outbox under RabbitMQ broker-node loss

Status: **PASS (bounded broker-profile probe)**. Run: `a-w14-20261125T164020Z`.

## Scope

This is evidence that the real `TripOutbox.DispatchOneAsync` publisher path
(shared `ConfirmedPublisher`, publisher confirms) behaves correctly when one
RabbitMQ quorum-cluster node is killed while an outbox publish attempt is in
progress.

It is **not** whole-system HA evidence and **not** a Core Gate claim. PostgreSQL,
Redis, the hosted Trip service, FCM and Android were not made highly available.
No source, existing evidence, compose file, doc or Android file was modified.

The reused harness is C's `compose.rabbit-ha.yaml` plus the building blocks
`TripOutbox`/`ConfirmedPublisher`; a Member-A isolation override changes only
host ports. The project name is `a-w14`, so C's `ride-hailing-rabbit-ha`
project, volumes and ports are untouched.

## Why the probe row uses `payment.commands.v1`

`notification.commands.v1` is intentionally a classic, non-replicated queue in
`RabbitTopologyV1`. It cannot carry node-loss durability evidence. The probe
therefore inserts a clearly labelled synthetic `TripOutboxMessage`
(`W14OutboxNodeLossProbe`, routing key `payment.outbox`) and routes it through
the critical quorum queue `payment.commands.v1`. No Payment/Notification
business handler ran.

## Procedure

1. Started the 3-node RabbitMQ 4.3.6 quorum profile as project `a-w14` with
   loopback ports 25673-25678, plus a disposable PostgreSQL 17 container.
2. Ran EF migrations and seeded one Trip plus one synthetic outbox row through
   `TripOutboxMessage.Create` (stable SHA-256 identity). `TripRepository` also
   staged its normal `NotificationRequested` intent; it was parked
   (`NextAttemptAt = +1 day`) and is not part of this probe.
3. Declared the production topology (`RabbitTopologyV1`), confirmed
   `payment.commands.v1` was quorum with leader `rabbit@rabbitmq-1`.
4. Opened a `ConfirmedPublisher` to the leader, acquired the outbox row with
   `FOR UPDATE SKIP LOCKED`, then killed `rabbitmq-1` **inside the locked
   dispatch attempt before the AMQP publish was issued**, and released the
   attempt.
5. Attempt 1 observed no acknowledgement (`Unknown`). The row stayed `PENDING`
   with `PublishedAt = NULL`. It was not recorded SENT/PUBLISHED.
6. Reset `NextAttemptAt`, retried once with the same `MessageId` against a
   survivor. Attempt 2 was `Confirmed` and the row became `PUBLISHED`.
7. A bounded consumer (`BasicGet`, manual/auto ack) on a survivor observed one
   delivery with that `MessageId`.

## Observed counts

| Measure | Value |
|---|---|
| Dispatch attempts | 2 |
| Confirmed | 1 |
| Unknown / lost ack | 1 |
| Retries | 1 |
| Row PUBLISHED after lost ack (false SENT) | 0 |
| Deliveries after retry | 1 |
| Unique MessageIds consumed | 1 |
| Duplicate deliveries | 0 |
| Killed node | `a-w14-rabbitmq-1-1`, exit 137 |
| Survivors | `rabbit@rabbitmq-2`, `rabbit@rabbitmq-3` |
| Quorum leader after loss | `rabbit@rabbitmq-2` |

Attempt 1 row snapshot: `PENDING`, `AttemptCount=1`, `LastError=Unknown`,
`PublishedAt=NULL`.
Attempt 2 row snapshot: `PUBLISHED`, `AttemptCount=2`, `PublishedAt=2026-11-25T16:40:48.909079Z`.

## Honest limitation

The node was killed after the row was locked and before the AMQP frame was
published. This proves the lost-acknowledgement boundary (no confirm => no
SENT), not an "accepted by broker then confirm lost" duplicate. The consumer
observed exactly one unique identity, but this is not a transport exactly-once
claim; at-least-once plus consumer dedup remains the contract.

## Files

- `run.json` - timestamps, counts, commands, claim boundary.
- `broker-cluster.txt` - compose/management/queue state after node loss.
- `publish-attempts.txt` - raw probe stdout including both attempt outcomes.
- `outbox-state.txt` - raw PostgreSQL row state for the probe Trip.
- `attempt.json`, `prepare.json` - machine-readable probe results.
- `compose.override.yaml` - isolated loopback ports for project `a-w14`.
- `probe-Program.cs.txt`, `probe-A14Probe.csproj.txt` - exact probe source used.
- Reproduction: `scripts/test/run-a-w14-outbox-node-loss.ps1`.
