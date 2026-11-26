# v1.1.0 release fix verification - 2026-11-26

Status: **release landscape-IME PASS, startup PASS, app connected PASS,
presentation connected 196/197 (one deterministic copy/test regression at HEAD)**.

This package verifies the v1.1.0 release artifact and the `leader/integration-v1.1`
HEAD after the keep-rule and IME fix. No application or test code was edited. No
commit was pushed, tagged or merged by this verification.

## Baseline

| Item | Value |
| --- | --- |
| Branch | `leader/integration-v1.1` |
| HEAD | `7b065e40cfe121d87a4e8f47fbf836eb282f22ac` |
| Tree | `877ec44f3214afe4e828c3a3887e4244efe2d678` |
| Fix under test | `7b065e4` - keep release bridges and expose login submit above the IME |
| Worktree during runs | clean (both connected receipts record `dirty: false`) |

## Release artifact and device

| Item | Value |
| --- | --- |
| Package | `dev.ridehailing.mobile`, versionName `1.1.0`, versionCode `2` |
| Unsigned APK sha256 | `989fdf7e71c277039ab14533e47bafa4bc7c99968495e1c5bb44751428a11ddb` |
| Installed/signed base.apk sha256 | `0947d63370bea5161f3c4656500abb6ace878e7feb05f3fbfbda0a4df04e5d55` |
| Device | `emulator-5554`, API 36 / Android 16, 1080x1920 @ 420 dpi, skiagl |
| Fingerprint | `google/sdk_gphone64_x86_64/emu64xa:16/BE2A.250530.026.F3/13894323:userdebug/dev-keys` |

Full identity and debug-APK hashes: `hashes.txt`.

## Landscape-IME verification

Prior bug: at ROTATION_90 with the IME open, `Sign In` was absent. The fix moves
the action into a fixed bottom bar with `imePadding()`.

Each run: force-stop, lock rotation 0, cold launch, wait 5 s, lock rotation 1,
wait 3 s, tap the account field, input `r8probe`, wait 3 s, then dump UI,
screenshot and `dumpsys window`.

| Run | Rotation | Field text | `Sign In` text bounds | Clickable button bounds | IME top | Verdict |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | 90 (landscape 1920x1080) | `r8probe` | `[904,268][1017,311]` | `[63,226][1857,352]` | 394 | **PASS** |
| 2 | 90 (landscape 1920x1080) | `r8probe` | `[904,268][1017,311]` | `[63,226][1857,352]` | 394 | **PASS** |

The IME source frame is `[136,394][1920,1080] visible=true`; the text bottom
(311) and button bottom (352) are both above the IME top (394). The field is
visible and contains the typed probe text. Screenshots confirm the keyboard and
the full-width `Sign In` button directly above it.

Evidence per run:

- `landscape/run1/after-ime.png` - screenshot with IME and button
- `landscape/run1/after-ime.xml` - uiautomator tree after input
- `landscape/run1/pre-tap.xml` - landscape tree before focus
- `landscape/run1/insets.txt` - IME/display/navigation insets excerpt
- `landscape/run2/` - same set for the repeat
- `landscape/assertions.txt` - parsed assertion record

Operational note: the emulator window manager was still locked to user rotation
1 from the earlier bug repro, so `settings put system user_rotation` alone did
not rotate. `wm user-rotation lock 0` / `lock 1` was used and is captured in
`connected/commands.txt`.

## Release startup - 3 cold runs

Portrait, `wm user-rotation lock 0`, logcat cleared before every launch.

| Run | Status | LaunchState | TotalTime | WaitTime | PID after 3 s | FATAL / ANR |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | ok | COLD | 591 ms | 598 ms | 20654 | 0 / 0 |
| 2 | ok | COLD | 531 ms | 532 ms | 20699 | 0 / 0 |
| 3 | ok | COLD | 604 ms | 609 ms | 20743 | 0 / 0 |

All runs also have 0 `E AndroidRuntime` and 0 `ClassCastException`. Raw
`am start -W` outputs and PID captures are in `startup/`; grep counts are in
`startup/logcat-checks.txt`.

## Connected tests (debug, integration branch)

Release was uninstalled. Debug APK was assembled, installed, and granted
`ACCESS_COARSE_LOCATION`, `ACCESS_FINE_LOCATION` and `POST_NOTIFICATIONS`.
`ACCESS_BACKGROUND_LOCATION` is not declared in the merged debug manifest; the
grant command is a no-op and no test required it (`connected/grants.txt`).

| Suite | Receipt | Started | Passed | Failed | Errors | Skipped | Source |
| --- | --- | --- | --- | --- | --- | --- | --- |
| `:presentation:connectedDebugAndroidTest` | `20261126T082025Z-c8b01901` | 197 | 196 | 1 | 0 | 0 | head `7b065e4`, tree `877ec44`, dirty false |
| `:app:connectedDebugAndroidTest` | `20261126T082912Z-03789619` | 6 | 6 | 0 | 0 | 0 | head `7b065e4`, tree `877ec44`, dirty false |

### The one presentation failure is a text/copy regression at HEAD

`dev.ridehailing.mobile.presentation.auth.LoginScreenTest#loginScreen_loadingState_showsProgressIndicator`

- Production string in `LoginScreen.kt`: `"Verifying session."` (U+002E full stop)
- Test assertion in `LoginScreenTest.kt`: `"Verifying session…"` (U+2026 ellipsis)
- Compose reports: no node satisfies text `Verifying session.`
- The `7b065e4` diff changed the loading copy from the ellipsis to the period but
  did not update the assertion.

This is deterministic and isolated: the other 196 presentation tests and all 6
app tests pass. `docs/INTEGRATION-2026-11-26.md` records 197/197 presentation at
`bd01832`, so this is introduced by the v1.1.0 fix commit, not a pre-existing
failure. Raw case and codepoint analysis: `connected/presentation-failure.txt`.

Per instructions this verification did not edit the application or test code;
the failure is reported as a blocker for a fully green connected board.

### Receipt notes

- Receipts were written by `android/scripts/run-gradle-with-receipt.py`. The
  brief named `scripts/run-gradle-with-receipt.py`; the wrapper is under
  `android/` on this branch. The same invocation was used with the corrected
  path and `ANDROID_HOME=C:\Users\leanh\Android\Sdk`.
- Raw receipts remain under `android/build/test-receipts/` (gitignored).
  `connected/*-receipt-summary.json` keeps the IDs, source head/tree/dirty,
  device observations, XML hashes and counts; `displayDetails` is omitted for
  size.
- Result XMLs are copied as `connected/presentation-results.xml` and
  `connected/app-results.xml`.

## Verdict

- Release landscape-IME bug: **fixed and verified twice** (PASS, same bounds).
- Release startup and runtime keep rules: **PASS** (3/3 cold, 0 FATAL/ANR/CCE).
- App connected: **PASS** 6/6.
- Presentation connected: **196/197**; the single failure is a deterministic
  copy/test mismatch introduced by `7b065e4`. It does not affect release startup
  or the landscape fix, but it blocks a claim of a fully green connected suite.

No push, tag or merge was performed. Evidence commit is local to
`leader/integration-v1.1`.
