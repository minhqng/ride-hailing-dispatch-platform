# Driver local transition intents

[DriverTransitionEvents.cs](DriverTransitionEvents.cs) defines the B-owned v1
DriverAvailable, DriverOffline, DriverReserved and DriverReservationReleased
contracts. The shared envelope and authoritative transaction own identity and
lineage. Publication is disabled; no worker or consumer is installed here.
See the [Driver storage and activation gates](../README.md#local-authoritative-outbox).
