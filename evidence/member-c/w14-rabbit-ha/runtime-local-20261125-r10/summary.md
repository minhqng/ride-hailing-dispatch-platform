# W14 RabbitMQ quorum probe result

- Run: `local-w14-runtime-20261125-r10`
- Commit: `f32aa6b14c441650242d603b039bf1f096861bd8`
- Started: `2026-11-25T12:42:08.333531+00:00`
- Finished: `2026-11-25T12:45:39.224901+00:00`
- Result: **PASS**
- Broker: `4.3.6`

## Claim boundary

> The tested RabbitMQ 4.3 quorum profile tolerated the demonstrated single-broker-node loss under the recorded conditions.

This is broker-profile evidence only. PostgreSQL/Redis, the complete backend, FCM and the Android client are not proven highly available.

## Measured phases

### cluster_start

- `onlineNodes`: `['rabbit@rabbitmq-1', 'rabbit@rabbitmq-2', 'rabbit@rabbitmq-3']`
- `brokerVersion`: `4.3.6`
- `management`: `reachable`

### topology

- `declaredQueues`: `9`
- `criticalQueue`: `{'type': 'quorum', 'durable': True, 'leader': 'rabbit@rabbitmq-1', 'members': ['rabbit@rabbitmq-1', 'rabbit@rabbitmq-2', 'rabbit@rabbitmq-3'], 'messages': None, 'messagesReady': None, 'messagesUnacknowledged': None, 'consumers': None}`
- `notificationQueue`: `{'type': 'classic', 'durable': True, 'leader': None, 'members': [], 'messages': None, 'messagesReady': None, 'messagesUnacknowledged': None, 'consumers': None}`

### target_selection

- `queueLeader`: `rabbit@rabbitmq-1`
- `killedService`: `rabbitmq-1`
- `reason`: `kill the node currently hosting the quorum queue leader`

### node_loss

- `killedAtUtc`: `2026-11-25T12:42:58.769952+00:00`
- `killedService`: `rabbitmq-1`
- `killedNode`: `rabbit@rabbitmq-1`
- `leaderBefore`: `rabbit@rabbitmq-1`

### node_loss_observed

- `onlineNodes`: `['rabbit@rabbitmq-2', 'rabbit@rabbitmq-3']`
- `leaderAfter`: `rabbit@rabbitmq-3`
- `queueTypeAfter`: `quorum`

### publisher_and_consumer_survive_loss

- `publisherStatus`: `PASS`
- `attempts`: `754`
- `confirmed`: `753`
- `confirmedAfterFirstLoss`: `745`
- `unknownOutcomes`: `1`
- `firstLossAtUtc`: `2026-11-25T12:42:59.6288269+00:00`
- `reconnectAttempts`: `0`
- `reconnects`: `1`
- `consumerDeliveries`: `758`
- `consumerUnique`: `758`
- `consumerDuplicates`: `0`
- `consumerReconnects`: `1`
- `postLossConfirmed`: `5`

### consumer_outage_backlog_drain

- `depthBefore`: `0`
- `depthHighWater`: `100`
- `publishedBacklog`: `100`
- `drainSeconds`: `10.265`
- `consumerDeliveries`: `100`
- `consumerUnique`: `100`
- `consumerDuplicates`: `0`
- `allConfirmedIdsConsumed`: `True`

### node_restore

- `restoredService`: `rabbitmq-1`
- `onlineNodes`: `['rabbit@rabbitmq-1', 'rabbit@rabbitmq-2', 'rabbit@rabbitmq-3']`
- `queueMembers`: `3`
- `leader`: `rabbit@rabbitmq-3`
- `restoreSeconds`: `8.562`

### post_restore_publish_consume

- `confirmed`: `3`
- `consumerUnique`: `3`
- `consumerDuplicates`: `0`

### final_messaging_audit

- `criticalQueue`: `{'type': 'quorum', 'durable': True, 'leader': 'rabbit@rabbitmq-3', 'members': ['rabbit@rabbitmq-1', 'rabbit@rabbitmq-2', 'rabbit@rabbitmq-3'], 'messages': 0, 'messagesReady': 0, 'messagesUnacknowledged': 0, 'consumers': 0}`
- `notificationQueue`: `{'type': 'classic', 'durable': True, 'leader': None, 'members': [], 'messages': None, 'messagesReady': None, 'messagesUnacknowledged': None, 'consumers': None}`
- `parked`: `{'payment.commands.v1': {'messages': 0, 'messagesReady': 0, 'type': 'quorum'}, 'payment.commands.v1.retry': {'messages': 0, 'messagesReady': 0, 'type': 'quorum'}, 'payment.commands.v1.dead': {'messages': 0, 'messagesReady': 0, 'type': 'quorum'}, 'payment.commands.v1.rejected': {'messages': 0, 'messagesReady': 0, 'type': 'quorum'}, 'payment.commands.v1.reconcile': {'messages': 0, 'messagesReady': 0, 'type': 'quorum'}}`
- `note`: `Messaging-only audit; PostgreSQL/Redis/business invariants are out of scope.`

