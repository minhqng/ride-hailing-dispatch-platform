# Accept identity and UNKNOWN reconciliation (F-01)

## Invariants

| Invariant | Mechanism | Test |
|---|---|---|
| ONE_LOGICAL_ACCEPT = ONE_STABLE_OPERATION_ID | `operationId` minted once per attempt and persisted before dispatch; any existing pending attempt short-circuits submission | `concurrentSubmitsDispatchOnceAndKeepOneOperation`, `timeoutRetainsIdentityAndExplicitReconciliationDoesNotResend` |
| ACCEPT_BOUND_TO_CURRENT_RESERVATION | `context.reservationId` must equal Driver reservation, Trip reservation and Trip assignment | `changedReservationWithoutConclusiveCanonicalTransitionStaysUnknown` |
| ACCEPT_BOUND_TO_CURRENT_MATCHING_ROUND | `context.matchingRound == trip.matchingRound` required before dispatch | `staleVersionReservationRoundAndDriverCannotDispatch` |
| EXPECTED_VERSION_IS_DRIVER_VERSION | `expectedVersion` comes from `DriverState.version` at preflight and is re-checked after the race window | same test |
| SESSION_CHANGE_INVALIDATES_STALE_WORK | Authority is captured per grant (session id + epoch + generation); re-checked before persist, before dispatch and after reply | `sessionReplacementAndLogoutCannotDispatchPendingWork`, `logoutDuringNetworkCallDiscardsLateAcknowledgement` |
| UNKNOWN_IS_NOT_SUCCESS | Only `200 Applied/Replay` with a strictly higher Driver version acknowledges; everything ambiguous persists as `Unknown` | `unsupportedOrIncompleteRepliesStayUnknownWithOriginalIdentity` |
| NO_BLIND_REPLAY_AFTER_PROCESS_DEATH | Persisted attempt blocks a new submit; `reconcile()` performs canonical reads only and never dispatches | `lostReplyNeverReplaysAndCommittedAcceptConvergesByCanonicalReads`, ViewModel `relaunchReconcilesPendingOperationWithoutResending` |

## Reconciliation rules

`RealDriverAcceptCommands.reconcile()`:

- `Confirmed` only when the canonical Driver still points at the same driver/session/trip/reservation, `driver.version > expectedVersion`, and the Trip state is `DRIVER_ACCEPTED/READY_TO_START/IN_PROGRESS`.
- `Conflict` only on conclusive evidence (terminal trip state, newer matching round, different assigned driver) with the same session; the attempt is cleared.
- Otherwise `Unknown`: the attempt is preserved and the UI asks the Driver to check again; no Trip screen is fabricated.

## Server outcome mapping used

| HTTP | Outcome | Client result |
|---|---|---|
| 200 | `Applied` (higher version) | `Acknowledged(replay=false)` → reconcile |
| 200 | `Replay` (higher version) | `Acknowledged(replay=true)` → reconcile |
| 409 | `Conflict` | `Conflict`, attempt cleared |
| 400/403/404 | matching outcome | `Rejected`, attempt cleared |
| anything else | — | `Unknown`, attempt retained |

There is no client-derived `DRIVER_ACCEPTED`; canonical state remains the only assignment authority.
