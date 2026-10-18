# Member B W7 U2 — bounded reservation reconciliation

## Scope and authority

Implements S1–S7 only: Matching-owned typed Driver port, durable finalization,
bounded reserve/reconciliation, candidate permission gate, deterministic real
PostgreSQL fault tests and source-bound evidence. No migration was necessary.
Canon: `docs/00` > `01` > `02` > `03` > `04` > `05B/05D` > implementation.
The authorized build request supplies the corrected execution contract. No prior
U2 plan file exists in the checkpoint's tracked tree or this worktree; no new
planning-only cycle or scope expansion was performed.

Frozen baseline: branch `feature/B-W07-reconciliation-fencing`, HEAD
`4360e2f5ac5f8908919b25e1e615afe4ac38f67f`, tree
`9f92649162ffc43236e4d5f9dbb8f53927e359d5`. Initial index: 563 stage-zero
entries, identical to HEAD, clean worktree/index, no merge. Remote W7 was checked
with `git ls-remote` and matched. Existing isolated worktree was reused.

## Dependency inspection (read-only Git objects)

Fetched only PR head objects with `git fetch --no-tags --no-write-fetch-head`;
no checkout, branch, main, PR or remote-tracking branch was changed.

| PR | Current head | Reusable contract and external gate |
|---|---|---|
| A #37 | `ec4f7cce1d4a05efcd1dfd353f51ee186e32c58c` | `CancelTripHandler`: version/row-fenced cancellation; durable `TripCleanupStore` exact ReleaseReservation obligations. Authoritative cancellation/epoch port and cleanup executor still require integration. |
| A #38 | `3d6bc8f852a4957f62da6e542d61fa1c87a0cd60` | `TripMessageHandler`, proposed `TripIntegrationFact`, durable receipts, source-version guard, progressive projection and late-reservation cleanup. W8 consumer is not imported. |
| C #39 | `604f23f6fbc94fad598c1474ad043dbeec054bfa` | `ManualAckConsumer`, durable-handler-before-ACK contract and faultpoints. Matching has no consumer/inbox integration in this slice. |
| C #40 | `2d2b9092be4d0f1e9781332a74e8bbbfccc5d06f` | `ConfirmedPublisher` outcomes Confirmed/Nacked/Unroutable/Unknown; `OutboxDispatch.ConfirmAsync` allows sent-mark only after positive confirm. No Matching outbox relay exists. |
| C #41 | `2c95cf279554dc865c71f6d2708fa46960df06f8` | Notification/device registration work; inspected Driver Program/DriverEndpoints still expose state, go-online, go-offline and location, with no authenticated internal reserve/query route. Service-to-service auth remains missing. |

No drift from the supplied observed SHAs for #37/#38/#41. No observed SHA was
supplied for #39/#40. These stacked heads are not integrated W7 source/test
baselines. Their new handlers, cleanup implementation and reliability runtime
are absent from W7; only the earlier shared envelope/topology/trace primitives
are already present. `MessageEnvelopeV1.cs` has the same Git blob
`b1d862bd0f707b922c78d1c5eb45a3ddc179a79e` at W7, A #38 and C #41.

## Implementation and transaction boundaries

Production files under `backend/src/Services/Matching/`:

- `Application/IDriverReservationAuthority.cs`: exact original ClaimedAttempt
  (T/round/ordinal/D/R/observedVersion), typed query/reserve reply variants.
- `Application/ICandidateStartGate.cs`: Trip-owned permission port, explicit
  Permitted/NotPermitted/Unknown. Matching never reads Trip's database.
- `Application/ReservationEvidence.cs`: internal evidence mapping and observable
  execution outcomes. There is no public caller-supplied success finalizer.
- `Application/MatchingReservationExecutionService.cs`: explicit bounded Start
  and Reconcile application operations, existing U1 claim and three-phase flow.
- `Infrastructure/UnavailableReservationDependencies.cs`: disabled authority and
  denying gate, independent of Driver URL configuration.
- `Program.cs`: DI registration only, no route, worker or publisher.
- `README.md`: owning operational contract and limitations.

Phase A reads/claims the canonical attempt using existing U1 services. Every
context/connection/transaction is disposed before Phase B. Phase B has a single
five-second authority budget: Start issues at most one Reserve; Reconcile at
most one Query and optionally one same-identity Reserve after NotObserved and
explicit permission. No unbounded query/retry loop, hedging or retry package.
Cancellation of a network wait cannot prove the underlying command rolled back.

Phase C opens a NEW READ COMMITTED transaction, locks `matching_rounds FOR
UPDATE`, reloads the dense canonical ledger, validates exact T/round/ordinal/D/R/
observedVersion, predecessor order, no competing active/winning attempt, and
the Phase-A status/updated_at. Its parameterized update fences all identities,
old status and timestamp and must affect exactly one row. The existing partial
unique index still covers IN_FLIGHT/UNKNOWN/RESERVED. No process-local lock.

Only IN_FLIGHT/UNKNOWN can finalize. Terminal decisions are never downgraded or
overwritten; identical concurrent conclusions converge without another write,
opposite/older conclusions return StaleObservation with the durable state.
The entire MatchingRound is never marked terminal by attempt finalization.

## Exact Driver outcome mapping

Source authority: the committed Driver QueryReservationOutcome[Service] and
ReserveDriverOutcome/ReserveDriverService. Test adapter maps every typed variant;
unknown future variants stay loud. HTTP status/text never supplies evidence.

| Actual Driver result | Matching interpretation |
|---|---|
| Query CurrentlyOwned | Exact D/T/R and source Version > original observedVersion → RESERVED, version retained in the result. Query supports RESERVED and ON_TRIP ownership. |
| Query HistoricallyReleased | Exact D/T/R and non-default release fact → REJECTED. Permanent consumed history prevents any original same-R command from recreating ownership, even with a fresh OCC version. This does not assert any Trip state. |
| Query CurrentlyOwnedByOther | Validate D, different nonempty R, nonempty T and RESERVED/ON_TRIP status. Keep UNKNOWN: this reply lacks the other owner's version/complete temporal fence needed to exclude a delayed original command. Invalid binding → InvariantError. |
| Query NotObserved | Exact D/T/R → UNKNOWN; optionally retry SAME identity once if permission allows. This snapshot never proves absence of an in-flight effect. |
| Query ContradictoryIdentity | Explicit InvariantError, unresolved attempt fenced. Includes current-without-history, current-but-historically-released, current-contradicts-history-binding, reservation-bound-elsewhere, history-active-but-owned-by-other, history-active-without-current-owner. |
| Query ValidationFailure | Observable ValidationFailure, UNKNOWN retained. |
| Query DependencyUnavailable | Observable DependencyUnavailable, UNKNOWN retained, no reserve retry. |
| Reserve Reserved / ReplaySuccess | Exact D/T/R and Version > observedVersion → RESERVED. Replay is only an exact RESERVED fast path; ON_TRIP is not general reserve replay. |
| Reserve conflict different-reservation | UNKNOWN, authoritative historical reinspection required. |
| Reserve conflict contradictory-trip-binding | InvariantError, UNKNOWN. |
| Reserve conflict reservation-identity-unique | InvariantError, UNKNOWN. |
| Reserve conflict active-trip-owned | InvariantError, UNKNOWN: never authorize another candidate under a possibly already-owned Trip. |
| Reserve conflict already-consumed | UNKNOWN until exact historical query establishes safe release; token alone carries no complete binding. |
| Reserve VersionConflict | UNKNOWN; a stale version may reflect an already-committed/released original effect. |
| Reserve NotAvailable (OFFLINE / ON_TRIP / reserve-guard-rejected) | UNKNOWN; never infer that original R did not commit from this retry result. |
| Reserve NotFound | UNKNOWN; no complete historical proof is included. |
| Reserve ValidationFailure | Observable ValidationFailure, no new identity, unresolved attempt retained. |
| Reserve DependencyUnavailable | Observable Driver dependency failure, UNKNOWN; includes commit ambiguity. |
| Success binding/version mismatch or unsupported conflict token | InvariantError, UNKNOWN. |
| Transport timeout / transport exception | Unresolved / DependencyUnavailable respectively; UNKNOWN and same identity. |
| Caller cancellation | Propagated OperationCanceledException; bounded best-effort UNKNOWN recording. If local persistence cannot confirm, IN_FLIGHT still fences progression. |
| Matching DB failure / commit acknowledgement loss | DependencyUnavailable with operation/commit-unconfirmed reason; no rollback claim, inspect the same attempt. |

Conservative negatives intentionally sacrifice automatic progression where the
current authority response cannot prove complete historical absence. Historical
release is a source-proven conclusive loser; every next candidate still needs
Trip permission. There is no invented definitive-absence reply in this port.

## Cancellation, ownership and compatibility

Start checks the authoritative permission port before claiming. Reconciliation
does not require permission to query an already-dispatched operation; optional
retry is denied when permission is absent. Tests explicitly change the gate to
NotPermitted and prove existing ownership still reconciles while no new
candidate starts. Permission observation is not a distributed cancellation lock.
Late effects still need A's durable exact cleanup and Trip terminal-state guard.
Matching neither mutates/reactivates Trip nor executes cleanup obligations.

Test-only `TripFactCompatibilityTests` reproduces the small proposed A #38 DTO
shape and exercises serialization with the REAL shared MessageEnvelopeV1 for
DriverReserved, DriverReleased and MatchingProgressed. It preserves T/round/D/R,
source aggregate identity/version and UNKNOWN progression vocabulary. This is
shape compatibility, not an imported consumer or full A/B/C integration test.
Driver owns DriverReserved/DriverReleased and their source versions. Matching
may eventually own workflow progress facts; it must not fabricate Driver source
versions or publish DriverReserved. No publisher is implemented here.

## Regression matrix

Tests in `backend/tests/DriverMatching.Integration/ReservationReconciliationTests.cs`
use actual Matching/Driver PostgreSQL 18.6 Testcontainers and real Driver Reserve,
Query, Release and GoOffline application services. Fixtures seed initial ledger/
available Driver rows only. The ON_TRIP advance is explicitly fixture SQL because
W7 has no Driver start-trip application primitive; the original reserve and
subsequent query/retry are real services. Barriers/TCS and observed PostgreSQL
waiters replace arbitrary sleeps. Redis is not needed for these authority tests.

| Required ID | Test / persisted assertions |
|---|---|
| U2-01 | ClaimBeforeReserve_ExactSuccessFinalizesOnlyAttempt: durable IN_FLIGHT before call, exact R/version, RESERVED attempt, PROCESSING round. |
| U2-02 | CurrentlyOwned_ReconcilesWithoutReserve_AndTerminalReplayDoesNotWrite: query only, same terminal updated_at. |
| U2-03 | NotObserved_BoundedRetryUsesOriginalIdentity_ForFreshAndReplaySuccess (2 cases): one query, one reserve, original identity, one version increment. |
| U2-04 | HistoricallyReleased_IsConclusiveLoser_ProgressionStillRequiresPermission: real guarded release/history, REJECTED, same R cannot be reconsumed, denied then permitted next candidate. |
| U2-05 | DurableIdentityConflict_RemainsObservableAndFenced (3 cases), SuccessWithWrongBindingOrSourceVersion_FailsClosed; real contradictory-trip, reused R and active-trip conflicts never become REJECTED. |
| U2-06 | ValidationFailure_IsObservableAndCannotMintIdentity: real Driver validation, same R, unchanged Driver, next candidate blocked. |
| U2-07 | DependencyOrTimeout_PreservesUnknownAndBlocksNext (2), DriverDatabaseUnavailable_RealServiceReplyLeavesExistingAttemptUnknown: UNKNOWN and exact identity. |
| U2-08 | GateDeniesBeforeClaimOrRemoteEffect (2): denied/unknown permission, READY unchanged, zero remote calls. |
| U2-09 | CancellationDeniesNewCandidate_ButExistingOwnershipStillReconciles: no optional retry after permission loss, late ownership observed, new attempt denied. |
| U2-10 | ConcurrentReconcilers_ConvergeUnderRoundLock; GoOfflineVersusExecution_UsesDriverPostgresRowArbitration: simultaneous query barriers, real blocked Driver sessions, exactly one legal version increment/owner. |
| U2-11 | RepeatedInvocations_PreserveExactIdentityAndBoundCounts: three invocations, three queries, zero reserves, unchanged D/T/R/version/ordinal. |
| U2-12 | CommitThenLostResponse_DurableR1BlocksD2_AndSameR1Reconciles: R1 persisted before call, D1/history durable, caller loses response, UNKNOWN, D2 READY/AVAILABLE and never called, same R1 query, RESERVED, one history row, unchanged ledger reservation IDs. |
| U2-13 | StalledAuthority_DoesNotHoldMatchingTransactionConnectionOrRoundLock: stalled remote barrier permits both same-round locked inspection and independent-round claim; no idle-in-transaction Matching sessions. |
| U2-14 | OldNotObserved_ThenOriginalCommitsAndAdvances_NegativeRetryCannotEraseHistory (ON_TRIP and released cases): old NotObserved → actual original commit → state advance → real negative retry; UNKNOWN/history retained, later invocation resolves from fresh evidence. |
| U2-15 | OldRemoteSuccess_CannotOverwriteNewerDurableRejection: old ownership reply stalled, real release + newer reconciliation commits REJECTED, old result returns StaleObservation. |
| U2-16 | ProductionDependenciesFailClosed_RegardlessOfDriverUrl; Matching.Tests/MatchingReservationHostTests: actual production DI resolves disabled ports and denies before DB/remote effect. |

Additional tests cover caller cancellation after commit, Matching commit-ACK loss,
other-owner ambiguity, every conflict token and every success binding component.

## Validation and provenance

External artifact root (not committed):
`C:/Users/PC/AppData/Local/Temp/b-w7-u2-20261018/`.
Focused integration: 31 passed, 0 failed/skipped. Focused Matching: 12 passed,
0 failed/skipped after fixing the new host test's configuration timing to the
existing UseSetting convention. The first failed host run remains recorded;
no test/assertion was weakened or excluded. Three xUnit2013 warnings in inherited
MatchingAttemptClaimTests are outside this change and remain visible.

Release build from the exported index succeeded. Its clean build exposed six
inherited warnings (three xUnit2013 in MatchingAttemptClaimTests, three EF1002 in
Trip CreateRideMigrationTests), with zero errors and no new-file warnings. The
first external runner attempt had CRLF project-list paths and could not locate
projects; no tests executed in that attempt. Its log is preserved as
`full/validation-infrastructure-first.log`. Normalizing only that external list
to LF repaired the runner; no repository source or test selection changed.

Final complete runs: 2026-10-18 22:26:11–22:30:24 and 22:30:24–22:34:35
Asia/Saigon (UTC log bounds 15:26:11–15:30:24 and 15:30:24–15:34:35).

| Backend test project | Run 1 passed | Run 2 passed | Failed / skipped each |
|---|---:|---:|---:|
| Messaging.Tests | 10 | 10 | 0 / 0 |
| Security.Tests | 13 | 13 | 0 / 0 |
| Driver.Tests | 241 | 241 | 0 / 0 |
| DriverMatching.Integration | 32 | 32 | 0 / 0 |
| Gateway.Tests | 2 | 2 | 0 / 0 |
| Identity.Tests | 2 | 2 | 0 / 0 |
| Matching.Tests | 222 | 222 | 0 / 0 |
| Notification.Tests | 3 | 3 | 0 / 0 |
| Payment.Tests | 90 | 90 | 0 / 0 |
| Trip.Tests | 204 | 204 | 0 / 0 |
| **Total** | **819** | **819** | **0 / 0** |

All U2-01 through U2-16 rows above PASS in both full runs. The 31 new integration
cases, 11 evidence-mapping cases and one production host case add 43 tests to the
776-test checkpoint. Historical baseline results are not substituted for these
runs. No Android build input changed, so the Android suite was not rerun.

`test-projects.txt` enumerates every backend csproj containing Microsoft.NET.Test.Sdk
(10 projects, all in the solution). `validate.sh` builds the solution and runs
each project sequentially twice without a test filter or exclusion. Twenty TRX
files are under `full/run1/<project>/` and `full/run2/<project>/`.
`validation-summary.json` verifies every project, every UnitTestResult, total =
passed, zero failed/not-executed/skipped, timestamps and each TRX SHA-256. No
Skip declarations were found in backend source. `full/validation.log` retains
the commands' complete SDK/build/test output; `toolchain.json` records image IDs.

Observed toolchain: SDK 10.0.402, .NET runtime 10.0.13, PostgreSQL 18.6,
Redis 8.10.2, Testcontainers PostgreSql/Redis 4.15.0. The inherited RabbitMq
Testcontainers 4.11.0 pin is unchanged; no shared package manifest changed.

Source provenance:

- `initial-index.txt`: all 563 baseline entries; SHA-256
  `f0f1ff8c38de97afa5ca0a738bacfa1a6f4178773fb1d0282270f4ae3b642ce3`.
- `tested-source-manifest.json`: 575 indexed paths, Git modes/blob IDs and
  SHA-256; tested index tree `e277ddce194b6c6d13cf47cdbd6961003aa4bc79`.
  Every file was exported from `git cat-file blob`, then its raw Git blob hash
  was independently recomputed. No worktree build output entered the export.
- `tested-backend-sha256.txt`: every tracked backend source/config/build input;
  manifest SHA-256 `f46274d40b0615cb9ccccae12f9b39e36dc055b504add3d5ed2585f1091f5936`.
  The index remained identical throughout both regression runs.
- `full/test-assemblies-before.sha256` and `full/test-assemblies-after.sha256`:
  identical, manifest SHA-256
  `8be033e1c1ce6505f7445df7566e85ddf4c75dc15a3c3c246eca3cb97f2797a1`.
- `export-index.py`, `validate.sh` and `summarize-validation.py` are preserved
  outside the repository for reproduction.
- `final-index.txt`, `final-source-manifest.json`, `final-backend-sha256.txt`
  and `final-integrity.json` record closure after this evidence-only results
  update. The only difference from the tested full index is this README;
  every backend blob and the backend manifest remain byte-for-byte identical.
  This avoids claiming that a results document existed before the test run.

Test assembly SHA-256 (unchanged across both runs):

| Assembly | SHA-256 |
|---|---|
| Messaging.Tests.dll | `f204c3bc6a40a2110de1477cdda854b11d08870c00f7687cb4cc26ad98ab0173` |
| Security.Tests.dll | `96bc91ec58ebc2133ae73d4c31de45b47fde9366ef3f22dd7678a9be530d7050` |
| Driver.Tests.dll | `944f6731231e59d6d61361101cb91006dbb40c6e1b20299301a64b469ebd8f17` |
| DriverMatching.Integration.dll | `f638ea412ff0040ceaad79222441b61eda74df110323bc0ee7416575dd77d29c` |
| Gateway.Tests.dll | `0116d06a6a9a67364b7e3a29503d7d784e005f8d6f8cae7a9fb03f0040e046a3` |
| Identity.Tests.dll | `001f5286498f3d3ea68a2d6b7d1764f699de0b597cc89a6b94b4a2203f8de11d` |
| Matching.Tests.dll | `6f480e10edb3db98dda682715371796f825e15a71c1dbc4e6b162dcef8825e65` |
| Notification.Tests.dll | `c3442639dfc7f94efcfd7c2c0fb77e36155f185374c2897822ceb30d10f927b3` |
| Payment.Tests.dll | `f77375899285c2b8f48e0544a6d32cc382889e93db9488edc794fe9f783ac3c3` |
| Trip.Tests.dll | `64104cf11de664867fae8bcfa5e3828330f7f082449d4134f2439cf8a0f1e1f3` |

## Production acceptance gates and review

- Authenticated internal Matching→Driver reserve/query transport, C-owned
  credentials/roles and retry ownership remain external. No new HTTP routes,
  shared token, magic header, anonymous reserve or Driver DB access in Matching.
- Trip cancellation/epoch permission integration and exact late cleanup executor
  remain external. No full cancellation end-to-end safety claim.
- Driver authoritative event production and Trip/C message receipt/outbox
  integration remain external. No active production outbox/transport claim.
- No U2 production entrypoint, progressive W8 implementation, broker consumers,
  Driver enrollment, gateway or Android change. No full Trip/Driver/Matching
  production end-to-end claim. No Android build input changed.
- Local spec/security review checks transaction disposal, exact bindings,
  database guards, concurrency, cancellation and fail-closed DI. Independent
  reviewer still owns acceptance; no merge/commit is authorized by this pack.

Findings at delivery: no known local U2 BLOCKER/HIGH/MEDIUM defect. HIGH
production integration gates are authenticated Driver transport, Trip epoch/
cancellation permission and exact late cleanup/event delivery; these are
explicitly deferred external dependencies, not completed U2 production features.
LOW inherited test-analyzer warnings remain outside the changed files. The new
host fixture and external runner issues described above are repaired, with
failed-attempt artifacts retained. New whitespace errors: zero.

## Changed-file inventory and Git preservation

All paths are relative to `D:/ride-hailing-dispatch-W7/`; no unrelated files changed.

| Full repository path | Purpose |
|---|---|
| `backend/src/Services/Matching/Application/ICandidateStartGate.cs` | Trip permission port. |
| `backend/src/Services/Matching/Application/IDriverReservationAuthority.cs` | Typed Driver authority port/replies. |
| `backend/src/Services/Matching/Application/MatchingReservationExecutionService.cs` | Bounded execution, reconciliation and guarded private finalization. |
| `backend/src/Services/Matching/Application/ReservationEvidence.cs` | Source-grounded evidence classification and observable outcomes. |
| `backend/src/Services/Matching/Infrastructure/UnavailableReservationDependencies.cs` | Production disabled authority/denying gate. |
| `backend/src/Services/Matching/Program.cs` | Fail-closed DI only. |
| `backend/src/Services/Matching/README.md` | Owning behavior/limitations. |
| `backend/tests/DriverMatching.Integration/DriverMatching.Integration.csproj` | Test-only shared Messaging reference. |
| `backend/tests/DriverMatching.Integration/ReservationAuthorityAdapter.cs` | Real Driver services and explicit test faults. |
| `backend/tests/DriverMatching.Integration/ReservationReconciliationFixture.cs` | Separate real Matching and Driver PostgreSQL fixtures. |
| `backend/tests/DriverMatching.Integration/ReservationReconciliationTests.cs` | Durable faults, cancellation and concurrency regressions. |
| `backend/tests/DriverMatching.Integration/TripFactCompatibilityTests.cs` | Proposed A DTO / actual shared envelope shape compatibility. |
| `backend/tests/Matching.Tests/MatchingReservationHostTests.cs` | Actual host fail-closed composition. |
| `backend/tests/Matching.Tests/ReservationEvidenceTests.cs` | Conflict semantics and success-binding validation. |
| `evidence/member-b/w07-unknown-reconciliation/README.md` | Scope, dependencies, assertions, results and provenance. |

Delivery index: 575 stage-zero entries, 15 staged files (12 added, 3 modified),
zero unstaged/unmerged/untracked files; HEAD/branch unchanged, no merge in
progress. No commit, push, reset, rebase, stash, branch creation, main mutation,
PR modification or merge operation. Test-owned containers/runner are cleaned
up; the five pre-existing development containers are left untouched.

Verdict: **READY_FOR_INDEPENDENT_U2_REVIEW**.
Next action: **START_INDEPENDENT_U2_REVIEW**. Stop at the staged, uncommitted
candidate; production acceptance and external integration require separate work.
