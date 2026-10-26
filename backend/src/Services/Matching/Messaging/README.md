# Matching local intents and isolated relay

The terminal workflow commits `NO_DRIVER` and its original `MatchingFailed`
intent atomically. [MatchingRelayEligibility](MatchingRelayEligibility.cs)
checks stored Trip/round/result identity, source version and exact PascalCase
payload names before the store consumes an attempt. It never reconstructs the
event from current round state, which can have a later cancellation revision.

[MatchingOutboxRelay](MatchingOutboxRelay.cs) reuses the Matching-owned store
and shared ConfirmedPublisher. [Worker registration](MatchingOutboxWorker.cs)
defaults off and permits only `OutboxRelayIsolatedTest` plus the disposable
local endpoint/vhost/exchange/exact key. Explicit ApprovedEvents may contain
only `MatchingFailed`; production publication remains unavailable.

The B-owned [transport](../../DriverMatchingRelay/IsolatedRelayPublisher.cs)
and [options](../../DriverMatchingRelay/IsolatedRelayOptions.cs) compile locally
into each service using source links. They reference neither service database;
only the service's own store/relay sees its DbContext. They are transport and
configuration reuse, not a second Outbox persistence framework.

The bounded eligibility cursor, no-attempt exclusion, semantic JSON fidelity,
confirmation/CAS, uncertainty replay, activation, timeout, health and rollback
boundaries are described in [Driver relay operations](../../Driver/Messaging/README.md#disposable-relay-proof).
The lease exceeds publication plus settlement and a two-second scheduling margin;
each worker claims only one message, so it adds no queued batch wait. This is a
local-test clock assumption, not proof of multi-host production readiness.

[Matching broker tests](../../../../tests/DriverMatching.Integration/MatchingRelayBrokerTests.cs)
exercise actual terminal intent, replay after unknown/crash, competing workers,
stale settlement, invalid pending rows and mandatory unroutable parking.
The sink is not the missing Trip MatchingFailed consumer. There is no new
consumer, ACK path, migration, production topology, endpoint or auth change.

Transport cleanup and shutdown follow the [explicit lifetime contract](../../DriverMatchingRelay/README.md); the publish timeout alone does not bound disposal.
