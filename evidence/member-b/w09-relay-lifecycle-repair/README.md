# B relay lifecycle repair evidence

Reviewed baseline: `37406d3951a48ac6d640beea11e522e98ad927f8`, 25 staged paths,
683 stage-zero entries, clean working tree at HEAD
`dffe4f30f9be7cd53ab7bca32471c3b841900a1f`. Branch remains
`feature/B-W09-contract-bounded-relay`. No commit or publication is authorized.

External repair evidence: `D:/w9-relay-lifecycle-repair-20261023/`.
Original Build and independent-review evidence directories are unchanged.
`original/` reconstructs the reviewed tree from raw Git blobs and logical modes;
the independent probes are copied separately into that disposable export and
identified by hashes. No checkout newline filtering is used.

The unchanged independent shutdown assertion reproduced RED: StopAsync returned
after **3.004 seconds**, ExecuteTask incomplete. The unchanged diagnostic observed
**8.857 seconds** after lost ACK and **7.001 seconds** cancellation-to-disposal.
Evidence: `independent-shutdown.log`, `results/independent-shutdown.trx`,
`wire-diagnostic.log`, `results/wire-diagnostic.trx` in the repair directory.
These are measured faults, not universal transport upper bounds.

Root cause: B's previous publisher held its gate through connection abort and
multiple disposals without a total lifetime contract. DisposeAsync separately
waited on that gate. RabbitMQ 7.2.1 clamps the requested one-second abort to five
seconds and suppresses caller cancellation while closing an open connection;
its channel/socket disposal also has waits not governed by the publication token.
Base BackgroundService.StopAsync suppresses cancellation of its wait, so return
did not prove worker termination. Shared C code is unchanged.

Four production paths change relative to the reviewed tree:

| Path | Necessity |
|---|---|
| DriverMatchingRelay/IsolatedRelayPublisher.cs | single disposal task, permanent close to publication, cancellable active attempt, serialized owned retirement, propagated cleanup errors and observable actual tasks/status |
| DriverMatchingRelay/IsolatedRelayOptions.cs | cleanup/stop budget validation alongside existing lease, settlement and positive backoff rules |
| Driver/Messaging/DriverOutboxWorker.cs | ExecuteTask includes transport disposal; incomplete stop throws; enabled-only host drain budget |
| Matching/Messaging/MatchingOutboxWorker.cs | same lifecycle invariant through Matching's actual independent registration |

Paths above are relative to `backend/src/Services/`. No relay/store/eligibility,
business authority, migrations, shared messaging, Trip, Android or production
topology is changed by this repair. Existing 1,126 test identities must be retained.

The [lifetime contract](../../../backend/src/Services/DriverMatchingRelay/README.md)
distinguishes cooperative publish cancellation, monitored retirement and host drain.
Defaults: publish 5, cleanup 15, settlement 3, stop 30 seconds; test publication 2,
lease 15, cleanup 15, settlement 2, stop 30. Cleanup validation reserves
`5 + 2 * PublishSeconds`; stop reserves publish + cleanup + settlement + 2.
Uncancellable client internals are explicitly not a mathematically enforced bound.
An overrun remains awaited and owned, blocks replacement, reports degradation and
cannot become successful graceful completion. No fire-and-forget task or Task.Run
wrapper is introduced. Every cleanup step is attempted; failures propagate.

| Required scenario | Permanent proof |
|---|---|
| L01 real ACK withheld, TCP open, same-ID replay | RelayLifecycleTests.LostRealAckOrConnectionRetiresBeforeSameIdentityReplay(false) |
| L02 cancellation / concurrent disposal | CancellationAndConcurrentDisposalShareOneOwnedDrain |
| L03 Driver sufficient host stop | ActualHostsStopTruthfullyDuringWithheldAck(false, false) |
| L04 Matching sufficient host stop | ActualHostsStopTruthfullyDuringWithheldAck(true, false) |
| L05 insufficient external stop, eventual completion | preceding theory's two insufficient=true cases |
| L06 actual worker process killed before SENT | ProcessDeathBeforeConfirmRetainsOriginalDurableIntent |
| L07 old cleanup completes after reclaim | LateRetirementCannotSettleReclaimedLease |
| L08 real channel-only 404 and replacement | unchanged BoundedRelayBrokerTests.RealChannelNotFoundFailureRecreatesPublisherAndReplaysOriginalIdentity |
| L09 connection loss after real broker ACK | LostRealAckOrConnectionRetiresBeforeSameIdentityReplay(true) |
| L10 disabled hosts / no claim | unchanged DisabledBothHostsRegisterNoRelayEvenWithExistingBrokerSettings |

Critical new transport cases use actual shared ConfirmedPublisher, real PG/RabbitMQ,
B adapter/worker and a TCP proxy inspecting real Basic.Ack frames. Existing controlled
NACK/after-confirm seams are not presented as these wire-fault proofs. Successful
actual-host stop asserts ExecuteTask and transport tasks complete. Short stop must
fail truthfully and eventual cleanup is awaited. Reclaim preserves EnvelopeJson,
MessageId, duplicate transport body identity, attempt count and original stale-token CAS.

Validation history: initial 11 lifecycle cases passed; stronger actual-host
probes exposed a test lookup after TestServer provider disposal. The failed TRX is
retained under `verified/`; references are now captured before stopping the host.
No existing test assertion was changed. The four corrected actual-host cases pass:
sufficient stop takes Driver 7.008 / Matching 7.001 seconds with execution complete;
three-second external stop reports failure with execution incomplete, then cleanup
finishes. A disposable mutation removing single-disposal ownership fails the
concurrent-disposal assertion (`mutation/results/ownership-mutation.trx`).
The scoped simplifier reviewed the repair and made no edits or concrete findings.

## Final frozen-source validation

Verdict: `B_W09_RELAY_LIFECYCLE_REPAIR_READY_FOR_REREVIEW`.
Next action: `START_FRESH_INDEPENDENT_B_W09_RELAY_REREVIEW`.

Tested tree: `c8c28d7f2ee8aab102a319408e693b3c446956c2`; 688 stage-zero entries,
30 changed paths against W9 HEAD. The final tree is recorded externally to avoid
self-reference. Tested-to-final differences contain only this report and the repair
plan. Production, tests, project/config inputs and all 688 tested file hashes remain
unchanged in the frozen export. Raw source SHA-256, Git blob/mode identities and
independent reconstructed trees are retained in `final-complete/`.

All **61 focused relay cases** pass. The 11 new cases comprise nine real transport
lifecycle cases and two invalid-budget cases. Frozen-source actual-host timings:
Driver sufficient stop **7.005s**, Matching **7.002s**, execution and actual disposal
tasks complete; insufficient Driver **3.004s**, Matching **3.013s**, explicit failure,
execution incomplete at return and eventually completed. Lost ACK completes after
**8.844s** under the documented total lifetime contract, never falsely SENT.
None of these measurements is a universal upper bound. The client also has a
five-second server-originated channel-disposal wait, and uncancellable writer/pipe
completion; the cleanup monitor owns and awaits those operations as documented.

| Backend project | Run 1 passed | Run 2 passed | Failed / skipped each |
|---|---:|---:|---:|
| Messaging.Tests | 42 | 42 | 0 / 0 |
| Security.Tests | 13 | 13 | 0 / 0 |
| Driver.Tests | 297 | 297 | 0 / 0 |
| DriverMatching.Integration | 124 | 124 | 0 / 0 |
| Gateway.Tests | 2 | 2 | 0 / 0 |
| Identity.Tests | 2 | 2 | 0 / 0 |
| Matching.Tests | 290 | 290 | 0 / 0 |
| Notification.Tests | 3 | 3 | 0 / 0 |
| Payment.Tests | 102 | 102 | 0 / 0 |
| Trip.Tests | 262 | 262 | 0 / 0 |
| **Total** | **1137** | **1137** | **0 / 0** |

All ten discovered projects run unfiltered twice from the exact new export. The
20 TRX files are checked against individual result rows and negative counters.
Identity comparison retains every previous 1,126 case, including all original 50
relay cases; the two new full-run identity sets match. UTF-8 CSV inventories and
separate 17-case critical regression inventories are retained. F01/F02 migration
interleavings, F03 request ABI and RedisTimeout-after-commit all pass. The unchanged
old compiled ABI consumer passes twice with the rebuilt Driver assembly.

Official pinned SDK 10.0.402 / runtime 10.0.13: Release build succeeds with zero
errors and six warnings in unchanged tests. All **3,848 DLL hashes** match after
the focused check and both full runs. Source manifest, assembly manifest/timestamps,
SDK/image identities, ABI hashes, TRX/logs, control audit, source preservation review
and final reconstruction are external. The original RED and mutation failures are
expected controls; earlier test-fixture failures remain available and are not
counted as green runs. No old PASS file is reused as repaired-source validation.

The repair changes only four production files. All other 676 reviewed original
blobs remain identical, including stores/CAS, eligibility, migrations, business
authority, shared messaging, Android and prior test source. Original W7/W8/W9
worktrees and refs remain unchanged. No commit/push/PR, merge/rebase/reset/clean/stash
or Git configuration mutation occurred. The candidate remains fully staged and
uncommitted. Only owned disposable test infrastructure was used; the user's
existing business stack was preserved.

Remaining dependencies: A Trip consumers/receipts, C production routing/recovery
conventions, legacy missing lineage policy, production credentials/operations and
explicit activation. None is completed here. Rollback disables the isolated relay;
durable intents/leases and original schema remain available for recovery.
