# Member D quality closure validation

Date: 2026-11-25 (Asia/Saigon). Local delivery only.

## A. Verdict

`D_W14_P0_SOURCE_READY_FOR_FRESH_REVIEW`

Known D-owned source defects repaired and regression gates pass. No unresolved
D-owned S0/S1 was found in the inspected scope. This is source readiness; full
canonical platform, manual, backend and physical-device acceptance remains open.

## B–E. Repository and preserved ancestry

Remote GitHub state rechecked read-only on 2026-11-25:

| Ref | SHA / state |
|---|---|
| main | f32aa6b14c441650242d603b039bf1f096861bd8 |
| main tree | 9f22c1a44f93c88e1dfc4bd755be74ee2a53188d |
| PR102 | OPEN, 38437652ef213c00c0aa255d1b02ea8f3f4f1e69, base main |
| PR103 | OPEN, 11bec18b4731be40f36031680aad1a47d48e2b24, base feature/D-W12-pin-entry-presentation |
| PR104 | OPEN, 1c6ad36f491ee243c8894c929bdc22be8a5ccbb7, base feature/D-W13-process-death-api36 |

Local branch: `feature/D-W14-p0-closure`; worktree:
`D:/ride-hailing-d-w14-p0-closure`. Exact base is PR104 head above.
Original 13 commits are retained as unchanged commit objects and ancestors;
no rebase, amend, merge, squash, push, PR mutation or worktree deletion occurred.
Other worktrees and main are untouched. The original ledger is in the manifest.

## F. New local commit ledger

All commits use the real author/committer identity supplied by the user. No
impersonation, AI attribution or artificial Co-authored-by trailer was added.

| Commit | Subject |
|---|---|
| 34f17c017449b0fc2a2a56546011bcae564b4c81 | fix(android): preserve booking input and compact action reachability |
| 0fd30bf28949bb056c1a84c71fd6ed45ea77840f | fix(android): keep recovery actions reachable with large text |
| e95840fe56ca11c9ee71cc60caaa79b7b981bcb0 | test(android): check core accessibility and preserve test results |
| ee222f7a4d049698ba3abbeb06851bdafe821668 | fix(android): keep disabled controls readable and loading states accessible |
| 7906c7030d779864535f723bdf199c3b416b5ef9 | test(android): scroll critical actions into view before tapping |

A final `docs(android): record quality evidence and acceptance dependencies`
commit contains this report, receipts, manifest, maintainer README and journal.
Its exact SHA/tree is reported after commit in the delivery response; this file
cannot embed its own containing commit hash without recursion.

## G. All canonical W14 tasks

[Task matrix D-W14-01 through D-W14-13](task-matrix.md). Each row distinguishes
source, fixtures, real OS evidence and remaining canonical acceptance.

## H–J. Booking defects and native map

[Findings and reproductions](findings-and-reproductions.md),
[native layout proof](map-layout-proof.md),
[readiness/provider limitations](map-recovery-and-provider-limits.md).

K1 reproduced on the original APK at 960x360dp: center swipes pan the tall map,
while a demonstrated gutter swipe reaches Submit. Observed severity S2. The
repair bounds the map to window height, provides explicit Hide/Show controls,
wraps selections and scrolls journey/manual content. Real before/after captures
and bounded interaction tests support the repair.

K2 original parser failed the invalid-longitude negative control. Strict summary
parsing now rejects raw181 instead of displaying normalized-179. Canonical submit
validation, use-case ownership and same-key retry are unchanged.

K3 fresh native tiles rendered; the historical TLS issue did not reproduce.
Offline real style loading remained LOADING with usable retry/hide/manual entry.
Style-ready is not tile completion. Camera continuity, actual failed callback,
partial tiles and TLS behavior remain limited/unproven; no SDK/provider swap,
fake readiness delay or fabricated booking was introduced.

## K–M. Accessibility, adaptive layout and lifecycle

[Eight-surface coverage](accessibility-matrix.md),
[compact/adaptive results](compact-adaptive-matrix.md),
[Activity recreation proof](activity-recreation-proof.md).

All 40 new core-state cases pass strict WARNING/ERROR checks. Three existing
smokes pass, and the real undersized negative control reports violations.
Trip Detail is the actual production placeholder, Pickup PIN an isolated
component, and native map is excluded from deterministic ATF fixtures. These
limits prevent an exhaustive accessibility or business completeness claim.

Final full presentation run: API36, 960x360dp, density320, fontScale1, 189/189.
Sidecars independently record that actual profile. The initial phone run exposed
12 offscreen interaction assumptions; legal scroll/display assertions repaired
the tests while preserving event/state oracles. Eight permission presentation
cases pass after the four-target visibility reproduction.

Supplemental actual window2160x1920px at420dpi (~823x731dp): Booking layout3/3;
real OS-FGS resizing2/2 records width823->658 and sw658. Activity recreation is
proven by identity assertions and retained ViewModel/input/request counts.
The distinct process probe uses force-stop/newPID, not Activity recreation or LMK.
Large-font constrained cases use fontScale2. IME/insets tests assert real bounds;
this is not a complete physical all-flow display/keyboard matrix.

## N–Q. Manual and platform gates

[TalkBack checklists](manual-talkback.md): Rider NOT_RUN; Driver NOT_RUN.
[Permission/FGS matrix](permissions-fgs-matrix.md): complete permission matrix
NOT_RUN; full lifecycle acceptance NOT_RUN. Bounded real visible-start,
notification/service observation, resize/recreation and active-FGS force-stop
subsets pass under fixture authority. OS background-start rejection was not
observed. No authenticated availability or real location upload is inferred.
[Driver regression](driver-regression.md): local contracts/presentation pass;
authenticated full Driver flow NOT_RUN. Missing PIN/server authority is preserved.

## R. Optimized release

[R8 runtime status](r8-runtime-status.md): BUILD PASS, STARTUP PASS,
FULL_RUNTIME PARTIAL. Final test-signed optimized release cold-starts Login on
API36, signature verifies, PID survives capture, no observed package crash.
Debug hosts are absent from release manifest. Issue98 remains OPEN. Role,
network/session, notification and Driver runtime acceptance remains unexecuted.

## S–T. W12/W13 exact gaps

[Complete W12-01..13 and W13-01..12 matrices and Phase2 test plan](w12-w13-gap-handoff.md).
W12 verification transport and canonical verified snapshot are team dependencies;
Start remains guarded by server412. Wrong/expired/revoked integration and genuine
READY_TO_START process proof remain open. W13 OFFER/ACCEPTED/READY_TO_START
scenarios are absent; historical IN_PROGRESS proves Rider recovery, not Driver.
Fresh API36 navigation/insets/large-window and active-FGS receipts strengthen
local evidence without closing authenticated, LMK or OS rejection requirements.

## U–W. Fresh validation receipts

Tested source SHA: `7906c7030d779864535f723bdf199c3b416b5ef9`.
Tested source tree: `e22e2625040510d0b5ab70f86a96b95e6e5022a6`.
The final documentation commit changes no build input/source/test behavior.

| Gate | Tests | Failures / errors / skipped | Receipt |
|---|---:|---|---|
| domain JVM | 61 | 0 / 0 / 0 | artifacts/jvm-domain.xml |
| data JVM | 190 | 0 / 0 / 0 | artifacts/jvm-data.xml |
| presentation JVM | 417 | 0 / 0 / 0 | artifacts/jvm-presentation.xml |
| app JVM | 28 | 0 / 0 / 0 | artifacts/jvm-app.xml |
| full presentation connected | 189 | 0 / 0 / 0 | artifacts/final-presentation.xml |
| supplemental Booking large window | 3 | 0 / 0 / 0 | artifacts/large-window-final.xml |
| app OS-FGS resize/recreation | 2 | 0 / 0 / 0 | artifacts/fgs-resize-final.xml |

JVM total696. Presentation189 includes core40 and other focused suites; do not
add their overlapping subset runs to distinct test totals. Connected194
executions above represent191 distinct test cases (Booking3 repeated at large
window). All counts are parsed from actual testcase elements/JUnit attributes.

Final JVM/build command from android/, exit0:

```text
./gradlew.bat :domain:test --rerun :data:testDebugUnitTest --rerun :presentation:testDebugUnitTest --rerun :app:testDebugUnitTest --rerun :app:assembleDebug :app:assembleRelease :app:assembleDebugAndroidTest :presentation:lintDebug --no-daemon --max-workers=2 --console=plain
```

Receipt: artifacts/final-head-jvm-release-lint.txt. Earlier forced no-cache
source gate also executed294 tasks: artifacts/final-source-all-gates.txt.
Connected commands use `:presentation:connectedDebugAndroidTest` (full), then
class filters for BookingCompactLayoutTest and `:app:connectedDebugAndroidTest`
for TrackingWindowResizeTest, with `--no-daemon --max-workers=2 --console=plain`
and `-Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true`. Exact
commands/exits appear in their text receipts. Process harness exit0 includes
CLEANUP_RESULT=PASS. R8 commands/receipts and artifact hashes are indexed.

Lint PASS: zero errors, five warnings (EmptySuperCall2, ModifierParameter3),
one AutoboxingStateCreation hint. Existing compiler/deprecation/native-symbol
warnings remain visible; no suppression hides them. Debug, release/R8 and test
APK packaging pass. Toolchain: Gradle9.6.0, AGP9.4.1, Kotlin2.4.20,
Compose BOM2026.09.00/UI1.12.1, compileSdk37, targetSdk36, JVM toolchain17,
launcher JDK21.0.12_9, build-tools36.0.0.

Device: task-owned W14_API36, emulator-5554, Google APIs x86_64 API36 image
revision7; official downloaded image SHA1 c6bf44bdcd885bb902b4ba752d111a073ad7a817.
Host GPU,4vCPUs,4GB RAM; physical1080x1920/density420, overrides recorded per run.
All owned emulator/Gradle processes are stopped after checks; no everyday device
or physical telemetry was used. Worktrees remain present.

## X–Y. Quality and evidence integrity

[Test-quality/review audit](test-quality-and-review.md) and
[evidence manifest](evidence-manifest.json). Failed coordinate, recovery,
contrast, loading-semantics, offscreen-action and infrastructure receipts remain.
API37 Espresso incompatibility, SystemUI ANR, old host-listener concurrency loss,
optional configuration diagnostic and interrupted large-window run are not
misclassified as clean product results. Minimal paired host engine/listener1.0.7
fixes result collection; no application runtime dependency is injected.

Committed receipts retain results/counts; machine-home/worktree strings are
redacted with explicit placeholders, logs decoded to UTF8 with normalized whitespace, and JVM XML aggregate
hostname attributes removed. Screenshots are actual untouched captures. Raw
local originals/APKs remain ignored. Manifest SHA256 values bind sanitized
receipts, source files and actual local package artifacts. No APK, keystore,
production credential, JWT, clear PIN or personal coordinate is committed.

## Z–AA. Residuals and cross-team reviews

- S2/native limitation: style readiness cannot certify tiles/camera continuity;
  explicit retry/manual fallback remains available. TLS failure not reproduced.
- Acceptance gaps: real TalkBack, complete permission/FGS matrix and optimized
  runtime paths remain open. Trip Detail remains a placeholder; no fake states.
- Team dependencies: A Rider/PIN challenge/state mapping, B Driver assignment/
  offer/Start/Complete authority, C session/notification/privacy runtime review.
  Cross-team G1/M2 and physical two-device E2E are not proven. No messages or
  review requests were posted. No W15 benchmark/W16 tag or relay activation.

## AB. Final status matrix

```text
W14_MAP_LAYOUT: PASS
W14_COORDINATE_VALIDATION: PASS
W14_NATIVE_MAP: PARTIAL
W14_MAP_FAILURE_FALLBACK: PASS
W14_ACCESSIBILITY_AUTOMATED: PARTIAL
W14_TALKBACK_RIDER: NOT_RUN
W14_TALKBACK_DRIVER: NOT_RUN
W14_TOUCH_TARGETS: PARTIAL
W14_NON_COLOR_STATUS: PASS
W14_COMPACT_320DP: PASS
W14_LARGE_WINDOW: PASS
W14_ACTIVITY_RECREATION: PASS
W14_PERMISSION_MATRIX: NOT_RUN
W14_FGS_LIFECYCLE: NOT_RUN
W14_DRIVER_REGRESSION: NOT_RUN
R8_BUILD: PASS
R8_STARTUP: PASS
R8_FULL_RUNTIME: PARTIAL
JVM_TESTS: PASS
INSTRUMENTATION: PASS
LINT: PASS
DEBUG_BUILD: PASS
RELEASE_BUILD: PASS
D_W12_SOURCE: PARTIAL
D_W12_CANONICAL_ACCEPTANCE: TEAM_DEPENDENCY
D_W13_SOURCE: PARTIAL
D_W13_CANONICAL_ACCEPTANCE: TEAM_DEPENDENCY
TEAM_G1: NOT_PROVEN
TEAM_M2: NOT_PROVEN
PHYSICAL_TWO_DEVICE_E2E: NOT_RUN
PRODUCTION_RELAY: NOT_AUTHORIZED
ORIGINAL_13_COMMITS: PRESERVED
PR_102_UNCHANGED: YES
PR_103_UNCHANGED: YES
PR_104_UNCHANGED: YES
MAIN_UNCHANGED: YES
READY_FOR_FRESH_REVIEW: YES
```

PASS entries apply to the explicitly executed scopes above. In particular,
fallback PASS does not assert a fresh native FAILED callback/TLS reproduction;
large-window PASS does not assert all physical tablet flows.

## AC. Next action

`START_FRESH_D_W14_INDEPENDENT_REVIEW`

## AD. Delivery revision and cleanliness

The exact final commit/tree and post-commit cleanliness are verified and reported
in the final delivery message. The manifest binds tested source separately from
the documentation descendant. All original worktrees are retained, no remote
write occurred, and no required source/test change remains pending.
