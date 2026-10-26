# Member B W9 bounded relay candidate

Historical Build checkpoint. Independent review subsequently reproduced a transport
lifecycle defect. Current repair status and fresh validation are recorded in the
[lifecycle repair evidence](../w09-relay-lifecycle-repair/README.md). The results below
belong to the previous candidate and are not validation of repaired source.

Base commit: `dffe4f30f9be7cd53ab7bca32471c3b841900a1f`.
Base tree: `7fb2bac054211c9ea8bcdbbf320c825f0aa0b2a5`.
Worktree: `D:/ride-hailing-dispatch-W9-relay`.
Branch: `feature/B-W09-contract-bounded-relay`.

Scope: B-owned eligibility-aware claims, Driver/Matching relay/workers, linked
B transport/options/health and isolated PostgreSQL/RabbitMQ/Redis tests.
No migration, Trip handler, BuildingBlocks, Android, shared topology, accepted
W9 authority/ABI fix, production activation or Git publication is changed.

The final tested tree, reconstructed stage-zero path/mode/blob manifest, raw
staged-source export, source SHA-256, pinned official SDK identity, Release
logs, two unfiltered project runs, TRX identities/counters, historical retention,
assembly hashes and tested-to-final delta are retained outside Git under
`D:/w9-relay-artifacts/final-complete/`. Both final unfiltered runs passed
1,126 cases each, zero failed and zero skipped. Actual TRX identities retain
all 1,076 historical cases plus all 50 new relay cases in each run.

Verdict: `READY_FOR_INDEPENDENT_B_W09_RELAY_REVIEW`.
Next action: `START_FRESH_INDEPENDENT_B_W09_RELAY_REVIEW`.

## Boundaries and evidence map

| Requirement | Owned proof |
|---|---|
| R-01 authority and broker | BoundedRelayBrokerTests.DriverAuthorityAndReleaseReachRealBrokerWithOriginalIdentityAndFencedSent |
| R-02 actual NO_DRIVER and original PascalCase payload | BoundedRelayBrokerTests.MatchingActualNoDriverPublishesOriginalPascalCaseTerminalIntent |
| R-03 endpoint unavailable | BoundedRelayBrokerTests.BrokerEndpointOutageLeavesDurableLeaseWithoutFalseSent |
| R-04 actual mandatory unroutable | BoundedRelayBrokerTests.MandatoryUnroutableNeverSentAndRecoveryIsThrottled; MatchingRelayBrokerTests.MatchingRealUnroutableFinalAttemptParksWithoutConfirmation |
| R-05 real channel 404 then recreation | BoundedRelayBrokerTests.RealChannelNotFoundFailureRecreatesPublisherAndReplaysOriginalIdentity |
| R-06 fault-controlled Unknown after actual confirm | Both broker classes' Unknown/confirmation replay tests |
| R-07 crash after actual confirm, same-ID replay | Both broker classes' crash/confirmation replay tests |
| R-08/R-09 independent relay competition and stale CAS | Both broker classes' independent relay/stale confirmation tests |
| R-10 attempt exhaustion | Driver unknown replay parks; Matching actual unroutable parks; controlled NACK retries/parks |
| R-11 authentic missing lineage | BoundedRelayBrokerTests.AuthenticAbsentLineageStaysPendingWithoutAttempts |
| R-12 unapproved destination and invalid contract | UnsupportedDestinationDoesNotClaimValidIntent; bounded cursor test; Matching locked eligibility; RelayEligibilityTests |
| R-13 disabled host | DisabledBothHostsRegisterNoRelayEvenWithExistingBrokerSettings |
| R-14 cancellation/shutdown | CancellationAfterActualConfirmLeavesLeaseForBoundedRecovery; both enabled-host tests |
| R-15 original safety/ABI | Unchanged historical tests and old compiled ABI consumer, required in both full runs |

The real-broker tests use the actual shared ConfirmedPublisher. The NACK test
uses a named test-only seam and is not a live broker NACK proof. Unknown is
proved both by a real endpoint/channel failure and by a test-only barrier after
real confirmation. The disposable sink is not A's Trip consumer and does not
prove consumer ACK, receipts, deduplication or downstream business effects.

All five supported event shapes have semantic transport comparisons against
the original stored JSON. DriverAvailable/DriverOffline use explicitly lineaged
transactional transport fixtures: their actual current API writers lack
correlation and remain excluded. No online/offline authority rewrite or guessed
lineage is included. Payload field names, JSON types and values are preserved;
wire whitespace/byte identity is not promised. Stored EnvelopeJson is unchanged.

Eligibility scans at most 100 due rows (default 64), under row locks and with
pure local validation, before consuming attempts. It leases at most one row,
commits, then performs network I/O. A rotating UUID cursor wraps rather than
repeatedly inspecting only the first incompatible page. Invalid work stays
durably pending and visible through bounded status/count diagnostics. There is
no new state, migration, durable hold, redrive or production backlog SLA.

Only Confirmed attempts SENT through the original worker/token/expiry SQL CAS.
Unknown and cancellation retain the lease; reclaim may duplicate the original
MessageId. Known negative outcomes use existing retry/park policy. Before
publishing, the relay checks its remaining lease margin. Local synchronized
clock assumptions do not establish multi-host production readiness.

The shared API has no IsOpen; B abandons and recreates its own publisher and
connection after uncertainty/negative outcomes, with finite deadlines/backoff.
No C code, Payment worker or stacked PR was copied. The linked B source contains
only transport/options/health; each service compiles it locally and uses only
its own DbContext and store.

Activation defaults off. Execution requires the exact test environment,
explicit local endpoint/credentials, disposable named vhost/exchange, exact
sink key and explicit owned-event approval. No default credentials or topology
declarations exist in the adapter. Disabled mode registers no relay transport
or worker and retains normal readiness. Enabled degradation stays visible in
readiness and logs; unexpected worker failures stop the host.

Remaining dependencies: A's DriverReservationReleased and MatchingFailed
consumers; truthful legacy missing-round/correlation policy; approved C
production routing and channel recovery convention; actual connected consumer
receipts/effects; service-specific production credentials/permissions,
monitoring and explicit activation. No A/C item is marked complete.

## Build corrections retained externally

Initial red TRX records remain under `D:/w9-relay-artifacts/focused/`.
Fixture corrections: supported durable disposable queue, identity-filtered
authority reads, parent Matching round and startup settings through UseSetting.
An actual enabled-host test exposed a disposed scoped EF-options dependency;
both new registrations now create standalone options from their own connection.
The host test was retained and passes. A final health review retains known
degradation across empty polls. No historical test or assertion was weakened.

The cook simplification pass inspected the assigned sources and made no edits.
This build review does not replace the requested fresh independent review.
No commit, push, PR, merge, rebase, reset, clean, stash or Git config mutation
is authorized. Preserve W9, W8, W7, main and all previous evidence unchanged.

## Exact B-owned inventory

All 25 changed paths are listed below. No A Trip, C BuildingBlocks/topology,
D Android, migration, or historical test/evidence path is modified.

| Path | Reason and ownership |
|---|---|
| [backend/src/Services/Driver/Driver.csproj](../../../backend/src/Services/Driver/Driver.csproj) | B: compile transport/options/health source locally; no dependency on another service database |
| [backend/src/Services/Driver/Infrastructure/Persistence/DriverOutboxStore.cs](../../../backend/src/Services/Driver/Infrastructure/Persistence/DriverOutboxStore.cs) | B: add locked eligibility claim; keep original claim/settlement unchanged |
| [backend/src/Services/Driver/Messaging/DriverOutboxRelay.cs](../../../backend/src/Services/Driver/Messaging/DriverOutboxRelay.cs) | B: original-envelope publication and fenced settlement |
| [backend/src/Services/Driver/Messaging/DriverOutboxWorker.cs](../../../backend/src/Services/Driver/Messaging/DriverOutboxWorker.cs) | B: disabled registration, bounded worker and owned database options |
| [backend/src/Services/Driver/Messaging/DriverRelayEligibility.cs](../../../backend/src/Services/Driver/Messaging/DriverRelayEligibility.cs) | B: stored envelope/source identity and approved-event gate |
| [backend/src/Services/Driver/Messaging/README.md](../../../backend/src/Services/Driver/Messaging/README.md) | B: owning service documentation for test relay and production dependencies |
| [backend/src/Services/Driver/Program.cs](../../../backend/src/Services/Driver/Program.cs) | B: opt-in isolated registration and conditional degraded readiness |
| [backend/src/Services/Driver/README.md](../../../backend/src/Services/Driver/README.md) | B: owning service documentation for test relay and production dependencies |
| [backend/src/Services/DriverMatchingRelay/IsolatedRelayHealth.cs](../../../backend/src/Services/DriverMatchingRelay/IsolatedRelayHealth.cs) | B: bounded status-only readiness diagnostics |
| [backend/src/Services/DriverMatchingRelay/IsolatedRelayOptions.cs](../../../backend/src/Services/DriverMatchingRelay/IsolatedRelayOptions.cs) | B: explicit disposable test configuration and deadline validation |
| [backend/src/Services/DriverMatchingRelay/IsolatedRelayPublisher.cs](../../../backend/src/Services/DriverMatchingRelay/IsolatedRelayPublisher.cs) | B: adapter around unchanged C ConfirmedPublisher; bounded connection recovery |
| [backend/src/Services/Matching/Infrastructure/Persistence/MatchingOutboxStore.cs](../../../backend/src/Services/Matching/Infrastructure/Persistence/MatchingOutboxStore.cs) | B: add locked eligibility claim; keep original claim/settlement unchanged |
| [backend/src/Services/Matching/Matching.csproj](../../../backend/src/Services/Matching/Matching.csproj) | B: compile transport/options/health source locally; no dependency on another service database |
| [backend/src/Services/Matching/Messaging/MatchingOutboxRelay.cs](../../../backend/src/Services/Matching/Messaging/MatchingOutboxRelay.cs) | B: original-envelope publication and fenced settlement |
| [backend/src/Services/Matching/Messaging/MatchingOutboxWorker.cs](../../../backend/src/Services/Matching/Messaging/MatchingOutboxWorker.cs) | B: disabled registration, bounded worker and owned database options |
| [backend/src/Services/Matching/Messaging/MatchingRelayEligibility.cs](../../../backend/src/Services/Matching/Messaging/MatchingRelayEligibility.cs) | B: stored envelope/source identity and approved-event gate |
| [backend/src/Services/Matching/Messaging/README.md](../../../backend/src/Services/Matching/Messaging/README.md) | B: owning service documentation for test relay and production dependencies |
| [backend/src/Services/Matching/Program.cs](../../../backend/src/Services/Matching/Program.cs) | B: opt-in isolated registration and conditional degraded readiness |
| [backend/src/Services/Matching/README.md](../../../backend/src/Services/Matching/README.md) | B: owning service documentation for test relay and production dependencies |
| [backend/tests/DriverMatching.Integration/BoundedRelayBrokerTests.cs](../../../backend/tests/DriverMatching.Integration/BoundedRelayBrokerTests.cs) | B: isolated real broker/authority, failure, activation and lineage proofs |
| [backend/tests/DriverMatching.Integration/MatchingRelayBrokerTests.cs](../../../backend/tests/DriverMatching.Integration/MatchingRelayBrokerTests.cs) | B: isolated real broker/authority, failure, activation and lineage proofs |
| [backend/tests/DriverMatching.Integration/RelayBrokerFixture.cs](../../../backend/tests/DriverMatching.Integration/RelayBrokerFixture.cs) | B: isolated real broker/authority, failure, activation and lineage proofs |
| [backend/tests/DriverMatching.Integration/RelayEligibilityTests.cs](../../../backend/tests/DriverMatching.Integration/RelayEligibilityTests.cs) | B: isolated real broker/authority, failure, activation and lineage proofs |
| [evidence/member-b/w09-bounded-relay/README.md](../../../evidence/member-b/w09-bounded-relay/README.md) | B: new build summary; historical artifacts unchanged |
| [plans/20261023-b-w09-bounded-relay/plan.md](../../../plans/20261023-b-w09-bounded-relay/plan.md) | B: bounded execution and acceptance record |

The first full attempt under `D:/w9-relay-artifacts/final/` was deliberately
stopped after Messaging/Security passed: final review removed a test assertion
that would print the received fixture body on failure. Its partial source and
results remain unchanged. Both final full runs restart from the new exact export
under `final-verified/`; no partial total is reused.

## AMQP correlation compatibility repair

The second partial full attempt (`final-verified/`) was stopped for a concrete
transport mismatch: the accepted writers can store correlation that exceeds
the pinned RabbitMQ short-string property. Two red real-broker cases reproduced
ArgumentException from BasicProperties/UTF8 serialization after the naive relay
had already claimed. Both service eligibility gates now reject correlation over
255 UTF-8 bytes before leasing, without truncation or immutable-field edits.
ASCII and Unicode 255-byte positive-boundary tests and overlength Driver/Matching
no-attempt tests are included in the final 50-case relay inventory. Red evidence
is `focused/transport-correlation-red.trx` outside Git. The actual pinned client
[sources](https://github.com/rabbitmq/rabbitmq-dotnet-client/blob/v7.2.1/projects/RabbitMQ.Client/Impl/WireFormatting.Write.cs)
and real shared publisher establish this boundary. Both final full runs must
restart under `final-complete/`; no partial count is reused.

## Final exact-source validation

Tested staged tree: `af0893afc7215c3af0f6101295b0f1d219b89ed1`.
The final staged tree is recorded externally in `final-provenance.json` to
avoid a self-referential tree hash. The tested-to-final delta contains only
this evidence summary and the B relay plan; source/tests/project inputs match.

| Project | Run 1 passed | Run 2 passed | Failed / skipped in each |
|---|---:|---:|---:|
| Messaging.Tests | 42 | 42 | 0 / 0 |
| Security.Tests | 13 | 13 | 0 / 0 |
| Driver.Tests | 297 | 297 | 0 / 0 |
| DriverMatching.Integration | 113 | 113 | 0 / 0 |
| Gateway.Tests | 2 | 2 | 0 / 0 |
| Identity.Tests | 2 | 2 | 0 / 0 |
| Matching.Tests | 290 | 290 | 0 / 0 |
| Notification.Tests | 3 | 3 | 0 / 0 |
| Payment.Tests | 102 | 102 | 0 / 0 |
| Trip.Tests | 262 | 262 | 0 / 0 |
| **Total** | **1126** | **1126** | **0 / 0** |

Official pinned SDK: 10.0.402, runtime 10.0.13; digest is in the provenance.
Release build passed with zero errors and six warnings in unchanged tests.
All 10 discovered projects ran twice without filters or rebuild/restore. The
old precompiled request consumer passed twice with the new Driver assembly.
All 20 per-project TRX files were parsed against individual result rows and
all negative counters; CSV case identities and per-project counters are retained.
Historical and new-case retention is identity-based, not inferred from totals.

All 3,848 Release DLL hashes match after both runs. All 683 exported files still
match their SHA-256 and Git blobs. Raw export bypassed Windows newline filters;
an independent external index reconstructs the path/mode/blob tree exactly.
On NTFS, executable modes are preserved as Git metadata, not claimed as Unix
filesystem permission bits. The final staged tree is reconstructed separately.
The final delta and stage-zero index are retained alongside source/assembly
manifests, timestamps, image identities, SDK capture and ABI consumer hashes.

Original ClaimAsync/SettleAsync bodies, historical tests, migrations, accepted
authority and ABI fixes remain unchanged. The final preservation/link/secret
checks passed. W9/W8/W7 remain clean at their original heads; main and every
existing ref remain unchanged. The relay branch is local only, with 25 staged
paths, no unstaged/untracked source, and no new commit/push/PR/merge/rebase.

All owned SDK/Testcontainers have exited. Docker Desktop was initially stopped;
starting it resumed the user's preexisting local stack, which was preserved.
The engine remains available for those existing containers; no test container
or relay dev server is left running. No live production broker was used.
