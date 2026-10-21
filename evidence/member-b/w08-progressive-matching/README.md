# Member B Week 8 — implementation and verification ledger

Current repair verdict: **READY_FOR_INDEPENDENT_W8_REREVIEW**, after preserved **INDEPENDENT_W8_REVIEW_REPAIR_REQUIRED**.
See [repair record](repair-report.vi.md). The original report and 963 × 2 proof
below remain historical; they did not cover the permission-await cancellation race.

## Outcome and boundaries

Deliver a staged, uncommitted Matching-owned progressive S0/S1/S2 candidate.
Preserve W7 reservation evidence, exact D/T/R identity, UNKNOWN fencing and
legacy snapshots. Intake uses the shared envelope and durable receipt/input;
terminal exhaustion writes NO_DRIVER and pending MatchingFailed atomically.
No production transport, fabricated authority, DriverReserved producer, relay,
other-member production edits, commit, push or PR creation is authorized.

Acceptance: W8-01 through W8-29, real PostgreSQL/Redis/Driver authority proofs,
Release build and two unfiltered backend runs from a verified index export.
Independent review is a subsequent session, not implementation authorization.

## Baseline

- Remote: `https://github.com/minhqng/ride-hailing-dispatch-platform.git`.
- `git ls-remote --heads origin main` and explicit main fetch resolved
  `825ca023001d2eec015ce11eb987503c84de9b9e`.
- Base tree: `c211af7a552e2719716d11d465e9caa39447f645`.
- Requested source path `D:/ride-hailing-dispatch-W7` was absent. The active
  repository at `D:/ride-hailing-dispatch-platform` owns the clean W7 branch
  `feature/B-W07-reconciliation-fencing`, HEAD
  `ec562ea75ba964ae2306f03e85d981f583fd24db`. It supplied Git object storage only.
- W8 branch `feature/B-W08-progressive-matching` and worktree
  `D:/ride-hailing-dispatch-W8` were absent locally and the remote branch was
  absent. Created directly from verified main; initial index/worktree clean.
- Existing local main: `c4cd127`; no local main checkout/mutation.

## Reused capabilities

Current main contains Matching round/attempt persistence, durable ordered claim,
round-wide active/uncertain/winner partial unique index, typed Driver authority,
exact evidence validation and U2 reconciliation. Driver has durable positive
history and permanent negative decisions serialized by reservation identity and
Driver row. Matching's DefinitivelyRejected mapper requires exact D/T/R/version.
Session recovery and cancellation cleanup already exist on main.

Trip cleanup has durable leased execution and Development-only adapters;
production service identity/release transport remain external. Matching host
uses unavailable authority/permission adapters and exposes health/info only.
Shared RabbitMQ primitives exist, but main's topology has Payment/Notification
queues only, with no Matching RideRequested queue/worker.

## Milestones

1. Baseline and canonical contract inspection — verified.
2. Policy, intake, schema and stage workflow — implemented.
3. Real migration, deterministic state/concurrency/recovery/authority tests — verified.
4. Focused verification and in-session code/security review — completed; final export checks passed.
5. Stage, export and verify every index path/mode/blob; Release + twice full suite — verified.
6. Evidence-only final delta, Git preservation and Vietnamese report — see final audit and linked report.

## Risk and recovery

Critical scenarios: intake replay/conflict/commit ambiguity; stage race with
claim, cancellation or winner; unknown/active/ready gates; discovery outage or
truncation; exclusion before budget; concurrent exact-identity reconcile retry;
legacy upgrade and fenced downgrade. Tests use barriers and faultpoints.
Operational rollback disables use of the new core while preserving durable
evidence; a migration downgrade after progressive data must be refused.
All build/test logs, SDK artifacts and exports live outside the repository at
`D:/ride-hailing-w8-artifacts`. No other member's container may be stopped.

## A/C/D inspection

Live branch tips verified by ls-remote:

- A W8: `3d6bc8f852a4957f62da6e542d61fa1c87a0cd60`.
- C W8: `534fa71908ffc6f451c5d356f7b784661d851c5c`.
- D W7: `c0ed2793ff3dda1b2043ff4548c72ff314630a3e`.

A's W8 TripMessageHandler proposes MatchingProgressed with TripId, matchingRound,
stage S0/S1/S2, OPEN/EXHAUSTED/UNKNOWN and Matching-owned aggregate version.
It does not accept MatchingFailed. A's worker is opt-in branch code, not main.
No branch code was imported. Main's Trip cleanup is recognized independently.
D's offer UI foundation does not establish actual production offer delivery.

Main and A W8 source searches found no Trip RideRequested producer. A W8 has a
Trip domain MarkMatchingFailed method but its message handler rejects the
MatchingFailed message type. C W8 has shared confirm/manual-ACK/retry primitives;
no approved Matching RideRequested worker/queue was found. DriverReserved
remains Driver-owned; its actual production outgoing integration is not
fabricated by Matching. These are external production gates, not evidence of a
connected A/B/C/D flow.

## Implementation map

Paths below are relative to the repository root.

| Requirement | Owning implementation / verification |
|---|---|
| B-W08-01 | `RideRequestedIntakeService.AcceptAsync`; actual shared `MessageEnvelopeV1`; ACK eligibility only for confirmed acceptance/replay. Local core only because approved transport is absent. |
| B-W08-02 | `matching_receipts`, `matching_inputs`, immutable business/envelope SHA-256 fingerprints and logical-round uniqueness. |
| B-W08-03 | `ProgressiveMatchingService.CompleteNoDriverAsync`; locked eligibility, round transition and pending outgoing envelope in one transaction. |
| B-W08-04 | No Matching DriverReserved publisher or invented Driver version; existing typed authority/evidence retained. |
| B-W08-05 | Same/new message identity replay, contradiction, concurrent duplicate and commit-ambiguity tests. |
| B-W08-M01 | `Domain/ProgressiveMatchingPolicy.cs`; three validated bounded policies, immutable accepted bundle. |
| B-W08-M02 | `OpenStageAsync`; current-stage/revision and full-ledger revalidation under the existing round lock. |
| B-W08-M03 | Round-wide IN_FLIGHT/UNKNOWN/RESERVED index retained; READY also prevents exhaustion. |
| B-W08-M04 | `matching_stages`; immutable snapshot/policy/time/global-ordinal interval; no replay rediscovery. |
| B-W08-M05 | Deterministic real-Redis stage replay/race/dedup and exact interval validation tests. |
| B-W08-M06 | `MatchingProgressed` proposed DTO and `MatchingProgress.ToProgressed()`; no publisher enabled. |
| B-W08-M07 | Driver Offer handoff below, preserving D/Trip ownership and safe refetch. |

Main code: `backend/src/Services/Matching/Application/ProgressiveMatchingService.cs`,
`RideRequestedIntakeService.cs`, `ProgressiveLedgerValidator.cs`, existing claim /
reservation / round service extensions, Matching persistence/model/migration and
host DI. Only one shared-project reference was added: existing Messaging.
No dependency version, shared framework, Driver/Trip production or Android change.

## Schema, legacy and rollback

Migration `20261020090345_AddProgressiveMatching` was generated with the repository's
pinned dotnet-ef using the official .NET 10 SDK container. It adds round workflow
fields, stage ownership on attempts, input/receipt/stage/pending-outbox tables and
round-driver uniqueness. Existing attempt primary keys, reservation uniqueness,
and round-wide active/uncertain/winner index are retained. The receipt-to-input FK
is `DEFERRABLE INITIALLY DEFERRED`: receipt is claimed first; the database requires
its input at the same transaction's commit. No intermediate receipt is ACK eligible.

Populated legacy UNKNOWN/RESERVED upgrade tests preserve round identity, ordinal,
Driver/version/reservation identity, timestamps and exact jsonb snapshot. Legacy
rounds keep `progressive=false`, `current_stage=-1`, attempts at stage 0, and no
invented progressive stage/input rows. Existing legacy validation and execution
remain intact. Contradictory duplicate Driver rows fail the new unique index;
the transactional migration leaves the old rows untouched. Down locks the graph
and refuses any progressive input/evidence; empty fresh downgrade/upgrade is tested.

## State machine and durable recovery

Accepted input creates a progressive round before discovery, with no stage yet
(`current_stage=-1`). Explicit opening persists S0, then only S1, then only S2.
Prior stage becomes EXHAUSTED in the same transaction that appends its successor.
All attempts retain globally dense ordinals and stable reservation/version identity.
All previously admitted Drivers are excluded before the current candidate budget.
Every stage interval must exactly match its persisted snapshot and frozen bundle.

Read-only local transactions close before permission/Redis I/O. A short write
transaction locks the existing MatchingRound, reloads revision and the whole
ledger, and rejects stale/cancelled/terminal/unresolved proposals. Empty stages
require complete discovery; outage and truncated scans have no stage effect.
Evaluation time is frozen at PostgreSQL microsecond precision in both JSON and
relational evidence before freshness evaluation.

READY, IN_FLIGHT and UNKNOWN prevent stage exhaustion. A verified Driver winner
atomically settles attempt + progressive round + current stage; no later stage
can open. NO_DRIVER requires S2, matching revision, all attempts REJECTED,
no cancellation and confirmed permission. Result identity equals the single
pending MatchingFailed message identity; replay loads it. No relay exists.

`ListRecoverableAsync(1..100)` lists accepted unfinished progressive work,
including cancelled rounds whose exact attempt may remain uncertain. `InspectAsync`
and existing attempt inspection/reconciliation recover the same durable identities.
These are explicitly invoked application operations, not a background scheduler.

## Cancellation and reservation authority

The original DefinitivelyRejected mapping is unchanged and demands exact
Driver/Trip/reservation/observed-version proof. Timeout, NotObserved, ordinary
NotAvailable and VersionConflict never become conclusive rejection. UNKNOWN
blocks later stages. Dual NotObserved/retry workers use the same D/T/R and cause
one Driver history row/version increment in separate real Driver PostgreSQL.

Trusted `ObserveCancellationAsync` accepts only a Trip source revision newer
than the accepted source. It persists cancellation under the round lock,
fencing stage opening, new claims and optional NotObserved retry even with a
stale local gate. It does not erase uncertainty: exact query reconciliation
still settles a late winner for Trip-owned cleanup. A cancellation occurring
after the last permission observation can still race; Trip must fence the result
by current round and execute exact cleanup. No authenticated production permission
or cancellation adapter is supplied/enabled here.

## Rider and Driver Offer handoff

Proposed MatchingProgressed payload: TripId, MatchingRound, Stage S0/S1/S2,
Status OPEN/EXHAUSTED/UNKNOWN, and monotonic Matching-owned WorkflowVersion.
If transported later, envelope aggregateId is TripId and aggregateVersion is
the Matching workflow revision, independently of Trip statusVersion. Pre-stage
acceptance has no invented S0 event; reservation success has no fabricated
Matching-owned DriverReserved. A's current branch DTO can consume these fields,
but no publisher/transport is deployed by this change.

Driver Offer must bind authenticated DriverId, TripId, MatchingRound,
reservationId/current assignment, server revision and server expiresAt.
Hints/notifications carry identity for authoritative refetch, not permission.
Accept/reject must send the same current assignment/revision; expired, stale,
conflicting or missing offers trigger safe refetch. Local countdown cannot
release/reject a reservation. Query foundation and test adapters do not prove
production offer delivery or authenticated production HTTP.

## Focused tests and failure corrections

Official `mcr.microsoft.com/dotnet/sdk:10.0`; Testcontainers `postgres:18.6`,
`redis:8.10.2`; separate real Driver/Matching databases. Barriers/interceptors
replace timing sleeps. Local REJECTED fixtures prove only Matching state
preconditions; `ProgressiveAuthorityTests` proves actual Driver decisions.

- Matching complete focused project run: 269 passed, 0 failed, 0 skipped before
  the final intake interleaving regression was added.
- DriverMatching complete project run: 50 passed, 0 failed, 0 skipped.
- Final progressive/migration/intake regression: 37 passed, 0 failed, 0 skipped.
- Superseded failures are retained outside the repository: a host test expected
  Unknown rather than the actual disabled NotPermitted gate; real-clock tests
  exposed timestamp precision mismatch; legacy model-isolation assertion needed
  the six actual Matching-owned tables. Assertions were corrected or strengthened,
  not removed. Review also found/fixed the duplicate intake interleaving between
  input lookup and round lookup; its deterministic faultpoint test now passes.

### W8-01 through W8-29 matrix

Test classes:

- **PM**: `backend/tests/Matching.Tests/ProgressiveMatchingTests.cs`.
- **MG**: `backend/tests/Matching.Tests/ProgressiveMigrationTests.cs`.
- **PA**: `backend/tests/DriverMatching.Integration/ProgressiveAuthorityTests.cs`.
- **RR**: `backend/tests/DriverMatching.Integration/ReservationReconciliationTests.cs`.

| Case | Test identity | Persisted / real assertion |
|---|---|---|
| W8-01 | MG.FreshMigrationHasStageReceiptInputOutboxAndRoundWideIndexes | Fresh PostgreSQL migration; no model drift; index catalog and empty Down/Up. |
| W8-02 | MG.PopulatedLegacyUnknownAndReservedUpgradeWithoutIdentityOrSnapshotChanges | Real populated pre-W8 upgrade; UNKNOWN/RESERVED survive. |
| W8-03 | Same MG test; existing MatchingRoundPostgresTests | Exact identities/jsonb snapshots; legacy replay never discovers. |
| W8-04 | PM.PolicyRejectsMalformedOrContradictoryStages | Six invalid configurations rejected; valid bundle accepted. |
| W8-05 | PA.S0DefinitiveNegativeOpensDurableS1AndReservesCorrectDriver | Driver permanent negative, durable S1, exact winning Driver/Trip/R and history. |
| W8-06 | PM.ExhaustedStagesAppendDenseGlobalOrdinalsAndExcludePriorDriverBeforeBudget | S1 exhaustion opens S2; dense global ordinals, exact stage ownership. |
| W8-07 | PM.TerminalTransitionAndOutboxRollbackTogetherThenReplaySameResult | Failed terminal transaction leaves PROCESSING/no outbox; successful atomic terminal persists one envelope. |
| W8-08 | PM.ActiveOrUnknownBlocksSuccessorStageAndAnySecondCandidate(stage=0) | IN_FLIGHT and UNKNOWN retain S0/no second attempt. |
| W8-09 | Same PM theory(stage=1) | IN_FLIGHT and UNKNOWN retain S1/no S2. |
| W8-10 | PA.S0DefinitiveNegativeOpensDurableS1AndReservesCorrectDriver | RESERVED round blocks S2 and has no MatchingFailed. |
| W8-11 | PM.SameStageReplaySurvivesRedisClockAndPolicyChangesAndRestart | Same snapshot/policy/R/version after Redis/config/time changes; zero discovery. |
| W8-12 | PM.TwoStageWorkersConvergeToSingleCanonicalSnapshot | Barrier-controlled real Redis race for S0 and S1; one stage and one canonical R. |
| W8-13 | PM.ExhaustedStagesAppendDenseGlobalOrdinalsAndExcludePriorDriverBeforeBudget | Closest prior Driver excluded before budget=1; farther new Driver admitted. |
| W8-14 | PM.IncompleteRealRedisScanCannotCreateEmptyStage; PM.RedisConnectionLossDoesNotMeanZeroCandidates | Real scan saturation/outage cannot persist stage or NO_DRIVER. |
| W8-15 | PM.IntakeDeduplicatesBothMessageAndLogicalInputAndRejectsContradictions | Same MessageId loads durable receipt; no duplicate logical input. |
| W8-16 | Same PM test; PM.ConcurrentIntakeDuplicatesConvergeAfterReceiptAndRoundArbitration | New MessageIds converge to one input, separate receipts. |
| W8-17 | Same PM test; PM.LogicalInputCommittedBetweenLookupsIsReplayRatherThanLegacyConflict | Contradictory fingerprint rejected; concurrent identical input is replay. |
| W8-18 | PM.InputReceiptAndRoundRollbackTogetherAfterWrites | Post-write pre-commit failure leaves zero receipt/input/round rows. |
| W8-19 | PM.IntakeCommitResponseLossIsNotAckEligibleAndSameMessageRecovers | Commit durable despite response loss; no ACK until replay confirms receipt. |
| W8-20 | PM.StageCommitResponseLossRecoversExactSnapshotWithoutRedis; PM.AcceptedUnstartedInputIsDurablyDiscoverableAfterRestart | Accepted/staged work recoverable; same durable snapshot/R after lost commit response. |
| W8-21 | PA.ReserveCommitResponseLossBlocksExpansionAndReconcilesAfterCancellation | Real Driver commit + lost response yields UNKNOWN, then exact query winner. |
| W8-22 | Same PA test; PM.ActiveOrUnknownBlocksSuccessorStageAndAnySecondCandidate | UNKNOWN prevents expansion until exact settlement. |
| W8-23 | PM.CancellationDuringDiscoveryFencesStageAndNewClaims; PA.DurableCancellationPreventsNotObservedRetryEvenWithStaleLocalGate | Concurrent cancellation fences stage/claim/retry; no Driver history effect. |
| W8-24 | PA.S2ActiveLateWinnerCannotRaceIntoNoDriver | Real committed late winner remains IN_FLIGHT-fenced; no false terminal/outbox. |
| W8-25 | PM.TerminalTransitionAndOutboxRollbackTogetherThenReplaySameResult; PM.TerminalCommitLossRecoversStableOutgoingIdentity | One persisted result/message id through duplicate call and commit ambiguity. |
| W8-26 | RR.ConcurrentNotObservedReconcilersRetrySameIdentityWithOneDriverEffect | Both queries NotObserved; two retries same D/T/R; one Driver history/version effect, terminal preserved. |
| W8-27 | PA.StaleDiscoveryResponseCannotOverwriteTerminalNoDriver | Delayed S1 proposal returns canonical terminal result, no stale attempts appended. |
| W8-28 | PM.ProductionHostHasNoWorkerOrUnauthenticatedIntakeRoute | Actual host DI keeps unavailable authority/gate, no worker and no public intake route. |
| W8-29 | Two complete final backend runs | All backend projects unfiltered; includes current Driver negatives, session and Trip cleanup regressions. |

Additional tests reject corrupted stage intervals/policies, prove microsecond
snapshot coherence, permission fail-closed, no skipping/backwards progression,
and refusal of destructive populated downgrade/contradictory legacy upgrade.

## In-session review and security scope

Reviewed Matching-owned protected assets: input lineage, workflow/candidate/
reservation identities and terminal outgoing intent. No new authentication or
network entrypoint exists; production authority and permission remain disabled.
All business SQL is parameterized. Raw identifier SQL exists only for generated
throwaway database names in tests. Redis/Driver I/O occurs outside row locks.
No secrets or user records were added. Shared messaging is reused, not copied.
This review is implementation quality control, not independent W8 approval.

## Final regression and source provenance

[Báo cáo cuối tiếng Việt A–R](review-report.vi.md) and
[machine-readable verification](verification-summary.json) contain the detailed closure.

Tested tree: `5aa28c2f6d7acb622891df238fe031b0e5d7b461`; base: `825ca023001d2eec015ce11eb987503c84de9b9e`.
Exported and verified all 626 tracked paths, exact modes and Git blobs.
Release build succeeded with zero errors and six pre-existing warnings. Both
unfiltered runs covered all ten backend test projects on the same assemblies:
**963 passed, 0 failed, 0 skipped per run**. No historical W7 result was counted.
All new progressive/migration/authority test methods and the dual NotObserved
retry regression were confirmed executed and passing in each TRX set.

| Project | Lượt 1 passed | Lượt 2 passed | Failed / skipped |
|---|---:|---:|---:|
| Messaging.Tests | 27 | 27 | 0 / 0 |
| Security.Tests | 13 | 13 | 0 / 0 |
| Driver.Tests | 258 | 258 | 0 / 0 |
| DriverMatching.Integration | 50 | 50 | 0 / 0 |
| Gateway.Tests | 2 | 2 | 0 / 0 |
| Identity.Tests | 2 | 2 | 0 / 0 |
| Matching.Tests | 270 | 270 | 0 / 0 |
| Notification.Tests | 3 | 3 | 0 / 0 |
| Payment.Tests | 90 | 90 | 0 / 0 |
| Trip.Tests | 248 | 248 | 0 / 0 |

Run 1 UTC: 2026-10-20T09:21:14Z — 2026-10-20T09:25:56Z.
Run 2 UTC: 2026-10-20T09:25:56Z — 2026-10-20T09:30:37Z.
Local time: lượt 1: 16:21:14 20/10/2026 – 16:25:56 20/10/2026 (UTC+7); lượt 2: 16:25:56 20/10/2026 – 16:30:37 20/10/2026 (UTC+7).

Before/after export file hashes and native Linux modes were verified; assembly
hashes were unchanged across both runs. Full TRX paths/timestamps, test assembly
hashes, archive/manifest hashes and Testcontainers create identities/images are
recorded in verification-summary.json. Raw artifacts live exclusively under
`D:/ride-hailing-w8-artifacts`. Final staged tree and exact evidence-only delta
are recorded in its `final-git-audit.json` and
`tested-to-final-evidence-only.diff`; final tree is recorded externally to avoid
a self-referential evidence hash. No source/test input changed after validation.

GitHub PR-state lookup could not run because `gh` is unavailable. The live
A/C/D branch tips and source contracts above were independently verified by Git;
no assertion about current open/closed PR state is made.

Next action: **START_INDEPENDENT_W8_REVIEW**. No commit, push, PR creation,
main/W7 mutation, history rewriting or independent-review approval occurred.

## Bounded repair F-01/F-02 closure

New source-bound proof: [repair A–P report](repair-report.vi.md) and
[repair verification](repair-verification-summary.json). Historical Build report
and 963 × 2 results above remain unchanged and do not cover the original F-01.

Initial candidate: `dfcd5db43be115de1c9b9ee70968a8cc242f3979`. New tested tree:
`b33dac2c2cf1e066bf49a788259205db4c960cc1`, 629 verified paths/modes/blobs.
Release succeeded; both complete unfiltered backend runs passed **976 tests per run**,
0 failed, 0 skipped, all ten projects, unchanged source/modes/assemblies.
RED originally reproduced one forbidden reserve/history effect; final admission
after the awaited gate now fences that window. Cancellation after final admission
still requires canonical exact late cleanup. Intake and migration production
source were not changed; F-02 adds executable concurrency/catalog proofs.

| Project | Lượt 1 passed | Lượt 2 passed | Failed/skipped |
|---|---:|---:|---:|
| Driver.Tests | 258 | 258 | 0/0 |
| DriverMatching.Integration | 58 | 58 | 0/0 |
| Gateway.Tests | 2 | 2 | 0/0 |
| Identity.Tests | 2 | 2 | 0/0 |
| Matching.Tests | 275 | 275 | 0/0 |
| Messaging.Tests | 27 | 27 | 0/0 |
| Notification.Tests | 3 | 3 | 0/0 |
| Payment.Tests | 90 | 90 | 0/0 |
| Security.Tests | 13 | 13 | 0/0 |
| Trip.Tests | 248 | 248 | 0/0 |

Local run times: lượt 1: 18:44:53 20/10/2026 – 18:49:34 20/10/2026 (UTC+7); lượt 2: 18:49:34 20/10/2026 – 18:54:15 20/10/2026 (UTC+7). Final staged tree and the exact tested-to-final
evidence-only delta are retained in the external repair artifacts'
`final-git-audit.json` and `tested-to-final-evidence-only.diff`.
No source/test input changed after validation. No commit/push/PR/main mutation.
Next action: **START_FRESH_INDEPENDENT_W8_REREVIEW**.
