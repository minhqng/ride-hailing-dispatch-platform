# W12 PIN presentation foundation — verification record

Worktree branch `feature/D-W12-pin-entry-presentation`, base `f32aa6b14c441650242d603b039bf1f096861bd8`
(GitHub main). Changed files: `PickupPinEntry.kt` (new), `PickupPinEntryTest.kt` (new),
this evidence folder. No hot files, no domain/contract changes, no new dependencies,
no Gradle/Kotlin/AGP changes.

## JVM gates (Gradle 9.6.0 wrapper, JDK 17 toolchain)

Command (single invocation, `android/`):

```
./gradlew :domain:test :app:testDebugUnitTest :data:testDebugUnitTest \
  :presentation:testDebugUnitTest lint :app:assembleDebug :app:assembleRelease \
  :presentation:assembleDebugAndroidTest
```

Result: BUILD SUCCESSFUL, exit 0 (`artifacts/b5-jvm-gates.txt`). Final-revision
revalidation after the keyboard-test strengthening: BUILD SUCCESSFUL, exit 0
(`artifacts/b9-jvm-revalidation.txt`; unchanged inputs reused per Gradle up-to-date
checks). Unit tests: domain 61, app 28, data 190, presentation 392 —
671 total, 0 failures, 0 errors. Lint: pass. `app-debug.apk` and
`app-release-unsigned.apk` (R8/minify release) both assembled.

## Connected Compose tests

Device: Pixel_8 AVD (`emulator-5554`), API 36, `sdk_gphone64_x86_64`, density 420,
boot completed. Command: `./gradlew :presentation:connectedDebugAndroidTest`
(ANDROID_SERIAL=emulator-5554).

- `PickupPinEntryTest`: 18 tests, 0 failures, 0 errors, 0 skipped.
- Full presentation instrumented suite (final revision): **84 tests, 0 failures,
  0 errors, 0 skipped** (`artifacts/connected-full-results.xml`,
  `artifacts/b5-connected-full.txt`).

### Keyboard proof quality

- AVD `hw.keyboard=yes` suppresses the soft IME on focus; keyboard tests ran with
  `settings put secure show_ime_with_hard_keyboard 1` and both assert
  `WindowInsets.ime` bottom > 0 before proving reachability. Setting reverted to 0
  after the run.
- Mutation check (`artifacts/mutation-results.xml`, `artifacts/b8-mutation-rerun.txt`):
  with `imePadding()` temporarily removed from the component,
  `keyboardVisible_submitCanBeScrolledAboveIme` FAILS with the recorded assertion
  "Submit action (bottom=2400.0) must be scrollable above the IME top
  (root=2400.0, ime=883)". The component was then restored byte-identical
  (SHA-256 `79c7a5dbf8d4cf980fa870bf176a25f21ce981175c9a663e6ba1c79f7c12fb9c`
  verified before and after), and the full suite on that exact revision is green.
  The test discriminates the fix in both directions.
- Masking is device-observed: Compose 1.12 field semantics expose only `•` characters
  (both `Text` and `EditableText`); raw PIN digits are proven exclusively through the
  submit event payload in tests.

## Evidence packaging

Log artifacts are committed as `.txt` with local filesystem paths redacted to
`<WORKTREE>` / `<USER_HOME>` (the repository `.gitignore` excludes `*.log`, and raw
logs would import local paths into the diff). Test-result XMLs are unmodified.
Unredacted originals remain outside the repository in the session evidence directory.

## Privacy / authority scan

- New source contains no logging, telemetry, persistence, or saved-state APIs
  (grep: `Log.|println|rememberSaveable|SavedStateHandle|DataStore|SharedPreferences`
  → no code matches). PIN lives only in `remember(resetKey)`.
- No secrets, tokens, local paths, keystore references, or agent/session metadata in
  the diff. Test PIN values (`123456`, `9876`) are deterministic test-only inputs.
- No screenshots captured; no PIN rendered in any preserved artifact.
- Component never constructs `PickupVerificationState.Verified`, never enables
  StartTrip, never calls an endpoint; `TripStartGuard`/domain untouched.

## Evidence classification

- Proven here: component behavior (unit-level semantics via instrumented Compose
  tests on a real emulator), keyboard/inset safety, touch targets, masking,
  fail-closed submission, recomposition stability, context invalidation; existing
  JVM + instrumented suites unaffected (regression green).
- NOT proven here (deferred, TEAM_DEPENDENCY): server PIN verification, rider PIN
  display, wrong/expired/replay outcomes, process-recreation restore, full-system
  E2E. `VerifyPickupPin` endpoint absent; Trip Start still returns
  412 PICKUP_VERIFICATION_REQUIRED unconditionally at base revision.
- This slice does not close W12 or issue #98; earlier R8 acceptance APK hashes are
  invalidated by any source change and were not re-used as proof here.