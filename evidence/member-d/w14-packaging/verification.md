# Android accessibility and native-map contribution handoff

This is a partial-scope W14 contribution, not completion of the W14 platform
gate or a production release. Canonical authority remains
[docs 00–05D](../../../docs/README.md); the remaining checklist is
[05D §18](../../../docs/05D-member-d-driver-location-android.md#18-week-14--accessibility-adaptive-layout-and-platform-hardening).

## Included behavior and architecture

- Strict Compose accessibility checking: only an executed clean check passes.
  Findings, infrastructure failure and non-execution never pass the ordinary
  gate. The permanent negative control expects detection of an inaccessible
  24dp control; its green result is not an accessibility PASS for that control.
- MapLibre Compose 0.20.0 with the matching OpenGL Android runtime renders the
  public OpenFreeMap Positron vector style. No API key, Google Maps SDK or
  billing setup is introduced. The SDK attribution control displays provider,
  OpenMapTiles and OpenStreetMap attribution supplied by the style.
- SDK types stay inside `:presentation/map`. `:domain` remains provider-free.
  Map taps become validated `GeoPoint(latitude, longitude)` inputs through the
  existing Booking actions, ViewModel, CreateRideUseCase and TripRepository.
- Pickup/dropoff markers differ structurally, and text summaries retain the
  coordinate pairs. Manual input remains available. Map failures cannot create
  a Trip; only the existing canonical repository result renders Created.
- Original same-key retry, duplicate-submit fencing, reconciliation, fare and
  recovery-marker semantics are unchanged. No backend source is changed.
- A debug-only fixture Activity exercises real native rendering and input.
  Its canned CreateRide result is never backend E2E evidence and is absent
  from the release APK.

## Review findings and bounded repairs

1. The original accessibility helper caught all `RuntimeException` values as
   findings. Inspection of the resolved ATF 4.1.1 AAR showed that actual findings
   use `integrations.espresso.AccessibilityViewCheckException`; a generic
   RuntimeException is also used for an engine failure. Catch the finding type
   specifically. A regression was executed red before repair, then green after;
   non-Exception errors still propagate and finding reports are preserved.
2. The visual Driver Offer capture constructed a ViewModel in composition,
   failing `ViewModelConstructorInComposable` lint. It now uses the existing
   factory with lifecycle `viewModel()`. All original T1 files and their
   accessibility assertions remain present.
3. Map/manual-entry action assertions use JUnit assertions, so they remain
   active independently of VM `-ea`. The retarget test now clicks both change
   controls and verifies the selected chip.
4. `READY` means style and initial composed content are ready, not proof that
   tiles finished rendering. The readiness documentation now states that limit.

### Failure callback and test seam

`RideMap` observes `mapState.style.loadState`, mapping `Failed` to an explicit
notice/retry/manual-input state. Ordinary UI tests pass
`mapReadinessOverride = UNAVAILABLE` to exercise deterministic fallback UI.
Production route callers leave the override null. This seam bypasses native
rendering and therefore cannot prove real tiles, a live failure callback,
native thread safety or successful retry.

The historical MainThreadGuard failure occurred under Compose's test
continuation interceptor when the SDK handled style failure. No library fix
is claimed. A fresh normal debug Activity encountered a real TLS style failure,
remained alive, and eventually displayed the real unavailable notice and manual
fallback without the override. This separates the observed test-harness issue
from a demonstrated production crash; it does not certify every native error.

External mechanics were checked against the official
[MapLibre setup](https://maplibre.org/maplibre-compose/getting-started/),
[style-readiness API](https://maplibre.org/maplibre-compose/api/lib/maplibre-compose/org.maplibre.compose.map/-style-load-state/index.html)
and [Compose accessibility testing](https://developer.android.com/develop/ui/compose/accessibility/testing)
documentation; project semantics continue to come from docs 00–05D.

## Reproducible checks

Run from `android/` with the pinned wrapper, JDK toolchain and installed SDK
platform 37 (target API 36, min API 26). Set the documented Android SDK environment
or an ignored local `sdk.dir`; do not commit machine-local setup.
The SDK package names match the existing Android CI setup:

```text
sdkmanager "platform-tools" "platforms;android-37.0" "platforms;android-36" "build-tools;36.0.0"
```

```powershell
.\gradlew.bat :presentation:dependencies --configuration debugRuntimeClasspath --console=plain
.\gradlew.bat :presentation:testDebugUnitTest --tests '*MapCoordinatesTest' --tests '*RiderBookingViewModelMapSelectionTest' :app:assembleDebug :presentation:assembleDebugAndroidTest --console=plain
.\gradlew.bat :domain:test :data:testDebugUnitTest :presentation:testDebugUnitTest :app:testDebugUnitTest --console=plain
.\gradlew.bat :presentation:connectedDebugAndroidTest --no-configuration-cache --console=plain
.\gradlew.bat :presentation:lintDebug :app:assembleRelease --console=plain
```

Disable configuration cache when changing instrumentation runner filters: the
observed reused configuration retained the earlier class filter. Verify actual
discovery and counts in raw XML, not the command line or a green Gradle summary.

## Verification ledger

This ledger records the local and clean-checkout gates. Raw local
receipts are retained by the owner; no download URL or GitHub CI PASS is implied.

| Verification | Environment | State / evidence |
|---|---|---|
| Dependencies and debug compilation | Windows, pinned Gradle | EXECUTED_NOW PASS; `local-dependencies.log`, `local-focused-build.log` |
| Focused map JVM tests | debug | EXECUTED_NOW PASS; 8 coordinate + 6 ViewModel tests |
| Broad JVM regression | domain/debug modules | EXECUTED_NOW: XML reports 61 domain, 190 data, 415 presentation, 28 app; zero failures/skips |
| Classification regression before repair | Pixel_8 AVD, API 36 x86_64 | EXECUTED_NOW expected FAIL: infrastructure misclassified; `classification-before-xml/` |
| Classification regression after repair | same | EXECUTED_NOW PASS, 3 tests; `classification-after-xml/` |
| Complete presentation instrumentation | same | EXECUTED_NOW PASS: 137 tests across 20 classes; zero failures/errors/skips; `local-full-connected-xml/`; includes 6 map, 3 strict smoke, 1 negative control, 3 outcome and 13 visual cases |
| Lint and optimized release | Windows | EXECUTED_NOW PASS, final command exit 0; initial lint FAIL preserved. R8 executed in the first run; final packaging reused that current R8 output. Clean checkout must execute R8 independently. |
| Native style error and fallback | normal debug Activity, API 36 | EXECUTED_NOW PASS for actual error notice/no crash; `runtime-logcat.txt`, `runtime-selected.png` |
| Fresh real tiles | same | FAILED external style TLS fetch; do not count as tile-render PASS |
| Existing real tiles/two markers | phone and tablet API 36 | VERIFIED_EXISTING_EVIDENCE; original map ZIP screenshots/logs |
| CreateRide real backend E2E | authenticated backend | NOT_RUN; deterministic ViewModel/domain contract tests only; fixture success is not server proof |
| Map Activity recreation / process death | normal application | NOT_RUN for this map contribution; historical harness declares configChanges, so rotation alone does not prove recreation |
| Clean checkout builds/tests/R8 | detached `29482737829134e7041df532479263bedad3e22c` | EXECUTED_NOW PASS: dependencies exit 0; combined build/test/lint/R8 exit 0; 264/264 tasks executed with build cache disabled; 694 JVM tests, no failures/skips; no local.properties or copied source |
| Release install / startup | optimized APK, local debug signing only; same AVD | EXECUTED_NOW PASS: signature verify/install exit 0, cold MainActivity launch Status ok, process alive, Login screenshot inspected; `release-signature.txt`, `release-launch.txt`, `release-startup-now.png` |
| Release native-map interaction | authenticated release Booking | NOT_RUN; debug harness is excluded from release and auth/backend provisioning is external |

## Existing evidence package integrity

Both original ZIPs were format-checked, fully CRC-tested and extracted into a
new controlled verification directory. Neither contained a secret/config-key
filename. Archive text/logs were reviewed for sensitive material; local paths
and synthetic demo locations are retained locally, not published as telemetry.

| Original archive | Bytes / entries | Verified SHA-256 |
|---|---|---|
| `w14-maplibre-local-review.zip` | 11,334,240 / 49 | `d1f76dd88fcea372e9f32c07949a4b2f28034258ef915a4901b5fb66f7b4c7a2` |
| `w14-t1-owner-review.zip` | 4,860,405 / 201 | `278aaf6fd1a9e0d402dfd3a25a1259bb51db1dc322851dd2b07ce8b4046f051b` |

Map ZIP XML: 134 cases, zero failures/errors/skips on each of two API 36 AVDs.
T1 ZIP XML: 128 cases on each AVD, plus separate detection controls and the
expected-red strictness controls. Red controls are intentional evidence and
must not be omitted from the package assessment. Counts describe historical
source, before this delivery's repairs; they are not the fresh suite counts.

Screenshots inspected include phone tiles/two markers, tablet tiles/two markers,
blank/offline map, landscape and release Login. They substantiate rendering of
the stated variant/fixture only. Original T1 profile notes identify duplicate
captures mislabeled 320dp and 800dp; no true 320dp or portrait-tablet proof is
claimed. Archives lack an exact committed implementation SHA because source
was dirty at capture time. Original inventory hashes and the tracked patch
were captured before edits; newly executed checks supersede old source claims.

No shared evidence hosting is configured for these local archives. They are
owner-local, not downloadable PR artifacts. The owner report records their
absolute locations. APKs, ZIPs, raw logs, screenshots, caches and R8 mapping are
excluded from Git. Do not upload symbol mappings to a public artifact store.

## Clean-checkout proof

The detached source revision `29482737829134e7041df532479263bedad3e22c`
contains all 23 source/test/configuration paths. Dependency resolution and this
command both exited 0 in an independently created Git worktree:

```powershell
.\gradlew.bat :app:assembleDebug :presentation:assembleDebugAndroidTest :domain:test :data:testDebugUnitTest :presentation:testDebugUnitTest :app:testDebugUnitTest :app:assembleRelease :presentation:lintDebug --no-build-cache --no-configuration-cache --console=plain
```

No source or local configuration was copied. SDK setup used `ANDROID_HOME`;
the fresh checkout had no `local.properties`. All 264 actionable tasks executed.
XML counts: domain 61, data 190, presentation 415, app 28; zero failures/skips.

R8 ran as `:app:minifyReleaseWithR8` (not UP-TO-DATE/FROM-CACHE). Its mapping
starts `# compiler: R8`; configuration includes the optimized Android defaults
and contains no `-dontoptimize`. Mapping, configuration, seeds and usage outputs
were inspected and retained locally. No project keep-rule change was needed.
The 41,714,821-byte unsigned APK has SHA-256
`9600b264579ae133c5a7d5dee9d6464da6c760e7d497a41a2bb2c82dd4d804e3`.
It matches the unsigned artifact used for the executed locally signed release
startup smoke. Native libraries for x86_64, arm64-v8a and armeabi-v7a are present;
the debug Booking harness is absent from release DEX.

Later documentation-only commits do not alter the tested Android source. The
final published HEAD is checked again in the same isolated checkout, and its
exact SHA/commands/results are retained in the owner delivery report.

## Continuation matrix

Statuses describe the whole checklist item, not only the delivered subset.

| ID / work | Status | Observed evidence and precise remaining verification | Boundary |
|---|---|---|---|
| D-W14-01 Automated checks | PARTIAL | Strict engine, three smoke surfaces and detection control delivered. Extend ATF checks to all eight canonical core screens and relevant states, including the live map. | Android presentation; authentic states depend on service owners |
| D-W14-02 Semantics audit | PARTIAL | Existing semantics suites and visual captures; map summaries/chips are textual. Complete traversal/roles audit across all core screens. | Android UI |
| D-W14-03 Rider TalkBack | NOT_RUN | Manually traverse Login→Booking→Matching/Assigned→PIN→completion; record issues and actual device/profile. | Android + Rider/Trip contract owner |
| D-W14-04 Driver TalkBack | NOT_RUN | Manually traverse online→offer→PIN→start/complete with canonical states. | Android + Driver authority integration |
| D-W14-05 Touch targets | PARTIAL | Map controls use minimum sizes; planted 24dp violation is detected. Complete all-screen target and contrast review with actual checks. | Android UI |
| D-W14-06 Non-color status | PARTIAL | Map markers differ in structure; chips and summaries have text. Complete all listed Driver/Trip states and reader labels. | Android UI |
| D-W14-07 Compact phone | PARTIAL | Existing 411dp captures. Run actual 320dp and enlarged font with keyboard, reachability and final map source. | Android platform |
| D-W14-08 ≥600dp/resizable | PARTIAL | Existing 1280×800dp rendering is usable. Verify resize, portrait tablet, short/wide windows and critical action access. | Android platform |
| D-W14-09 Resize/rotation | PARTIAL | Historical selection/camera screenshots; configChanges prevents treating these as Activity recreation. Verify genuine recreation, state/camera retention and landscape scroll access. | Android platform |
| D-W14-10 Permission matrix | NOT_RUN | No new OS permission matrix in this package. Rerun grant/deny/Settings/location-off/no-loop scenarios against final app. | Android platform + real Driver state |
| D-W14-11 FGS lifecycle | NOT_RUN | No new full OS lifecycle run. Rerun online/offline/reserved/on-trip/background legality and notification behavior. | Android platform + Driver authority |
| D-W14-12 Full Driver regression | NOT_RUN | Inherited deterministic regressions do not constitute full live Driver E2E. Run canonical offer/accept/PIN/start/complete/recovery journey. | Android + service owners |
| D-W14-13 Issue/evidence recording | DONE_VERIFIED | This index, original archives, original/final inventories, fresh XML/logs, clean-checkout proof and remote PR audit are recorded. Other checklist items retain their independent gaps. | Delivery owner |
| Predictive back | NOT_RUN | No new gesture/system-animation proof; rerun actual API 36 behavior. | Android navigation |
| Edge-to-edge | PARTIAL | Portrait screenshots; landscape reachability issue remains. Verify insets and IME across Booking/PIN/Offer. | Android UI/platform |
| API 36 regression | PARTIAL | API 36 instrumentation plus native startup/failure. Complete lower API, permission/FGS/back/recreation matrix. | Android platform |
| Runtime R8 MapLibre | NOT_RUN | Build/startup alone cannot prove release Booking map; provision authenticated backend then render, tap and fail style on optimized APK. | Android + auth/Trip integration |

### Map-specific limitations

- Historical offline fetches can remain LOADING during SDK retries before a
  terminal failure. The fresh TLS failure did eventually produce the real
  notice. A bounded loading policy and measured retry behavior remain work
  for a later slice, not a claimed repair here.
- On short/wide phone windows the map can dominate the viewport and consume
  drags, making summary/submit hard to reach (known S2). Verify a targeted
  height/scroll repair before final platform acceptance; no state loss was shown.
- Manual out-of-range longitude may be normalized for the map summary while
  submit validation rejects the original string. Keep range validation as the
  authority; align summary validation in a subsequent targeted UI repair.
- ViewModel retention is not durable process recovery. Do not use map rotation
  evidence as proof of process-death preservation.
- Retry remounts the renderer; camera retention across a failed renderer remount
  is not verified and may return to the demo center. Selected inputs remain in
  the Booking state holder.

Full Calm Mobility redesign, address autocomplete/geocoding, external routing/ETA
and advanced live Driver maps are separate future backlog, not additional
mandatory criteria for completing this publication task.

## Dependencies and next owner actions

Published contribution: [PR #104](https://github.com/minhqng/ride-hailing-dispatch-platform/pull/104).
Remote audit verified the exact head/base, 26 incremental paths, complete
source/test inventory and commit list, one open/unmerged PR and unchanged
parent branch SHAs. Push used the existing W14 branch without force. Android
CI was IN_PROGRESS at the initial publication audit; consult the live PR for
subsequent checks. Local results never stand in for a GitHub CI PASS.

Depends on [PR #103](https://github.com/minhqng/ride-hailing-dispatch-platform/pull/103),
which depends on [PR #102](https://github.com/minhqng/ride-hailing-dispatch-platform/pull/102).
Neither parent is modified or merged by this task. No individual is assigned
without an authoritative team assignment.

Priority order: review this partial contribution; complete release map runtime
with a real authenticated backend; repair/verify the known S2 map layout and
loading limitations; complete missing accessibility/manual TalkBack coverage;
rerun real permission/FGS/Driver/platform matrices; preserve final evidence.

## Skill execution receipt

All eight assigned skills were INVOKED through this runtime's installed
filesystem-skill mechanism: complete SKILL.md instructions were loaded and
their task-specific workflow executed in the controller. `ak-fable-thinking`
and `ak-cook` remained active throughout; `ak-scout` handled recon;
`ak-worktree` handled preservation/isolation; `ak-mobile-development` handled
Android audit; `ak-test` handled execution/raw receipts; `ak-code-review`
handled source/staged/final review; `ak-project-management` handled plan and
handoff. No separate skill runner or independent subagent review is claimed.
PRINCIPLES_ONLY: none. UNAVAILABLE: none.
Cook execution mode: `--auto --skip-journal`; journal skipped by `--skip-journal`.
