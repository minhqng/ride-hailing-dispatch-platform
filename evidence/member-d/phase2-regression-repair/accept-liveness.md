# R-05 — Driver Accept ledger liveness repair

The existing Accept adapter, wire contract, session fencing and canonical reconciliation
were preserved. The repair adds a bounded, explicit recovery policy for the two liveness
defects demonstrated by review:

A. **Persist-before-dispatch crash** — a durable operation exists, no request reached the
server, and no explicit path could ever resend it: every submit returned `Unknown` and
`reconcile()` only reads canonical state, so the driver was blocked forever.
B. **Obsolete-session operation** — a pending record from a fenced session blocked every
new, unrelated and canonically valid acceptance, because the store held at most one
attempt and submit short-circuited on any pending record.

## Policy implemented

- **Canonical reconciliation first.** `submit()` and `retryPending()` run a canonical,
  query-only pass over retained records before any decision; conclusively confirmed or
  conflicted records are cleared, uncertain ones are retained.
- **Explicit same-operation retry only.** New `DriverAcceptCommands.retryPending(context)`
  is invoked by an explicit UI action (“Retry exact Accept request”). It resends the SAME
  durable operation — original `operationId`, reservation, round, expected version and
  correlation id — never a new identity. `submit()` still never replays a pending record.
- **Relaunch never dispatches.** Construction and `reconcile()` perform canonical reads
  only; startup reconciliation may confirm or clear, never resend.
- **Revalidate immediately before resend.** Grant/session authority, canonical driver
  assignment, reservation, round and Driver version must still match the reserved context.
  Anything else stays `Unknown` (fail closed).
- **Acknowledgement ≠ Trip confirmation.** Only a canonical driver version strictly greater
  than the expected version plus an accepted Trip state converges to `Confirmed`. An
  `Applied`/`Replay` HTTP reply is `Acknowledged` and keeps the record.
- **Session fencing.** Authority is captured before persistence and rechecked before
  dispatch and after every reply; late replies from a replaced/logged-out session are
  discarded, and the record is retained (logout does not erase unresolved history).
- **Unrelated contexts are not blocked.** The durable ledger is a bounded multi-record set
  keyed by the logical acceptance (trip + reservation + round). A different, canonically
  valid offer can proceed while an old unresolved record is retained for fencing and later
  reconciliation.
- **Bounded retention with fail-closed capacity.** At most 8 records
  (`DriverAcceptAttemptStore.MAX_RETAINED_ATTEMPTS`). At capacity the store refuses the
  write and the command layer reports `LedgerUnavailable`; it never evicts an unresolved
  identity that could still be replayed. Corrupt ledgers also fail closed
  (`LedgerUnavailable`), never silently rekeying or dropping identity.
- **Legacy ledger compatibility.** The store reads both the previous single-object record
  and the bounded array form, so an upgraded install does not lose a pending identity.
- **UI.** `DriverOfferScreen` offers “Check Accept status” (reconcile) and, for an
  uncertain outcome only, “Retry exact Accept request”. `LedgerUnavailable`, session
  changes, conflicts and rejections each have distinct truthful messages.

## Required scenario coverage (production adapter + real DataStore + MockWebServer)

`RealDriverAcceptCommandsTest` now runs **28 tests** (12 pre-existing contract tests and
the 16 required R-05 scenarios, prefixed `r05_`):

| # | Requirement | Test |
|---|---|---|
| 1 | Persist-before-dispatch crash | `r05_1_persistBeforeDispatchCrashRecoversOnlyWithExplicitSameOperationRetry` |
| 2 | Relaunch without automatic dispatch | `r05_2_relaunchNeverResendsAutomatically` |
| 3 | Explicit identical-command retry | `r05_3_explicitIdenticalCommandRetryPreservesTheExactRequest` |
| 4 | Server committed, reply lost | `r05_4_serverCommittedButReplyLostConvergesThroughReplayThenCanonical` |
| 5 | Server did not commit, valid retry succeeds | `r05_5_serverDidNotCommitAndExplicitRetrySucceeds` |
| 6 | Replay ack ≠ Trip confirmation | `r05_6_replayAcknowledgementIsDistinctFromTripConfirmation` |
| 7 | Reservation and round change | `r05_7_reservationAndRoundChangeClearsInsteadOfResending` |
| 8 | Immutable request/version preservation | `r05_8_retryNeverRewritesImmutableRequestFieldsOrVersion` |
| 9 | Session replacement | `r05_9_sessionReplacementFencesRetryAndRetainsHistory` |
| 10 | Unrelated operation not blocked | `r05_10_unrelatedValidOperationIsNotBlockedByUnresolvedHistory` |
| 11 | Same acceptance cannot mint another operation | `r05_11_sameLogicalAcceptanceCannotMintAnotherOperation` |
| 12 | Concurrent retry callers | `r05_12_concurrentRetryCallersDispatchTheIdenticalOperationOnce` |
| 13 | Logout during retry | `r05_13_logoutDuringRetryFencesTheLateResponseAndRetainsHistory` |
| 14 | Corrupt ledger | `r05_14_corruptLedgerFailsClosedWithoutDispatch` |
| 15 | Store capacity and retention | `r05_15_boundedLedgerRetentionAndExactClear` |
| 16 | Cancellation with unknown server outcome | `r05_16_cancellationWithUnknownServerOutcomeRetainsIdentityForExplicitRetry` |

Presentation wiring is covered by `DriverAcceptInteractionTest` (explicit retry settles
canonically; retry without an uncertain operation does nothing; duplicate taps still
dispatch once).

## Device-side recovery evidence

- App connected suite (`TrackingSessionFencingTest`, `TrackingWindowResizeTest`): **6/6
  PASS** (run-20261126-1200-app-connected; requires ADB-seeded runtime location grants,
  documented as a controlled OS state).
- Production recovery scenarios (production navigation, fixture canonical repositories,
  real `am force-stop`, new PID, no authenticated backend):
  - `DRIVER_OFFER` PASS, `DRIVER_ACCEPTED` PASS (positive continuity);
  - `DRIVER_CHANGED_IDENTITY` REJECTED_AS_EXPECTED (`WRONG_TRIP_IDENTITY`);
  - `DRIVER_REFETCH_SKIPPED` REJECTED_AS_EXPECTED (`CANONICAL_REFETCH_SKIPPED`);
  - recovery oracle 19/19 PASS.
  - Location permission was intentionally not granted for these probes (documented OS
    state) so recovery cannot auto-start capture; the oracle requires
    `ABSENT_VERIFIED` FGS and zero business mutations, which passed.
- Production Accept remains unavailable until an authenticated Offer and B/C authority
  exist (`DriverAcceptContextRepository` returns null in production); no fake Offer or
  credential was introduced.
