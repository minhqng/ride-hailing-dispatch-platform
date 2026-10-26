# Rider Home Activity recreation verification

## Result and scope

Build-slice self-review on 23 October 2026 (Asia/Saigon): **REPAIR REQUIRED**.
The three new Rider Home scenarios passed on an actual API 36 emulator. The
required full presentation instrumentation gate failed on an existing Driver
permission test, reproduced in isolation. No independent review or Git delivery
has occurred. Week 9 is not complete.

Canonical mapping: D-W09-08a, the first component-level part of D-W09-08.
The authority boundaries come from docs/01 (RHI-019, RHI-020, RHL-005 and
section 6.16), docs/02 sections 5.3 and 6.3-6.5, docs/03 section 12.7, and
docs/05D section 13. The other product/execution documents were checked as well.
Backend Trip results remain canonical; a recovery marker supplies no authority.

This proves the unchanged Home component with an Activity ViewModelStoreOwner.
It does not prove production RiderGraph/NavBackStackEntry restoration, resize,
process death, startup recovery, persistent marker recovery, production network
integration, trusted Identity, account switching, or Driver recovery. Repository
responses are instrumentation fixtures, not live backend observations.

## Baseline and preservation

- Worktree: `D:\Projects\ride-hailing-dispatch-platform-W09-S2`.
- Branch: `feature/D-W09-activity-recreation-proof`.
- HEAD and fresh `origin/main`: `5db76474d0b757b4e4484c47e6f5e809bca9cad1`.
- The branch/worktree did not exist before this task. Native Git created the
  requested isolated worktree directly from `origin/main`; no stale local main
  or unmerged branch was imported.
- PRs #64, #65, #66, #67 and #68 remained open/unmerged at final inspection.
- The original `D:\Projects\ride-hailing-dispatch-platform-W09` stayed clean on
  `feature/D-W09-process-recovery` at
  `d2f7d14d4190425a0e4923c8b91a866ee8499661`; all five S1 fingerprints matched.
- The 133 tracked production/main and build-toolchain files fingerprinted before
  implementation retained identical SHA-256 values. All tracked files also
  remained unchanged according to Git. No existing instrumentation test changed.
- Four new files comprise the effective artifact: the debug host, debug manifest,
  new instrumentation class and this record. They remain untracked and unstaged.

## Skills and initial audit

Actually loaded and applied: `ak-fable-thinking`, `ak-scout`, `ak-worktree`,
`ak-mobile-development`, `ak-scenario`, `ak-test`, and `ak-code-review`.
Relevant references loaded: coding-taste, mobile-android, implementation-checklist,
practical-principles-for-setting-up-and-running-tests, test-execution-workflow,
and spec-compliance-review. This was inline implementation/self-review, without
an independent reviewer or claimed skill-script execution.

The audit verified lifecycle-aware state collection, normal Compose `viewModel()`
lookup, the concrete real Home factory, the initial `getActiveTrip()` call,
domain repository interfaces, RiderGraph ownership, all existing presentation
instrumentation classes, Gradle/runner configuration, manifests, and Android CI.
There was no presentation main manifest or debug source set before this change.

Dependency insight resolved `androidx.test:core:1.6.1` on
`debugAndroidTestCompileClasspath`, transitively through existing test dependencies.
The new class compiled and packaged using that classpath. No dependency, version,
Gradle file, CI workflow, or production source modification was necessary.

Scenario design covered timing, state transition, environment, remote failure,
identity integrity, and component integration. User-role/account variants, input
extremes, scale, compliance, and business/payment rules were excluded because
this isolated component proof exposes none of those flows. Real authorization
and persistent recovery are explicit missing proof, not simulated successes.

## Harness and observable oracles

`RiderHomeLifecycleTestActivity` is debug-only, non-exported, has no intent filter
or configuration-change interception, and installs its own themed production
Home composition on every `onCreate`.

Its default provider factory counts actual creations and delegates to the real
`RiderHomeViewModel.Factory`. The screen uses normal `viewModel()` lookup. The
debug fixture bridge contains repository interfaces and thread-safe observation
counters only. Activity and ViewModel references exist only in test-local
observations, never in the bridge. Repository doubles live in `androidTest`.

`createEmptyComposeRule()` does not auto-launch an Activity. Fixtures are installed
before explicit `ActivityScenario.launch()`. GET entry and creation count one
are asserted before the test observes the default-key ViewModel. The test checks
the counter again afterward, so observation cannot silently create another model.

All tests assert actual reference inequality for the two Activities and reference
identity for the ViewModel. The pending case leaves the original deferred GET
suspended across recreation, observes zero completed reads, then releases that
same response. The new UI displays its canonical result.

Tests use the real Android Main dispatcher, `CompletableDeferred`, atomic counters,
Compose semantics, and bounded waits (10 seconds for explicit conditions). No
arbitrary sleeps or dispatcher replacement are used. Each scenario closes before
its bridge is cleared, including assertion failure paths.

### Focused device observations

Activity/ViewModel numbers below are runtime identity hashes for evidence; the
tests themselves compare object references. Canonical ID ends in `a1`; the
different non-authoritative marker ends in `b2`.

| Case | Activity before -> after | ViewModel before/after | Observed behavior |
|---|---|---|---|
| Confirmed Trip | 150085230 -> 174535503 | 152303483 | Canonical ID and MATCHING state retained; active-trip callback emitted canonical ID |
| Pending GET | 147845724 -> 95299025 | 126108128 | Same original suspended GET delivered canonical ID/state after recreation |
| Failed GET | 159023654 -> 180152050 | 61478725 | Marker retained; checking true; canonical state null; active-trip and booking actions absent |

For every case: ViewModel creations **1**, active GETs **1**, completed GETs **1**,
CreateRide **0**, cancellation **0**, by-ID GET **0**, recovery mutations **0**.
The marker remained unchanged. Fixture marker initialization precedes observation
and is not counted as recovery behavior. The three cases also passed within the
full suite; fresh full-suite identities/counters were captured separately.

No historical RED against production was attempted or claimed. The unchanged
production component passed the new proof immediately.

## Device and process evidence

- AVD: `Pixel_8`; serial: `emulator-5554`; API: **36**; x86_64.
- Build: `google/sdk_gphone64_x86_64/emu64xa:16/BE2A.250530.026.D1/13818094:user/release-keys`.
- adb reported `sys.boot_completed=1` and SDK `36` before device execution.
- No emulator was running before this task. WHPX was available.
- Owned launch PID: **19852**, port **5554**. Launch arguments were
  `-avd Pixel_8 -port 5554 -no-snapshot -no-window -no-audio -no-boot-anim`.
- After tests, `adb -s emulator-5554 emu kill` returned **0**. Final inspection
  found no emulator/qemu process and no connected device. The emulator's temporary
  shutdown helper exited as well. Preexisting adb/compiler daemons were preserved.

## Executed gates

All wrapper invocations ran from the new worktree's `android` directory.
Verification tasks used `--rerun-tasks --no-build-cache --console=plain`.
SDK location was provided through a process environment variable; no local
configuration file was added to the repository.

| Gate | Actual result | Exit |
|---|---|---:|
| AndroidTest compile/package | Both requested tasks successful | 0 |
| Focused recreation class | 3 tests, 0 failures/errors/skips | 0 |
| Full presentation instrumentation | 38 tests: 37 passed, 1 failed; 0 errors/skips | 1 |
| Existing failing Driver method in isolation | 1 test, 1 failure, 0 errors/skips | 1 |
| Full JVM | 422 passed; 0 failures/errors/skips | 0 |
| Lint | 0 errors; data 0, presentation 4, app 18 warnings | 0 |
| Debug and unsigned release assembly | Both APKs produced | 0 |
| Release separation inspection | Debug host present in debug, absent from release | 0 |

JVM XML totals: domain **49**, data **149**, presentation **209**, app **15**.
The 10-test difference from S1's 432 is expected: PR #68's seven race tests and
three additional DataStore tests remain unmerged. No count was forced.

Full connected XML by class: Login **4/0**, Resilience **3/0**, Driver permission
**8/1**, Rider ActiveTrip **12/0**, Rider Booking **8/0**, new recreation **3/0**
(tests/failures). XML wrappers were parsed through their actual testsuite nodes.

Compiler output also contains existing production warnings and legacy Compose
test-rule deprecation warnings, including the new rule using the existing API
pattern. No dependency/API migration was bundled to suppress those warnings.

Commands, in execution order:

```powershell
.\gradlew.bat :presentation:dependencyInsight --configuration debugAndroidTestCompileClasspath --dependency androidx.test:core --console=plain
.\gradlew.bat :presentation:compileDebugAndroidTestKotlin :presentation:assembleDebugAndroidTest --rerun-tasks --no-build-cache --console=plain
.\gradlew.bat :presentation:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=dev.ridehailing.mobile.presentation.rider.home.RiderHomeActivityRecreationTest" --rerun-tasks --no-build-cache --console=plain
.\gradlew.bat :presentation:connectedDebugAndroidTest --rerun-tasks --no-build-cache --console=plain
.\gradlew.bat :presentation:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=dev.ridehailing.mobile.presentation.driver.home.DriverHomePermissionScreenTest#blockedGoOnline_showsHonestReason" --rerun-tasks --no-build-cache --console=plain
.\gradlew.bat :domain:test :data:testDebugUnitTest :presentation:testDebugUnitTest :app:testDebugUnitTest --rerun-tasks --no-build-cache --console=plain
.\gradlew.bat lint --rerun-tasks --no-build-cache --console=plain
.\gradlew.bat :app:assembleDebug :app:assembleRelease --rerun-tasks --no-build-cache --console=plain
```

Execution ran from 23:37:37 through 23:44:04 Asia/Saigon, with subsequent integrity
and release inspections. Logs and immutable per-gate XML copies were generated by
this task under `%LOCALAPPDATA%\Temp\D-W09-S2-build-20261023-233412-codex`.
They are local, uncommitted artifacts, not public CI evidence. Important records:

- `gate-results.jsonl`: actual arguments, times and process exit codes.
- `instrumentation-focused-xml/debug/TEST-Pixel_8(AVD) - 16.xml`.
- `instrumentation-full-xml/debug/TEST-Pixel_8(AVD) - 16.xml`.
- `instrumentation-existing-failure-xml/debug/TEST-Pixel_8(AVD) - 16.xml`.
- Per-module `jvm-*-xml/`, `jvm-summary.json`, and `lint-summary.json`.
- Focused/full observation logs, `device-readiness.json`, ownership/cleanup JSON,
  `release-separation.json`, and `production-source-before.json`.

Existing Android CI covers JVM/lint/debug assembly, but does not compile or run
instrumentation. No S2 CI run or CI artifact is claimed for this uncommitted work.

## Required-gate finding

**MEDIUM — existing Driver permission test fixture contradicts authority precedence.**

Location: `android/presentation/src/androidTest/kotlin/dev/ridehailing/mobile/presentation/driver/home/DriverHomePermissionScreenTest.kt:132-141`.
The fixture sets backend availability and denied permission but leaves
`driverState=null`. Line 141 expects
`Cannot go online: Location permission must be granted.`.

Production `DriverHomeScreen.kt:522` checks missing Driver authority before
permission at line 524, producing
`Cannot go online: Driver authority state is not yet loaded. Tap Refresh.`.
`DriverHomeUiState.kt:54` also requires canonical OFFLINE state for eligibility.
Both production logic and the failing existing test are unchanged from main.

The full suite and a one-method run independently reproduce the same missing-node
assertion at test line 141. The isolated run launches no Rider Home lifecycle
host, so the failure does not depend on a new Home fixture or test ordering.

Consequence: the mandatory full instrumentation gate is red; this slice cannot
be reported ready for independent review under the requested acceptance gate.
Smallest proposed separate repair: supply canonical OFFLINE DriverState in that
test's fixture so it isolates denied permission, following its adjacent eligible
case. Preserve production fail-closed precedence. This existing-test repair is
outside the four-file authorized scope and was not performed.

## Release separation

The actual packaged debug manifest contains one host with exported=false, zero
intent filters and no configChanges override. The actual packaged release
manifest contains no lifecycle host. Debug runtime classes.jar contains the
Activity, factory delegate and bridge; release runtime classes.jar contains none.
Debug APK DEX contains the host prefix; release APK DEX does not.

APK SHA-256:

- Debug: `1533AC6547A28016A46F8EB333A6D2D314CFC12FCFF0B205811BDE7118E55AAA`.
- Unsigned release: `B4714716E1C7B9D5B78838123A95F159B4516E264DD7B728A92F532B97BDACA4`.

PR #67 is unmerged; this is ordinary release separation/build validation, not
optimized R8 validation.

## Artifact fingerprints and self-review

SHA-256 of the final executed code artifact:

| File | SHA-256 |
|---|---|
| RiderHomeLifecycleTestActivity.kt | `90A2DF54CCEC6C82CDC0AAA1BD19D75A89782337AA72E2F0CFF35AC0EFA9E877` |
| Debug AndroidManifest.xml | `62E80FCC277E06CD6717262B28FBA0383A1E62416E41A190477B4241E9B4660D` |
| RiderHomeActivityRecreationTest.kt | `01D070F42C7F8D3F07649CB891A019A430E7D246422AE3EFCD2B946BF0A9C732` |

Self-review checked actual Activity replacement, retained real ViewModel/default
owner/factory, initial request entry before observation, original response
delivery, zero duplicate queries/mutations, distinct canonical versus marker ID,
failure honesty, fixture lifetime, bounded synchronization and release exclusion.
Exactly three new @Test methods exist. The code artifact was not edited after
execution. No blocking defect in the new harness was identified by self-review;
that does not replace fresh independent review.

Normal tracked Git diff is empty because all four artifact files are new.
All four untracked contents were explicitly reviewed through no-index diffs;
tracked and untracked whitespace checks passed. No staging, commit, push, PR,
merge, rebase, destructive cleanup, or original S1 source modification occurred.

Preserved unresolved S1 observations:

- INFO-01: independent file-backed DataStore CAS concurrency proof is missing.
- INFO-02: external marker replacement can preserve the marker while Home stays
  empty until another refresh; no guaranteed automatic convergence was added.

## Tóm tắt tiếng Việt

Ba tình huống Rider Home đã chạy thật trên emulator API 36 và đều đạt: Activity
đổi instance, ViewModel giữ nguyên, GET đang chờ vẫn trả kết quả cho màn hình mới,
marker chưa xác nhận vẫn được giữ an toàn. Không tạo/hủy chuyến hay sửa marker.

JVM 422 bài đạt, lint không có lỗi, debug/release build đạt và host không lọt vào
release. Tuy nhiên full instrumentation có một bài Driver cũ lỗi và đã tái hiện
khi chạy riêng. Không sửa bài ngoài phạm vi; vì gate bắt buộc còn đỏ nên S2 chưa
sẵn sàng cho independent review. Chưa chứng minh process death, resize, navigation
restoration hay Identity. Worktree S1 được giữ nguyên; mọi thay đổi S2 chưa stage.

## Combined integration into Week 9 PR #68 (24 October 2026)

### Historical context (unchanged from the original record above)

The original S2 execution above was captured on 23 October 2026 from
`feature/D-W09-activity-recreation-proof` at `5db76474…` (before S1 was merged
into the Week 9 branch). Its historical full-suite RED was **37/38** — the single
failing test was the pre-existing Driver permission fixture
(`DriverHomePermissionScreenTest#blockedGoOnline_showsHonestReason`, 8 tests / 1
failure in suite XML), reproduced in isolation. All other observations above
(JVM 422 = domain 49 / data 149 / presentation 209 / app 15, lint, builds,
focused 3/3, release separation) remain the historical original S2 record and
are not superseded or rewritten.

The historical RED was subsequently resolved upstream of this slice: the
independently reviewed five-line Driver fixture correction is now the second
Week 9 commit on `feature/D-W09-process-recovery`
(`ec11e061c0d8b8067185e083f643bb7083ba3741`, cherry-picked with provenance from
the reviewed PR #70 head `126125200856e91e0eb070aec8b2f267660cd226`, file
SHA-256 `238C8AC5…`). PR #70 was closed without merging. The Driver fixture
itself belongs to that separate commit; nothing in this S2 slice touches it.

### Integration artifact

Combined baseline HEAD before the S2 commit:
`ec11e061c0d8b8067185e083f643bb7083ba3741` (branch
`feature/D-W09-process-recovery`, worktree
`D:\Projects\ride-hailing-dispatch-platform-W09`), whose history relative to
main `5db76474…` is exactly: (1) `d2f7d14…` S1, (2) `ec11e06…` Driver fixture
correction. The four S2 files were copied byte-identically from the preserved
original S2 worktree (`feature/D-W09-activity-recreation-proof` at `5db76474…`,
read-only) into the same relative W09 paths; the original worktree was not
staged, committed, cleaned, or modified, and its files re-verified byte-identical
after the copy. `android/local.properties` (gitignored SDK path) exists locally
but is not and will not be staged.

Executable source SHA-256 (verified before copy, after copy, and at commit
inspection):

| File | SHA-256 |
|---|---|
| RiderHomeActivityRecreationTest.kt | `01D070F42C7F8D3F07649CB891A019A430E7D246422AE3EFCD2B946BF0A9C732` |
| debug AndroidManifest.xml | `62E80FCC277E06CD6717262B28FBA0383A1E62416E41A190477B4241E9B4660D` |
| RiderHomeLifecycleTestActivity.kt | `90A2DF54CCEC6C82CDC0AAA1BD19D75A89782337AA72E2F0CFF35AC0EFA9E877` |

### S1/S2 compatibility audit (executed sources, not compile alone)

- `RecoveryPreferencesRepository` (S1 version) adds
  `clearActiveTripIdIfMatches(expectedTripId): Boolean` as a default interface
  method; the S2 test double `RecordingRecoveryPreferences` still compiles and
  remains semantically safe: the default returns false without mutating, and
  each scenario additionally asserts `activeTripId.value == RECOVERY_MARKER`
  and zero recovery mutations.
- S1 request fencing matches fixture assumptions: recreation creates no new
  `loadRiderState` generation (the ViewModel survives; init ran once), so the
  suspended GET delivers its result through the already-running coroutine —
  exactly one `getActiveTrip()` per scenario asserted by atomic counters.
- The tests observe the real production `RiderHomeScreen` and
  `RiderHomeViewModel.Factory` (non-nullable repos — matches the fixture call).
- Exactly one canonical GET is asserted per lifecycle scenario
  (`activeReads == 1`, `completedReads == 1`).
- Driver permission fixture correction present (verified by the committed
  blob equality at `ec11e06`).
- Debug host remains non-exported (`exported=false`) and absent from release.
- No production source adaptation was needed; no test assertion was weakened.

### Fresh combined execution (this integration)

- Device: AVD `Pixel_8`, serial `emulator-5554`, API **36**, fingerprint
  `google/sdk_gphone64_x86_64/emu64xa:16/BE2A.250530.026.D1/13818094:user/release-keys`,
  `sys.boot_completed=1`. The emulator was owned by this task session (launched
  during the previous Week 9 consolidation at 20:28 Asia/Saigon, PID 16348,
  headless) and was reused after identity/API checks; no process was killed.
  Note: windowed emulator launches from this environment exited silently; the
  headless launch is stable and was used.
- All gates from
  `D:\Projects\ride-hailing-dispatch-platform-W09\android` with
  `--rerun-tasks --no-build-cache --console=plain`; exit codes verified; JUnit
  and connected XML read fresh.

| Gate | Actual fresh result | Exit |
|---|---|---:|
| AndroidTest compile/package | Successful | 0 |
| Focused S2 class (`RiderHomeActivityRecreationTest`) | **3 tests, 0 failures/errors/skips** | 0 |
| Full presentation instrumentation (combined) | **38 tests (4+3+8+12+8+3), 0 failures/errors/skips** | 0 |
| Full JVM | **432 tests (domain 49, data 152, presentation 216, app 15), 0 failures/errors/skips** | 0 |
| Lint | Successful | 0 |
| Debug + release assembly | Both APKs produced | 0 |

Full connected XML by class (tests/failures): Login 4/0, Resilience 3/0,
Driver permission 8/0, Rider ActiveTrip 12/0, Rider Booking 8/0, recreation
3/0 — the historical Driver 8/1 red is now green on the combined head.
Focused S2 timing: confirmed 2.596 s, failed-marker 1.688 s, pending 0.986 s.

Release separation re-verified on the actual packaged APKs (`aapt dump
xmltree`): debug merged manifest contains
`dev.ridehailing.mobile.presentation.rider.home.RiderHomeLifecycleTestActivity`
with `exported=false`; the release merged manifest contains no lifecycle host.
This remains ordinary separation validation, not optimized R8 validation while
PR #67 is unmerged.

### Commit and delivery record

- Third Week 9 commit (this slice): `test(android): prove Rider Home Activity
  recreation (D-W09-S2)`, parent `ec11e061c0d8b8067185e083f643bb7083ba3741`.
- Exact SHA after delivery: recorded below in the final chat report; local and
  remote branch heads verified equal after push.
- Fresh independent adversarial review ran on the staged-but-uncommitted tree
  before Git delivery; verdict recorded in the final chat report.
- Exact-head CI for the new head is recorded in the PR description and final
  chat report; GitHub CI does not run emulator instrumentation.

The limitations section above (process death, resize, navigation restoration,
production RiderGraph restoration, Identity, account switching, Driver
recovery, real network) still applies to this combined state. INFO-01 and
INFO-02 remain unresolved.


## S3 controlled draft adoption and recovery test hardening (25 October 2026)

### Authority, baseline, and preservation

The user explicitly authorized reuse and incremental repair of the pre-existing
+262/-0 DataStore test draft. Its historical author remains **UNKNOWN**. The
verified input SHA-256 was
`D9020614EF5412525BC4DE1A8760EA20E460A41A0EFA6B73E2109C3EACAD57FF`.
The starting index was empty, no untracked files existed, and only that tracked
test was modified. The other three authorized paths matched HEAD.

Fresh local Git, live remote branch tips, and GitHub reads confirmed:

- main: `5db76474d0b757b4e4484c47e6f5e809bca9cad1`.
- S1: `d2f7d14d4190425a0e4923c8b91a866ee8499661`, parent main.
- Driver fixture: `ec11e061c0d8b8067185e083f643bb7083ba3741`, parent S1.
- S2: `cf14d4a8651427d1fbe2472fbaf749741347f66a`, parent fixture.
- PR #68 open/unmerged, base main, branch feature/D-W09-process-recovery.
- PR #70 closed/unmerged.

This section preserves the original S2 37/38 failure and combined S2 38/38
success above, as well as the 432-test combined JVM baseline. Only four
authorized tracked test/evidence paths are in S3 scope. Protected W09-S2 and
D-IT-FIX worktrees were read only; the four original untracked S2 files and
ignored android/local.properties were preserved. No production, backend,
Identity, Gradle/dependency, CI, or Driver permission fixture edit was needed.

### Draft repairs and actual first execution

The three statically identified compile blockers were independently rechecked
and repaired: add the domain RecoveryPreferencesRepository import, make the
race helper suspend, and explicitly obtain a mutable violation list before
appending the unrelated-preference check. The untouched broken draft was not
compiled; no historical compiler RED is claimed.

Both stale clears are now launched before either is awaited. The real
contending-clear test and the deliberately incorrect test-local implementation
now call the same contendingClearViolations checker. The negative control
observes two true results and asserts that the checker rejects them; it validates
double-success detection, **not** the writer-race checker.

Complete new scenarios include setup and final observations under 30-second
timeouts, or 60 seconds for the bounded writer-race batch. Cleanup runs in
NonCancellable with a separate 10-second cancel-and-join bound per owned job.
Negative-control construction is inside try/finally; nested cleanup protects
the store scope even if worker-scope cleanup fails. Comments no longer embed
task/finding identifiers or claim exhaustive scheduling coverage.

The first actual compilation succeeded, but the first data suite executed 157
tests with **5 failures, 0 errors, 0 skipped**. All five new file-backed tests
failed on an initial second write, before their CAS oracle: FileStorage could
not rename its temporary file over the existing destination on this Windows
JVM. The original single-write file-backed test passed. Local dependency
bytecode shows the Android SDK-level fallback selects File.renameTo on a plain
JVM; the error's multiple-instance suggestion did not match the unique-file
fixture construction. This was a host storage/harness failure, not evidence
of a production CAS defect.

The installed factory supports create(storage=...). The new tests now use real
PreferenceDataStoreFactory.create with real OkioStorage, FileSystem.SYSTEM,
and PreferencesSerializer from existing dependencies. The real production
repository and serialized edits remain under test. No mock filesystem,
provider replacement implementation, dependency edit, or production workaround
was introduced. The repaired data suite passed 157/157. This host coverage is
for the explicitly configured Okio backend; it does not establish Windows
compatibility of Android's default FileStorage implementation.

### CAS regression oracles

| Scenario | Required observation |
|---|---|
| Await v1 then v2; launch two stale clears | false/false; final v2; lastRole preserved |
| Two gated clears of v1, with no restoration | exactly one true and one false; final null; lastRole preserved |
| Two clears racing WRITE(v2), all awaited | final v2; at most one success; lastRole preserved |
| Supplemental stress | six fresh-file writer-race iterations, same invariants |
| Deliberately unconditional clear | true/true rejected by the shared contending-clear checker |

Clear-before-write true/false/v2 and false/true/v2 are legal, as is
write-before-clears false/false/v2. Final null after all three successful
operations, or two successful clears without restoring v1, is invalid. Release
gates coordinate readiness, not internal transaction order. Finite runs do not
mathematically exhaust interleavings. Every new store has a unique temporary
file and its owned scope is joined before the temporary-folder lifetime ends.

### Activity and Driver coverage

RecordingRecoveryPreferences now increments conditionalClearAttempts on every
conditional-clear invocation and returns false without mutation. All three
Activity scenarios retain their previous assertions and additionally require
zero attempts. Device logs show one creation, one canonical GET, one completed
read, zero CreateRide/CancelRide/by-ID GET, zero marker mutations and zero
conditional clears, with the original marker retained. The pending response
completes after Activity recreation into the same real ViewModel.

A direct production DriverHomeUiState.Content test holds backend availability,
granted precise permission, enabled location, and no mutation fixed. Null
Driver authority disables GoOnline; copying only authoritative OFFLINE
DriverState enables it. The existing repository-failure test is unchanged.
This does not fabricate a successful ViewModel/backend read. DriverHomeScreen
checks disconnected backend before null authority, then status, permission,
location and mutation. Its null-authority Compose message remains a rendering
coverage INFO; the JVM test does not verify that text.

### Fresh commands, timing, and task execution

All wrapper commands ran from the W09 android directory. Times are Asia/Saigon
(+07:00). Logs preserve actual commands and task outcomes.

| Gate | Exact command | Start | End | Exit | Task outcome |
|---|---|---|---|---:|---|
| data-first | `.\gradlew.bat :data:testDebugUnitTest --rerun-tasks --no-build-cache --console=plain --no-daemon` | 2026-10-25T10:06:50.0812639+07:00 | 2026-10-25T10:07:52.1922609+07:00 | 1 | 17 actionable tasks: 17 executed |
| data-repaired | `.\gradlew.bat :data:testDebugUnitTest --rerun-tasks --no-build-cache --console=plain --no-daemon` | 2026-10-25T10:09:03.1012224+07:00 | 2026-10-25T10:10:13.0400981+07:00 | 0 | 17 actionable tasks: 17 executed |
| A-targeted | `.\gradlew.bat :data:testDebugUnitTest :presentation:testDebugUnitTest --rerun-tasks --no-build-cache --console=plain --no-daemon` | 2026-10-25T10:10:30.0850640+07:00 | 2026-10-25T10:11:43.1734310+07:00 | 0 | 32 actionable tasks: 32 executed |
| B-full | `.\gradlew.bat :domain:test :data:testDebugUnitTest :presentation:testDebugUnitTest :app:testDebugUnitTest --rerun-tasks --no-build-cache --console=plain --no-daemon` | 2026-10-25T10:11:43.3208770+07:00 | 2026-10-25T10:13:04.6638699+07:00 | 0 | 68 actionable tasks: 68 executed |
| C-package | `.\gradlew.bat :presentation:compileDebugAndroidTestKotlin :presentation:assembleDebugAndroidTest --rerun-tasks --no-build-cache --console=plain --no-daemon` | 2026-10-25T10:13:05.1969219+07:00 | 2026-10-25T10:14:13.1415332+07:00 | 0 | 52 actionable tasks: 52 executed |
| D-focused | `.\gradlew.bat :presentation:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=dev.ridehailing.mobile.presentation.rider.home.RiderHomeActivityRecreationTest --rerun-tasks --no-build-cache --console=plain --no-daemon` | 2026-10-25T10:14:13.6004850+07:00 | 2026-10-25T10:15:53.3340757+07:00 | 0 | 53 actionable tasks: 53 executed |
| E-device | `.\gradlew.bat :presentation:connectedDebugAndroidTest --rerun-tasks --no-build-cache --console=plain --no-daemon` | 2026-10-25T10:15:53.7184551+07:00 | 2026-10-25T10:19:11.0495529+07:00 | 0 | 53 actionable tasks: 53 executed |
| F-lint | `.\gradlew.bat lint --rerun-tasks --no-build-cache --console=plain --no-daemon` | 2026-10-25T10:19:11.7554577+07:00 | 2026-10-25T10:21:27.3113695+07:00 | 0 | 105 actionable tasks: 105 executed |
| G-apks | `.\gradlew.bat :app:assembleDebug :app:assembleRelease --rerun-tasks --no-build-cache --console=plain --no-daemon` | 2026-10-25T10:21:27.4129962+07:00 | 2026-10-25T10:23:19.8066395+07:00 | 0 | 191 actionable tasks: 191 executed |
| H-separation | `& C:\Users\dlbac\AppData\Local\Temp\D-W09-S3-20261025-controlled\inspect-release.ps1` | 2026-10-25T10:23:58.8028199+07:00 | 2026-10-25T10:23:59.1891575+07:00 | 0 | APK manifest and DEX inspection |

Build/package/lint/separation gates execute no JUnit tests; copied older XML
is not counted as test execution for those gates. Fresh suite timestamps were
checked for all 51 targeted and all 62 full JVM suites.

| JVM gate | Module | Suites | Tests | Failures | Errors | Skips |
|---|---|---:|---:|---:|---:|---:|
| A-targeted | data | 26 | 157 | 0 | 0 | 0 |
| A-targeted | presentation | 25 | 217 | 0 | 0 | 0 |
| B-full | domain | 10 | 49 | 0 | 0 | 0 |
| B-full | data | 26 | 157 | 0 | 0 | 0 |
| B-full | presentation | 25 | 217 | 0 | 0 | 0 |
| B-full | app | 1 | 15 | 0 | 0 | 0 |

Targeted JVM total: **374**. Full JVM total: **438**, six additional tests
over the combined 432 baseline (five DataStore and one Driver eligibility).

### API 36 execution

Owned headless Pixel_8 launch PID 6728, qemu PID 2624, port 5554; serial
emulator-5554. Verified API 36, sys.boot_completed=1, and fingerprint
`google/sdk_gphone64_x86_64/emu64xa:16/BE2A.250530.026.D1/13818094:user/release-keys`.
No emulator was running before this session. The owned emulator was shut down
after device verification with adb emu kill (exit 0); no pre-existing emulator
or unrelated process was terminated.

| Gate | Class | XML tests / testcase nodes | Failures | Errors | Skips |
|---|---|---:|---:|---:|---:|
| D-focused | RiderHomeActivityRecreationTest | 3/3 | 0 | 0 | 0 |
| E-device | LoginScreenTest | 4/4 | 0 | 0 | 0 |
| E-device | ResilienceComponentsTest | 3/3 | 0 | 0 | 0 |
| E-device | DriverHomePermissionScreenTest | 8/8 | 0 | 0 | 0 |
| E-device | RiderActiveTripScreenTest | 12/12 | 0 | 0 | 0 |
| E-device | RiderBookingScreenTest | 8/8 | 0 | 0 | 0 |
| E-device | RiderHomeActivityRecreationTest | 3/3 | 0 | 0 | 0 |

Focused total **3**, full total **38**; actual suite and testcase counts agree.

### Lint, artifacts, and release separation

- data: 0 errors, 0 warnings (none).
- presentation: 0 errors, 4 warnings (EmptySuperCall:1, ModifierParameter:3).
- app: 0 errors, 18 warnings (AndroidGradlePluginVersion:1, GradleDependency:6, MissingApplicationIcon:1, NewerVersionAvailable:8, ObsoleteSdkInt:1, OldTargetApi:1).

Other logged warnings include unchanged production Kotlin diagnostics, legacy
Compose test-rule deprecation (including this existing recreation rule), native
libandroidx.graphics.path.so stripping, JDK native-access/Unsafe warnings, and
Gradle deprecation/problems notices. No warning suppression was added.

- debug: `D:\Projects\ride-hailing-dispatch-platform-W09\android\app\build\outputs\apk\debug\app-debug.apk`; SHA-256 `3DD1F2736FEF11B8C83E1D2A1946D99E32854F18A0C9C5378D0B7276FC8A6542`. Lifecycle host in manifest: true; DEX entries containing host: classes15.dex.
- release: `D:\Projects\ride-hailing-dispatch-platform-W09\android\app\build\outputs\apk\release\app-release-unsigned.apk`; SHA-256 `A0226D1CE8AAF7B0CB67799462689A38FC2C52232505CCC47E533CD32669B631`. Lifecycle host in manifest: false; DEX entries containing host: none.

The actual debug APK supplies a positive manifest/DEX control; the actual
release APK excludes the host from both. isMinifyEnabled remains false. This
is ordinary release separation, not optimized R8 validation. AndroidTest APK:
`android/presentation/build/outputs/apk/androidTest/debug/presentation-debug-androidTest.apk`.

### Fingerprints and evidence location

Historical original S2 test:
`01D070F42C7F8D3F07649CB891A019A430E7D246422AE3EFCD2B946BF0A9C732`.
Historical committed DataStore test blob SHA-256:
`CCFF79423B279018327232829A1BB10838DE3E8C5B339B726891AE1C531386C3`.
Historical Driver test:
`9DB2FDF26DEFF63C30836C2D1F73C490B7375B0AF818DB7D0340AA830B6B0346`.

Verified S3 executable source fingerprints:

- `android/data/src/test/java/dev/ridehailing/mobile/data/local/datastore/DataStoreRecoveryPreferencesRepositoryTest.kt`: `2FFC9165F11FA3F9FBE2BA58D528C4CDE3635E0498DE611A45DA87AA9FC72C9F`.
- `android/presentation/src/androidTest/kotlin/dev/ridehailing/mobile/presentation/rider/home/RiderHomeActivityRecreationTest.kt`: `3E968EBE77CDCD257EDDAB5740FFC8595E0898523633D3A879CE11A004EFFDB5`.
- `android/presentation/src/test/kotlin/dev/ridehailing/mobile/presentation/driver/DriverHomeViewModelTest.kt`: `E7DF30D5E1FEC1B9FDDF3E80AF0A9F74A1C823E6D4FD3CFF30919EE572A29051`.

Local uncommitted execution evidence is under `C:/Users/dlbac/AppData/Local/Temp/D-W09-S3-20261025-controlled`: gates.jsonl,
per-gate logs, B-full-jvm-{module} XML trees, D-focused-connected and
E-device-connected XML trees, jvm-summary.json, xml-freshness.json,
device-summary.json, device.json, focused/full-observations.log,
lint-summary.json, and H-release-separation.json. The +262 original diff was
preserved from the earlier observed session output as observed-original-draft.diff;
it does not establish historical authorship.

### Review, delivery boundary, and remaining scope

Implementer self-review checks the complete four-file diff, retained assertions,
source hashes, no skips, no production/config changes, bounded cleanup and
protected artifacts. Independent review results are appended below before
delivery; no reviewer verdict is inferred from these local tests.

The authorized fourth commit must have parent
`cf14d4a8651427d1fbe2472fbaf749741347f66a`, preserving the three-commit
lineage above. Its final SHA, PR head and exact-head CI belong in the PR and
final chat delivery record, avoiding a self-referential commit hash here. No
new PR, merge or auto-merge is authorized. CI foundation does not execute
emulator instrumentation; local device evidence is separate.

Remaining Week 9 obligations include startup/account-scoped recovery and role
routing, Driver active-resource recovery, account-switch/Identity integration,
Activity/history and receipt/payment shells, window-resize coverage, and a
real process-kill/relaunch harness. This slice does not establish those flows,
production RiderGraph restoration, live backend integration or process death.
S1 INFO-02 (external marker replacement need not automatically converge until
refresh) remains; Driver null-authority message rendering remains INFO.

Skills actually read through PowerShell Get-Content from the installed skill
root include ak-fable-thinking, ak-scout, ak-plan, ak-test,
ak-mobile-development, ak-scenario, ak-code-review, ak-git, ak-github,
ak-worktree and ak-orchestrate; ak-debug and its systematic-debugging reference
were read after the storage failure. The accepted four-file execution contract
was reused; no extra plan/journal/report file was added to the repository.

### Fresh independent adversarial review

Reviewer `/root/s3_independent_review` ran in a separate fresh context in the
same Codex environment, with read-only ownership and no inherited conversation.
Its independent skill receipts report successful reads of installed
ak-fable-thinking, ak-code-review, ak-test and ak-scout SKILL.md files using
functions.exec -> exec_command -> PowerShell Get-Content -Raw. References read
include coding-taste, engineering-standards, spec-compliance-review,
checklist-workflow, base checklist, testing principles and internal-scouting.

The reviewer independently reconstructed the original +262-line draft and
matched its authorized fingerprint, inspected the complete four-file patch and
production contracts, parsed actual XML (374 targeted / 438 full JVM, 3 focused /
38 full device), checked suite freshness, lint and APK evidence, and verified
the prior commit chain and protected artifacts. Verdict: **PASS**, with no
BLOCKER, HIGH, MEDIUM or LOW finding. No source repair was requested.

Four nonblocking INFO limitations were retained: real Okio host coverage does
not verify default Android FileStorage on Windows; finite race runs and the
double-success negative control have their stated limits; the Driver message
lacks dedicated Compose rendering proof; prior external-marker convergence
still depends on another refresh. These are disclosed above and remain open.

This receipt was returned to the reviewer for a final evidence-delta check
before staging. Executable source hashes did not change after the verified
gates. Final self-review confirmed exact four-file scope, unchanged historical
evidence bytes, protected hashes and local.properties, no untracked/staged
changes before staging, and no session-owned emulator/compiler process left.
The task-started ADB server was stopped after confirming no connected devices.
