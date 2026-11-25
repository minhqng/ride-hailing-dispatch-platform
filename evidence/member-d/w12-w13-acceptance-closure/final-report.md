> Historical record corrected during Phase 2 repair. See the superseding [correction ledger](../phase2-review-repair/historical-evidence-corrections.md). Original bytes remain in the repair snapshot.

# Member D Phase 2 — final report

## A. Verdict

```text
D_PHASE2_ALL_D_OWNED_WORK_READY_FOR_FRESH_REVIEW
```

All D-owned implementation and executable proof gaps that the available
repository, emulator and canonical contracts permit are closed. W12/W13/W14
full acceptance remains external where noted; this verdict does not claim it.

## B. Current main and PR identities

```text
Remote main: f32aa6b14c441650242d603b039bf1f096861bd8 (tree 9f22c1a4…)
PR #101: OPEN, head 8d4f596e8882d30ab74872b694b61b79e4b31803
PR #102: OPEN, head 38437652ef213c00c0aa255d1b02ea8f3f4f1e69
PR #103: OPEN, head 11bec18b4731be40f36031680aad1a47d48e2b24
PR #104: OPEN, head 1c6ad36f491ee243c8894c929bdc22be8a5ccbb7
Issue #98: OPEN
```

No remote ref was pushed, mutated or retargeted.

## C. Reviewed W14 artifact

```text
Branch: feature/D-W14-p0-closure
HEAD: ac6456ecb60cf2d10b3f7dff4cb9579faa0e0148
Tree: ba1066cf09b2f085663e0ef6437e2616efcb3d6a
```

Verified in the existing worktree and used as the Phase 2 base. The tested W14
source checkpoint `7906c70` and its tree were not modified.

## D. New branch/worktree and ancestry

```text
Branch: feature/D-W12-W13-acceptance-closure
Worktree: D:/ride-hailing-d-w12-w13-acceptance-closure
HEAD at tested checkpoint: 3ef54c239ae656059e7f9cc18d9b54d5d8eb2c01
Tree at tested checkpoint: 5cdb3e29bd11d3e7b62c0315629a815dfd1ee320
```

Ancestry:

```text
main f32aa6b
  → original W12 commits
  → original W13 commits
  → original W14 commits
  → reviewed W14 P0 closure commits
  → ac6456e
  → d6efe0a  test: platform navigation/IME synchronization
  → 8723320  feat: pickup verification presentation states
  → 1eecce6  test: driver process recovery probe/scenarios
  → 3ef54c2  docs: platform evidence and dependencies (tested checkpoint)
  → evidence-only delivery commit (HEAD/tree in the delivery message)
```

`git rev-list --count f32aa6b..3ef54c2` = 23. The 19 inherited commits are
byte-identical ancestors; PR #102/#103/#104 heads are unchanged; remote main is
unchanged.

## E. Inherited commits and new ledger

- Original W12–W14: 13 commits.
- W14 closure: 5 executable + 1 evidence = 6.
- Inherited total: 19.
- New Phase 2: 4 commits above `ac6456e` (3 code/test, 1 evidence), plus one
  evidence-only delivery commit.

## F. F1 root cause, fix and negative control

Root cause: the gesture assertions sampled `navController.currentDestination`
immediately after the incoming Home content became visible. Predictive back
composes the incoming destination before the pop commits; the dialog absence
check had the same asynchronous boundary. The prior review's 3 failures and
ANR timeline are reproduced in `f1-navigation-reproduction.md`.

Fix: bounded polling of the committed destination (20 s) with the actual route
in the failure message; bounded dialog-absence wait; gesture cases assert the
route before visible content. The real edge swipe, visible-screen assertions,
role-correct route checks and command counters are unchanged. No sleeps,
retries, skips, direct NavController navigation, or ANR suppression.

Negative control: `homeRouteAssertionRejectsWrongDestination` starts on
`DriverTrip`, calls the corrected assertion, and requires an `AssertionError`
naming `DriverTrip`; it passed in the final ledger.

## G. Three-run stability ledger

| Run | Source | Tests | Failed | Ignored | Duration |
|---|---|---|---|---|---|
| A | tested checkpoint, cold boot | 192 | 0 | 0 | 8m30s |
| B | tested checkpoint, cold boot | 192 | 0 | 0 | 9m08s |
| C | tested checkpoint, cold boot | 192 | 0 | 0 | 9m20s |

All 192 discovered tests executed each time; XML receipt hashes are in
`validation/validation-summary.json`. Failed/superseded attempts are preserved:
PIN IME settle, superseded gesture no-commit, PIN display settle, PIN
oscillation. The superseded full-run XML was overwritten by later isolated
reruns before preservation; its Gradle log is preserved and no failure stack is retained.

## H. W12 task matrix

| Task | Classification |
|---|---|
| D-W12-01 | TEAM_DEPENDENCY (A-W12-M07 Rider PIN) |
| D-W12-02 | DONE_AND_PROVEN |
| D-W12-03 | TEAM_DEPENDENCY (A-W12-M03) |
| D-W12-04 | DONE_AND_PROVEN (typed presentation; transport outcomes are fixtures) |
| D-W12-05 | TEAM_DEPENDENCY (A-W12-M04) |
| D-W12-06 | DONE_AND_PROVEN (client guard); server positive Start TEAM_DEPENDENCY |
| D-W12-07 | DONE_AND_PROVEN |
| D-W12-08 | DONE_AND_PROVEN (real process destruction, fixture authority) |
| D-W12-09 | DONE_AND_PROVEN (Android paths); C server review pending |
| D-W12-10 | DONE_AND_PROVEN |
| D-W12-11 | TEAM_DEPENDENCY (A-W12-M05/M06) |
| D-W12-12 | DONE_AND_PROVEN |
| D-W12-13 | DONE_AND_PROVEN |

## I. PickupChallenge feasibility

No challenge entity/table/route/verification service exists. Start
unconditionally returns `412 PICKUP_VERIFICATION_REQUIRED`
(`DriverTripEndpoints.cs:75-82`); `Trip.cs:719` and `TripRecord.cs:78` are
reserved hooks. PR #101's own evidence says
`BLOCKED_BY_A_C_IMPLEMENTATION`. No client transport was invented. See
`w12/contract-feasibility.md`.

## J. Verification presentation and privacy

Seven canonical states render distinctly; Start is enabled only for a
`Verified` state bound to the current assignment, and duplicate submission of
the same PIN is blocked. Static and runtime privacy checks passed for the
Android paths; the synthetic PIN was absent from logcat, app-private storage
and UI artifacts. See `w12/verification-state-proof.md` and
`w12/privacy-audit.md`.

## K. PIN process death

`DRIVER_READY_TO_START`: launch 1 enters a synthetic PIN (6/6) and a
DEBUG-ONLY Verified seam; force-stop; relaunch in a new PID shows 0/6,
`Unverified`, Start disabled, zero VerifyPickupPin/Start. See
`w12/pin-process-death-proof.md`.

## L. W13 task matrix

| Task | Classification |
|---|---|
| D-W13-01 | DONE_AND_PROVEN |
| D-W13-02 | DONE_AND_PROVEN (fixture, preserved) |
| D-W13-03 | DONE_AND_PROVEN (fixture, preserved) |
| D-W13-04 | DONE_AND_PROVEN (AVAILABLE + active FGS) |
| D-W13-05A | DONE_AND_PROVEN (query-only fixture) |
| D-W13-05B | DONE_AND_PROVEN (fixture) |
| D-W13-06 | DONE_AND_PROVEN (fixture; authenticated challenge blocked) |
| D-W13-07 | DONE_AND_PROVEN (genuine Driver role) |
| D-W13-08 | DONE_AND_PROVEN (API 36 gestures) |
| D-W13-09 | DONE_AND_PROVEN (component/window insets) |
| D-W13-10 | DONE_AND_PROVEN (resize/recreation) |
| D-W13-11 | PARTIAL (OS background rejection NOT_RUN) |
| D-W13-12 | DONE_AND_PROVEN |

## M–P. Driver process recovery proofs

- OFFER: plan has no assignment; offer refetched (`OfferReady`), zero
  mutations, Accept/Reject `NOT_INSTRUMENTED`, expiry `NOT_IN_PORT`.
- ACCEPTED: same trip/reservation/round/assignment after new PID; zero replay.
- READY_TO_START: PIN and Verified do not survive; Start disabled.
- IN_PROGRESS: Driver ON_TRIP, same identity, zero Start/Complete/online/
  offline replay, tracking Stopped, no FGS.

All four are real `am force-stop` + new PID, with fixture authority labels.

## Q. Harness integrity and negative controls

45/45 fake-ADB wrapper contracts passed. New controls: missing marker, wrong
role, superseded assignment, unknown read, offer unavailable, assertion
machinery rejection and zero duplicate mutations. See
`w13/harness-contract-validation.md`.

## R. API 36

Gesture/predictive back, dialog dismissal, insets/edge-to-edge, IME and eight
resize/recreation cases pass within the instrumented 960×360 dp scope.
Measured safe bounds and command maps are in `platform/api36-platform-matrix.md`.

## S. F2 landscape IME

At 960×360 dp, Gboard enters its fullscreen/extract editor; the app title/Sign
In leave the accessibility tree while the IME is shown. Back restores the form
with text preserved and no submission. An alternative voice IME leaves the app
visible. Classification: `LANDSCAPE_IME = NOT_PROVEN` (environment/IME
behavior, not a demonstrated app layout defect). See `platform/landscape-ime.md`.

## T. Permission matrix

OS states applied via adb: none/approx/precise/denied/services-off/revoke-active
/background-grant-resume were observed and presented correctly. Permanently
denied and session-switch cases were NOT_RUN. See `platform/permission-matrix.md`.

## U. FGS lifecycle

Visible foreground start (foreground service record), background survival,
return, explicit stop, revoke-while-active process kill and ghost-FGS absence
are proven. OS background-start rejection, production GoOffline and session
switch are NOT_RUN. See `platform/fgs-lifecycle.md`.

## V. TalkBack

Manual Rider/Driver walks: NOT_RUN (no human observer). Automated semantics are
not substituted. Checklists remain in `platform/talkback-status.md`.

## W. Driver regression

JVM 701, Compose/instrumented 192×3 + 2 app FGS resize, OS platform harness
passes where executed. Authenticated Driver flow NOT_RUN. Layers and gaps are in
`platform/driver-regression.md`.

## X. R8 / issue #98

Build PASS, startup PASS, full runtime PARTIAL. Signed test-only APK SHA-256
`588e1f2b…`; mapping/config/usage present; historical 545 ms startup claim unverified (no retained timing receipt); login/field/back
no crash. Authenticated Rider/Driver navigation, DataStore/session,
notifications, production FGS and offer/trip/UNKNOWN in release are NOT_RUN.
Issue #98 remains OPEN. See `platform/r8-runtime-status.md`.

## Y. W06/W10/W11

```text
W06_M0: NOT_PROVEN
W10_G1_MOBILE: NOT_PROVEN
W11_RESCUE_E2E: NOT_PROVEN
```

Backend rescue exists and Android rescue state is tested, but no authenticated
two-device run was possible. The runbook is ready.

## Z. A/B/C dependency packet

See `integration/team-dependency-packet.md` (contract, owner, integration
point, acceptance scenario, blocking impact) and the two-device runbook.

## AA. Final test totals

```text
JVM: 701 tests, 0 failed, 0 errors, 0 skipped
Presentation connected ledger: 192/192, three consecutive runs
App connected: 2/2 (FGS resize/recreation)
Harness wrapper contracts: 45/45
```

## AB. Release/lint/security

`:presentation:lintDebug` PASS; `:app:assembleRelease` PASS; test-only signing
verified; no production keys/keystore committed; no clear PIN/token in evidence;
static privacy scan clean.

## AC. Evidence manifest

`evidence-manifest.json` lists 372 manifest entries (319 tracked artifact files, 53 ignored receipts in the original worktree) with size/SHA-256 and 93
external raw files. `validation/validation-summary.json` holds all totals.

## AD. Residual findings

| Severity | Finding | Owner |
|---|---|---|
| S0/S1 Android | None observed | — |
| S2 | PickupChallenge verify/positive Start absent | A/C |
| S2 | Authenticated Identity/session absent | C |
| S2 | Offer query/accept/reject wire absent | B |
| S3 | Manual TalkBack not run | D |
| S3 | Landscape IME fullscreen/extract | D/platform (NOT_PROVEN) |
| S3 | OS background-start rejection not observed | D/platform |
| S3 | R8 authenticated runtime partial | D + A/B/C |

## AE. Tested source checkpoint

```text
SHA:  3ef54c239ae656059e7f9cc18d9b54d5d8eb2c01
Tree: 5cdb3e29bd11d3e7b62c0315629a815dfd1ee320
```

This is the commit checked out (code-identical working tree) for the JVM,
connected, harness, platform and R8 validations.

## AF. Final delivery HEAD/tree

The final delivery is the **evidence-only child** of the tested checkpoint. Its
exact SHA/tree is provided in the final delivery message and equals
`git rev-parse HEAD HEAD^{tree}` in
`D:/ride-hailing-d-w12-w13-acceptance-closure`. It contains only evidence
updates; no executable source differs from the tested checkpoint.

## AG. Final readiness matrix

```text
F1_NAVIGATION_STABILITY: PASS (committed destination + visible content + counters)
F1_NEGATIVE_CONTROL: PASS
THREE_CONSECUTIVE_CONNECTED_RUNS: PASS (192/192 ×3, cold-boot isolated)

W12_PRESENTATION: PASS (all seven states; transport outcomes typed fixtures)
W12_VERIFY_PIN_TRANSPORT: TEAM_DEPENDENCY
W12_PIN_PRIVACY: PARTIAL (Android PASS; server/notification review pending)
W12_PIN_PROCESS_DEATH: PASS (fixture authority)
W12_AUTHENTICATED_ACCEPTANCE: NOT_PROVEN

W13_DRIVER_OFFER_RECOVERY: PASS (fixture/query-only)
W13_DRIVER_ACCEPTED_RECOVERY: PASS (fixture)
W13_DRIVER_READY_TO_START_RECOVERY: PASS (fixture; no server challenge)
W13_DRIVER_IN_PROGRESS_RECOVERY: PASS (fixture)
W13_PROCESS_HARNESS: PASS
W13_AUTHENTICATED_ACCEPTANCE: NOT_PROVEN
W13_SYSTEM_LMK: NOT_RUN

API36_PREDICTIVE_BACK: PASS (instrumented gesture/dialog/back)
API36_EDGE_TO_EDGE: PASS (component/window scope)
API36_RESIZABLE: PASS (instrumented resize/recreation)

LANDSCAPE_IME: NOT_PROVEN
PERMISSION_MATRIX: PARTIAL (no permanent-denial/session-switch)
FGS_LIFECYCLE: PARTIAL (no OS background rejection/GoOffline/session switch)
OS_BACKGROUND_START_REJECTION: NOT_RUN

TALKBACK_RIDER: NOT_RUN
TALKBACK_DRIVER: NOT_RUN
AUTHENTICATED_DRIVER_REGRESSION: NOT_RUN

R8_BUILD: PASS
R8_STARTUP: PASS
R8_FULL_RUNTIME: PARTIAL

JVM_FULL: PASS (701/701)
CONNECTED_FULL: PASS (192/192 ×3)
LINT: PASS
RELEASE_BUILD: PASS

W06_M0: NOT_PROVEN
W10_G1_MOBILE: NOT_PROVEN
W11_RESCUE_E2E: NOT_PROVEN

D_W12: PARTIAL
D_W13: PARTIAL (D-owned work complete; authenticated acceptance open)
D_W14: PARTIAL

D_OWNED_S0_S1: NONE

TEAM_G1: NOT_PROVEN
TEAM_M2: NOT_PROVEN
REAL_TWO_DEVICE_E2E: NOT_RUN
PHYSICAL_DEVICE_PROOF: NOT_RUN
PRODUCTION_RELAY: NOT_AUTHORIZED

ORIGINAL_19_COMMITS: PRESERVED
ORIGINAL_PRS: UNCHANGED
REMOTE_MAIN: UNCHANGED

READY_FOR_FRESH_REVIEW: YES
W15_ENTRY_GATE: BLOCKED
```

## AH. Next action

```text
START_FRESH_D_PHASE2_INDEPENDENT_REVIEW
```

## AI. Git/worktree cleanliness

The tested checkpoint and evidence-only commit are on a clean worktree; no
remote push, PR mutation, merge, tag or history rewrite occurred. The test
keystore and APKs live outside the repository.
