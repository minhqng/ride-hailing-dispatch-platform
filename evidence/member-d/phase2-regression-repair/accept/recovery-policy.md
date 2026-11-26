# R-05 Accept recovery policy

Tested Android source checkpoint: `d76f6ef371a004b566f457b049371a047b1364bd` (tree `fdb2441794e8d9b0fa1d4075dcc9cc8021640dc2`).

The Driver server's `AcceptDriverTripService` checks the current Driver session before its operation ledger. For an authorized session it returns `Replay` only when the operation ID and serialized command match; a changed command returns `Conflict`. The Android retry therefore preserves the original operation ID, trip, reservation, matching round, Driver version and correlation ID. It does not persist or reuse a bearer token.

One reservation has at most one durable pending operation. The DataStore ledger retains up to 32 unresolved operations across distinct reservations. It rejects overflow instead of evicting uncertainty. Old-session entries remain in the ledger and cannot dispatch under a new grant. A current unrelated reservation can still submit. A new session cannot mint a second logical operation for the same reservation.

On relaunch, `reconcile` reads canonical Driver and Trip state and never sends Accept. The UI offers a separate explicit same-operation retry only for an unknown result. That retry reconciles first, checks the current grant and exact context, re-reads the canonical reserved Driver/Trip, then sends the original command. Concurrent retry taps dispatch once; another explicit status check is required to re-arm after continued uncertainty. An HTTP `Applied` or `Replay` acknowledgement remains distinct from a canonically confirmed Trip assignment.

The production Offer query is still unavailable in this candidate, so the real UI remains fail-closed without a current authoritative Offer. MockWebServer tests exercise the production Retrofit adapter and DataStore, not live authenticated two-device acceptance. Store corruption fails closed. If 32 distinct unresolved reservations accumulate, a new operation is blocked until one is conclusively reconciled; this is an explicit safety limit, not silent eviction. Old-session records are now retired server-authoritatively (below); R-05 remains **PARTIAL** until live two-device acceptance validates the flow.

## Server-authoritative stale-session retirement

`POST /driver/runtime-operations/query` (Driver auth) accepts `{"operationIds":["<uuid>", ...]}` (1..32 distinct) and returns `{"results":[{"operationId","outcome","tripId","reservationId","matchingRound","expectedVersion","correlationId","version"}]}`.

Android calls this at the start of `submit`, `reconcile` and `reconcileFor`, using the credential captured for the current grant, and only when at least one durable attempt has no authorization for its recorded session. The reservation being submitted or reconciled is excluded from the query, so a replacement session can never mint a second logical operation for the same reservation. With no current authorization or no stale attempt the query is skipped; non-2xx, transport failure or a missing body retires nothing.

| Server outcome | Android action |
| --- | --- |
| `NotFound` | Clear that stale attempt (conclusive: no committed Accept for this Driver). |
| `Committed` | Clear only when `tripId`, `reservationId`, `matchingRound`, `expectedVersion` (the original Driver version) and `correlationId` all equal the durable attempt; otherwise retain. |
| `NotOwned` | Retain (row exists for another Driver). |
| Unknown, malformed or failed | Retain. |

A full ledger (32) makes `submit` return `ContextUnavailable` instead of throwing; unresolved records are never evicted. If `reconcile` finds no attempt belonging to the current grant while a current grant exists, it returns `NoPendingOperation`; a logged-out or changed session still returns `SessionChanged`.

Targeted test receipts at the final checkpoint: `RealDriverAcceptCommandsTest` 25/25 and `DriverAcceptInteractionTest` 10/10; the backend operation query has 7/7 pure unit tests. The full JVM receipt is `validation/jvm-summary.json` (740/740 at `5265525`). Connected presentation 196/196 and app 6/6 pass at the same checkpoint; see `validation/connected-summary.json` and `validation/connected-evidence.md`.
