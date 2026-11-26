> Superseded initial preflight: the user subsequently supplied the complete independent review and a truthful Git identity. Active repair status is in the plan and final repair report. This record preserves what was known before that reply.

# D Phase 2 repair preflight — 2026-11-25

## A. Verdict

`BLOCKED`

This is an incomplete preflight, not a repair delivery or acceptance report.
The complete latest independent Phase 2 review required by section 3 of the
repair brief was not found in the candidate, supplied attachments, or the
inspected older W14 review directory. Its location has been requested. Complete
canonical-document inspection and implementation remain outstanding.

Git Author/Committer identity also does not resolve; a truthful name/email has
been requested before commits. Application source has not been changed. No new
Android regression, build, device reproduction, or platform proof was executed.

## B–F. Git isolation and preservation

Remote identities freshly fetched from origin:

| Ref | SHA |
|---|---|
| main | f32aa6b14c441650242d603b039bf1f096861bd8 |
| PR 101 head | 8d4f596e8882d30ab74872b694b61b79e4b31803 |
| PR 102 head | 38437652ef213c00c0aa255d1b02ea8f3f4f1e69 |
| PR 103 head | 11bec18b4731be40f36031680aad1a47d48e2b24 |
| PR 104 head | 1c6ad36f491ee243c8894c929bdc22be8a5ccbb7 |

Original candidate and current repair-branch HEAD:

```text
HEAD bb34a69dac1b6c037c531ddf3fd718b52df28aaa
TREE ca2835e0654e48455876c320714e2c41290a221d
PARENT 3ef54c239ae656059e7f9cc18d9b54d5d8eb2c01
```

Created `leader/repair-d-phase2-review-findings` at
`D:/ride-hailing-d-phase2-repair` directly from the exact candidate.
`git rev-list --count f32aa6b..bb34a69` returned 24. No inherited commit object
was changed. All seven pre-existing worktrees were clean at initial inspection;
none was edited. No new commits or authorship claims exist. No remote mutation
was performed; fetch changed only local tracking refs.

## G–J. Preliminary Accept contract inspection

Executable source inspected:

- `backend/src/Services/Driver/Api/DriverRuntimeEndpoints.cs`
- `backend/src/Services/Driver/Application/AcceptDriverTripService.cs`
- `backend/src/BuildingBlocks/Messaging/DriverRuntimeContracts.cs`
- `backend/src/Gateway/MobileAuthorityRoutes.cs`
- Android Driver API, Offer domain/query/ViewModel, DI, session store, and HTTP
  credential factory boundaries.

| Element | Observed contract |
|---|---|
| Method/path | POST `/driver/trips/{tripId:guid}/accept` |
| Body | operationId, reservationId, matchingRound, expectedVersion, correlationId |
| Reply | outcome, nullable version |
| Actor | authenticated subject; never a client-selected Driver body field |
| Session | `driver_session_id` claim and parseable `driver_session_epoch` claim; checked against Driver row |
| Success | Applied/Replay, HTTP 200; acknowledges Driver operation, not canonical Trip convergence |
| Rejections | ValidationFailure 400, Unauthorized 403, NotFound 404, Conflict 409 |
| Uncertainty/dependency | UnknownOutcome/DependencyUnavailable map to 503 |
| Idempotency | exact serialized command for Accept operationId; mismatched replay conflicts |
| Assignment fence | reserved status, trip, reservation, Driver version, reservation history and matching round |
| Gateway | GET/POST `/driver/{**path}` forwards to configured Driver service; authenticated principal required |

`PreconditionFailed` maps to 412 in the shared endpoint mapper; it was not
observed as an outcome returned by AcceptDriverTripService itself. Runtime
configuration and authenticated reachability have not been executed.

Android `DriverApiService` has no Accept endpoint. `DriverOfferRef` contains
only tripId and explicitly carries no business authority. `DriverStateDto`
lacks matchingRound. `SessionState.Authenticated` carries role only. The
default request credential provider returns no credential. Consequently, the
production Offer action cannot safely be enabled from these fields alone.

The adapter, durable identity/reconciliation, session-aware command lifecycle,
ViewModel fencing, and required tests are NOT IMPLEMENTED in this preflight.
The backend integration test specified in the brief remains to be inspected
and executed where feasible.

## K–Q. Recovery oracle inspection

The retained historical receipt
`w13/harness/process-kill-summary-DRIVER_MISSING_MARKER-20261125-102401.md`
contains a post-force-stop line with `assigned=none`, `ui=Accepted`,
`canUnable=true`, `destination=DriverHome`, and a PASS classification.

Source confirms that DriverRecoveryProbeActivity constructs DriverTripViewModel
with constant trip/driver/reservation IDs for DriverDefault, even when no
assignedTripId exists. It reports scenario constants and computes a destination
string. The harness expects Accepted for ACCEPTED_MISSING_MARKER and its
negative-control check only requires assigned=none. StartupNavigation routes
Driver recovery through DriverGraph; it does not establish the probe's claimed
automatic DriverTrip route.

This is confirmation from source and retained receipts. It is NOT a fresh device
reproduction and does NOT establish a production recovery-coordinator defect.
Actual navigation integration, independent identity comparisons, all scenarios,
measured Accept counters, and required negative controls remain unexecuted.

## R–S. Pickup UX and privacy

Production DriverTripScreen uses PickupVerificationState presentation text
without hosting PickupPinEntry. The unavailable production UX and cross-path
button/IME tests remain to be repaired and verified. No business guard or
privacy behavior has been changed. No PIN value was logged by this preflight.

## T–U. Historical evidence findings

See [audit receipt](historical-integrity-audit.json) for file-level results.

The historical manifest contains 372 entries excluding itself. Git HEAD
contains only 320 files under that evidence directory, including the manifest.
The protected original worktree contains 373 files. All 53 manifest-listed
files absent from Git are available in that original worktree with matching
hashes; they are ignored `.log` receipts. Thus the statement “373 committed
files” cannot be reproduced from the exact commit. Disk presence and Git
membership must be distinguished in the repair ledger.

231 tracked Git blobs differ from their manifest hashes. A sampled
`platform/raw/permission-fgs/denied.json` is 611 bytes in Git versus 633 bytes in
the original worktree: converting original CRLF to LF produces exactly the Git
blob. The receipt classifies every mismatch against original bytes and this
normalization; do not treat a manifest written over original working-tree bytes
as an immutable Git-blob manifest.

All 93 external paths exist; 92 hashes match. The changed external path is
`D:/d-w12-w13-session-raw/emulator-5556-platform.log`. The original manifest
has not been altered. Exact old-byte recovery has not yet been investigated.

Known current-document references to connected-summary.json, jvm-summary.json,
and platformproof-run1.txt remain to be corrected to genuine retained artifacts.
The historical Accept=NOT_INSTRUMENTED limitation, unsupported fresh-coordinator
claim, 545ms startup claim, and missing failed-run XML also remain to be corrected
additively. No new runtime or historical failure observation is invented here.

## V–AD. Platform, release, regression and ownership

`adb devices -l` returned no attached devices. No emulator or Gradle daemon was
started by this task. Two pre-existing Java processes were observed and left
alone. Permanent denial, session/logout/FGS fencing, explicit rotation, true
sw600, background OS rejection, landscape IME, R8, lint, JVM, connected tests,
wrapper contracts, and two-device integration have NOT RUN in this preflight.
Prior reported totals are historical claims, not final checkpoint results.

TalkBack Rider/Driver remain NOT_RUN. W12/W13/W14 full acceptance is BLOCKED;
W15 entry remains BLOCKED. No production relay was authorized. Team dependency
ownership and W08 notification intake remain to be verified against the complete
canonical documents. No notification scope expansion was made.

## AE. New preflight evidence

[New manifest](evidence-manifest.json) covers only this additive report and the
audit receipt, with byte size/SHA-256. It excludes itself and does not supersede
the historical manifest. It also records the plan as an explicit repository
reference. This preflight is uncommitted pending truthful Git identity.

## AF. Residual findings

1. F-01 and F-02 remain material source/test-integrity blockers.
2. F-03 production unavailable UX remains unrepaired.
3. F-04/F-05 correction and durable snapshot/validation implementation remain
   incomplete; the new Git-membership discrepancy requires explicit treatment.
4. F-06 device/platform and manual acceptance are pending.
5. Required independent review input and Git commit identity are missing.

## AG–AH. Checkpoints and equivalence

No new tested executable checkpoint exists. The supplied historical tested
checkpoint is `3ef54c239ae656059e7f9cc18d9b54d5d8eb2c01`, tree
`5cdb3e29bd11d3e7b62c0315629a815dfd1ee320`; its results were not rerun here.

Current HEAD/tree/parent are recorded in B–F above. `git diff --name-only
3ef54c239ae656059e7f9cc18d9b54d5d8eb2c01 HEAD` lists only historical manifest,
final-report, and validation-summary evidence files. The new preflight introduces
no executable changes. There is no final evidence commit and no claim that one
exists.

## AI–AK. Readiness and next action

```text
D_OWNED_MATERIAL_SOURCE_BLOCKERS: PRESENT
D_OWNED_TEST_INTEGRITY_BLOCKERS: PRESENT
D_OWNED_PLATFORM_GAPS: PRESENT
D_MANUAL_ACCEPTANCE_PENDING: YES
TEAM_DEPENDENCIES: PRESENT
D_W12_FULL_ACCEPTANCE: BLOCKED
D_W13_FULL_ACCEPTANCE: BLOCKED
D_W14_FULL_ACCEPTANCE: BLOCKED
TEAM_G1: NOT_PROVEN
TEAM_M2: NOT_PROVEN
REAL_TWO_DEVICE_E2E: NOT_RUN
PRODUCTION_RELAY: NOT_AUTHORIZED
ORIGINAL_24_COMMITS: PRESERVED
ORIGINAL_PRS: UNCHANGED
REMOTE_MAIN: UNCHANGED
REMOTE_MUTATION: NONE
READY_FOR_FRESH_REVIEW: NO
W15_ENTRY_GATE: BLOCKED
```

All detailed repair PASS/FAIL gates remain unassessed: no unexecuted gate is
assigned PASS and no test is represented as having run and failed. This report
does not substitute for the mandatory final repair readiness matrix.

Next action: `CONTINUE_D_TARGETED_REPAIR`, beginning with the complete independent
review and remaining canonical inspection. Commit only after truthful identity
is supplied. Final worktree contains additive uncommitted preflight records;
the candidate HEAD and all existing executable files are unchanged.
