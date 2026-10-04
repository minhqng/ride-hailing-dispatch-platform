# RabbitMQ v1 topology skeleton

`backend/src/BuildingBlocks/Messaging/RabbitTopologyV1.cs` is the declaration source.
Call `DeclareAsync` before starting consumers. CI invokes this against a real
broker. Payment commands use durable quorum queues, notification signals durable
classic queues. Each has `.retry` (5s TTL back to main) and `.dead` destinations.
Rejected main deliveries go to `.dead`. Consumers must bound attempts before
publishing to `.retry`; the W2 skeleton does not implement the later consumer
retry/ACK/publisher-confirm flow. A local single node is not HA evidence.
