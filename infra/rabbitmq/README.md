# RabbitMQ core topology bootstrap (v1)

`backend/src/BuildingBlocks/Messaging/RabbitTopologyV1.cs` is the versioned,
executable source for the initial shared exchanges:

| Name | Type | Durable | Purpose |
|---|---|---:|---|
| `ride.events.v1` | topic | yes | Integration events published after an owning service commits its local intent |
| `ride.commands.v1` | topic | yes | Asynchronous commands addressed to an owning service |

The local single-node broker is declared in the root `compose.yaml`. This
bootstrap intentionally does not claim HA, publisher-confirm behavior, consumer
ACK behavior, retry/DLQ policy, or business queues/bindings. Those require
their owning service contracts and are added in later C weeks. A durable
exchange alone does not make a message durable; critical publications must
also use persistent messages, confirms, and consumer-side dedup as specified
in Docs 02 and 05C.

W2 validation is in `evidence/member-c/w02-platform/validation.md` and the
`MessagingContractTests` project. A broker-backed topology declaration/smoke
is deferred until the RabbitMQ.Client integration fixture in W3/W4.
