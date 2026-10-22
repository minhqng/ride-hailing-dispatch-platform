# Bounded Outbox core repair

Scope: only the three independently reproduced findings F01/F02/F03, associated
regressions, source-bound validation and evidence. No S5/S7/W10, store replacement,
event-taxonomy change, production activation or unrelated service edit.

Verdict: `READY_FOR_INDEPENDENT_W9_CORE_REREVIEW`.
Next action: `START_FRESH_INDEPENDENT_W9_CORE_REREVIEW`.

## Frozen baseline and retained evidence

Worktree `D:/ride-hailing-dispatch-W9`, branch
`feature/B-W09-driver-matching-outbox`, HEAD
`5db76474d0b757b4e4484c47e6f5e809bca9cad1`, HEAD tree
`5a5911750cfc87b44bd455731a38d4ed48e8e45d`.
The reviewed staged tree was exactly
`b6ee0214b12aeaf97744a4ae00de9a788647e419`, with 33 paths changed from HEAD,
662 stage-zero entries and zero unstaged/untracked/unmerged entries or active
merge. Every worktree file matched its indexed blob before edits. The logical
index SHA-256 also matched the reviewer record:
`f2624701a3664e56c6aa3a1fd29a13fbfcacdc8ab91c27d515755422ac900d14`.

Original review artifacts remain at `D:/w9-independent-review-20261022/` and
historical Build artifacts at `D:/w9-outbox-artifacts/`. All repair output uses
the separate `D:/w9-core-repair-20261022/` root. Its
`historical-preservation.json` records 2,184 historical source/evidence files
(excluding transient bin/obj/tool installations) for before/after hashing.
No historical output, reviewer source, TRX or report is overwritten.

The old tested tree `367f70aab3f1e8583e1cd4685903d5cc31e42e7f` and historical
`1060 passed ×2` are retained as history, not repair validation.

## Original RED

Read the complete findings and original reproductions before modifying production
source. The exact reviewed index was exported to disposable `red/source/`; only
copies of the reviewer probe files were added there. The copied probes produced:

| Finding | Reproduced durable effect | New RED evidence |
|---|---|---|
| F01, HIGH | Actual GoOffline returned WentOffline/version 1; Down succeeded and driver_outbox vanished | red/Driver-red.log; red/results/Driver-red.trx |
| F02, HIGH | Actual ClaimAsync committed LEASED/attempt 1; Down succeeded and delivery columns vanished | red/Matching-red.log; red/results/Matching-red.trx |
| F03, MEDIUM | Original four-argument constructors and four-output Deconstruct signatures absent | Same Driver TRX; abi/reviewed-execution-red.log |

The RED filters also selected existing tests whose names contain Independent:
Driver 2 failed / 1 passed; Matching 1 failed / 3 passed; zero skips. The three
failed identities match the findings, rather than a build/container/harness
failure. Reviewer RED remains independently retained in its original folder.

## Migration synchronization and snapshot boundary

Only Down bodies changed; Up/schema/model snapshots and existing data guards are
unchanged. Each lock is a separate `MigrationBuilder.Sql` operation, followed by
the existing guard operation, then destructive DDL. None suppresses transactions.

| Migration | ACCESS EXCLUSIVE acquisition order | Reason |
|---|---|---|
| AddDriverOutbox | drivers → driver_reservation_history → driver_outbox | Driver commands first acquire a drivers table/row lock, then history/intent locks. Draining drivers first avoids holding history/outbox while waiting for a writer that already owns drivers. |
| AddMatchingOutboxDelivery | matching_outbox | Claims and settlements use this table; no unrelated workflow tables need exclusion. |

Driver reservation advisory locks remain untouched. Reserve acquires its advisory
lock before drivers, and reads/writes decisions after drivers; Down never needs
that advisory lock or driver_reservation_decisions. Release and lifecycle writers
also reach drivers before history/outbox. Outbox-only delivery writes have no
reverse dependency on drivers/history. A lineage-only writer is independently
drained at the history lock. This is the supported writer lock graph, not a claim
about arbitrary external SQL that deliberately acquires tables in reverse order.

The probes assert the actual ordered SQL commands, same non-null transaction,
Npgsql transaction isolation and `SHOW transaction_isolation = read committed`.
Before guard execution they inspect pg_locks through that same session and
require all exclusion locks granted. A writer-first test observes the pending
AccessExclusiveLock and its exact blocker PID before releasing writer commit;
the guard must not have been entered. Migration-first tests pause before the
guard with every exclusion lock already granted, then observe blocked real
writers before allowing guard/DDL/commit.

At Read Committed, the separate post-lock guard command sees writers that
committed while lock acquisition waited. The locks then prevent new incompatible
writes until migration commit/rollback. These are PostgreSQL's documented
[lock compatibility/lifetime](https://www.postgresql.org/docs/18/explicit-locking.html)
and [per-command Read Committed snapshots](https://www.postgresql.org/docs/18/transaction-iso.html),
verified with the installed EF/Npgsql execution path on PostgreSQL 18.6.

Writer-first now commits the exact state/intent or delivery metadata, and Down
rejects without changing schema/history. If compatible Down wins first, later W9
writers receive an observable schema failure and cannot commit partial state or
delivery accounting. This is defensive rollback fencing, not unrestricted
zero-downtime downgrade of running W9 binaries; writers should still be drained
operationally. Populated Outbox, non-null lineage and processed delivery guards
remain intact.

## Request ABI repair

Restored the original four-field positional Reserve/Release primary records.
ReleaseReason retains its optional null default. Generated four-output Deconstruct
methods and exact old CLR constructors therefore exist again. Lineage is a
nullable init-only property with an explicit five-argument overload preserving
the current W9 call sites. Existing properties, argument order, record equality
and clone semantics remain; lineage still does not participate in identity fences.

`DriverRequestAbiCompatibilityTests` checks exact reflection signatures and
optional metadata, invokes the old constructors, compiles/executes four-output
deconstruction and three-argument Release syntax, and checks five-argument/init
lineage, equality and with-clone behavior. Existing first-success/replay tests
continue to check frozen history and stable event identities.

For executable binary proof, both baseline request sources were extracted from
HEAD into `abi/baseline/`, compiled as Driver.dll, and used to compile
OldConsumer.dll. That consumer constructs/deconstructs both old requests, including
the optional ReleaseReason call. It succeeds against the baseline assembly,
fails with MissingMethodException against the reviewed W9 DLL, and succeeds
against the repaired Driver DLL. The consumer itself is never recompiled after
the baseline build; retained SHA-256 hashes tie all executions to the same binary.
Final verification also runs it against the exact tested Release Driver DLL.

## Focused matrix and durable oracles

All tests below use real PostgreSQL 18.6 Testcontainers and actual EF IMigrator.
Matching terminal setup also uses real Redis and the unchanged W8 terminal service.
No arbitrary sleep establishes an interleaving; timeouts only bound barriers.

| Requirement | Test identity and assertions |
|---|---|
| D-01/D-02/D-03 | DriverOutboxDowngradeConcurrencyTests.CommittedAuthoritativeWriterForcesPostLockGuardRejection: Offline, Reserve null/non-null lineage, Release; actual writer commits while Down waits before guard; fresh context verifies state/version/exact D/T/R/history/intent and catalog/history unchanged. |
| D-04/D-06 | DowngradeFirstPreventsLaterWriterFromCommittingWithoutItsIntent: Offline/Reserve/Release wait on migration-held drivers lock; schema failure rolls back all business/history mutations; safe Down/Up retains pre-W9 rows and restores identical catalog. |
| D-02 lineage boundary | ConcurrentLineageOnlyCommitCannotBeErasedByHistoryColumnDowngrade: history-only uncommitted lineage blocks Down at history; after commit, guard rejection retains lineage and original ownership, with no invented Outbox row. |
| D-05/D-07 | Existing populated and lineage-only guards plus each new rejection case; fresh connection catalog compares constraints, indexes, immutable triggers and full EF migration IDs; exact rows inspected after rollback. |
| M-01/M-05 | MatchingOutboxDowngradeConcurrencyTests.CommittedClaimCannotLoseItsLeaseOrAttemptToDowngrade: LEASED/1, exact worker/token/expiry retained; stale settlement rejected; original envelope/result and round/stage/attempt/catalog/history unchanged. |
| M-02/M-05 | CommittedSettlementCannotLoseDeliveryEvidenceToDowngrade: real settlement SQL paused after row update by PostgreSQL advisory-lock trigger, before implicit commit; SENT, RETRY_WAIT and PARKED outcomes preserved after rejected Down. |
| M-03/M-04 | DowngradeFirstRejectsBlockedClaimAndStaleSettlementWithoutResettingAnAttempt: migration holds lock first over original PENDING/0 row; blocked claim/stale settlement fail, old identity/envelope/result survive Down/Up with no successful attempt discarded. |
| F03 | Three DriverRequestAbiCompatibilityTests plus unchanged-binary consumer proof above. |

Initial focused repair result: Driver/ABI 11 passed; Matching 5 passed; zero
failed/skipped. The cook-required simplification pass reviewed only the five new
test files, made no edits and reported no concrete concern. Broader focused
W8/W9 regression and exact-source complete run results follow below.

## Preservation and remaining gates

The four Driver event types, post-transition versions, D/T/R identity,
permanent negatives, advisory/row-lock order, state/history/intent atomicity,
stored envelope/MessageId, W8 NO_DRIVER writer, delivery state/budget/lease CAS,
Redis postcommit timeout repair and Redis ordering/freshness guards are unchanged.
No production worker, publisher, route, topology, consumer, credential or runtime
supervision is added. Shared RabbitMQ, Trip/Payment production and Android are
untouched by this repair.

The independent review's existing production gates remain: release-name mismatch,
absent legacy correlation/round, absent MatchingFailed handling, joint wire and
routing agreement, authenticated transport, supervised relay/positive confirms,
connected consumer deduplication, projection bootstrap/convergence and actual
offer/progress delivery. Release correlation still follows the reviewed code's
supplied-command value with original-context fallback; this convention remains
a wire-contract decision, not a scope-expanded change in this repair.

## Repair verification and source provenance

Broader focused safety selection: Driver 62, Matching 63 and Integration 47 passed,
zero failed/skipped (`safety/*.trx`). Initial new-repair selection: 11 Driver/ABI
and 5 Matching cases passed (`focused/*.trx`). No inconclusive repair attempt.

The complete repaired index was staged, exported fresh, and all 668 exported
file bytes checked against indexed Git blobs before build. Tested staged tree:
`784c808d3688344f99bbb89ea1f2ee9c68821685`.
Source manifest SHA-256: `d53d1f002dd9c7a19b75bafc9ce6b45418f2ecbb5aab306ae6e6dbf8e666afb3`.

Official .NET SDK image: `mcr.microsoft.com/dotnet/sdk@sha256:0d99ebf1ccad15037b5c98c9fe8979d6b8dbac23812feae2277a0b277b5c5ffa`.
Installed SDK 10.0.402/runtime 10.0.13. Release solution build passed: 0 errors,
6 existing warnings in unchanged Trip/Matching tests. Secret scan passed against
the staged Git worktree. Full tests use --no-build --no-restore and no filter.

| Project | Run 1 passed | Run 2 passed | Failed / skipped, each run |
|---|---:|---:|---|
| Messaging.Tests | 42 | 42 | 0 / 0 |
| Security.Tests | 13 | 13 | 0 / 0 |
| Driver.Tests | 297 | 297 | 0 / 0 |
| DriverMatching.Integration | 63 | 63 | 0 / 0 |
| Gateway.Tests | 2 | 2 | 0 / 0 |
| Identity.Tests | 2 | 2 | 0 / 0 |
| Matching.Tests | 290 | 290 | 0 / 0 |
| Notification.Tests | 3 | 3 | 0 / 0 |
| Payment.Tests | 102 | 102 | 0 / 0 |
| Trip.Tests | 262 | 262 | 0 / 0 |
| **Total** | **1076** | **1076** | **0 / 0** |

Actual UnitTestResult rows and TRX counters agree for every project. Both runs
completed; all 40 critical methods/60 cases passed in each. Historical identity
comparison retains every one of the 1,060 original cases in both runs, plus all
16 new cases (Driver concurrency 8, request ABI 3, Matching concurrency 5).
The same pre-W9 OldConsumer.dll ran successfully against this exact Release
Driver.dll in each run; consumer hashes match the frozen baseline-built binary.

All 668 source hashes and all Release DLL hashes are rechecked after testing.
Only this report and README receive results after the tested export. The exact
final staged tree, per-path mode/blob/SHA-256 inventory, and full evidence-only
tested-to-final patch are recorded externally in `final/final-provenance.json`,
`final/final-source-manifest.json`, `final/final-index-stage-zero.txt` and
`final/tested-to-final.patch`. The report does not embed its own tree hash.

New artifact root: `D:/w9-core-repair-20261022/`. Review entry points:
`red/verified-red-findings.json`, `abi/reviewed-execution-red.log`,
`final/run-{1,2}/*.trx`, `final/trx-summary.json`, `final/critical-coverage.json`,
`final/historical-test-retention.json`, `final/assemblies-before.sha256`,
`final/assembly-recheck.txt`, `final/abi-consumer-hashes.txt`,
`final/run-{1,2}/old-consumer.log` and `repair-self-review.md`.

Controller review of the bounded delta found no actionable additional issue;
it does not replace the next independent review. Original reviewer artifacts,
historical Build source/logs/TRX and its earlier partial failure remain retained.
Final reconciliation verifies the historical preservation manifest, unchanged
HEAD/main/W8/W7, clean unstaged/untracked/unmerged state and exact final index.

## Exact repair file scope

Relative to the 33-path reviewed candidate, only these 11 paths change:

- `backend/src/Services/Driver/Application/ReserveDriverRequest.cs`
- `backend/src/Services/Driver/Application/ReleaseDriverRequest.cs`
- `backend/src/Services/Driver/Infrastructure/Persistence/Migrations/20261022020721_AddDriverOutbox.cs`
- `backend/src/Services/Matching/Infrastructure/Persistence/Migrations/20261022020732_AddMatchingOutboxDelivery.cs`
- `backend/tests/Driver.Tests/DriverOutboxDowngradeConcurrencyTests.cs`
- `backend/tests/Driver.Tests/DriverRequestAbiCompatibilityTests.cs`
- `backend/tests/Driver.Tests/MigrationConcurrencyProbe.cs`
- `backend/tests/Matching.Tests/MatchingOutboxDowngradeConcurrencyTests.cs`
- `backend/tests/Matching.Tests/MigrationConcurrencyProbe.cs`
- `evidence/member-b/w09-driver-outbox/README.md`
- `evidence/member-b/w09-driver-outbox/repair-report.md`


All changes remain staged/uncommitted at completion. No branch, main/W8 update,
reset, clean, stash, commit, push, PR, merge, rebase, history rewrite or Git
configuration change is authorized. Future author and committer remain
`fried_toofuu <nghoangkhanh67@gmail.com>` only after separate authorization.
