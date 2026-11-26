# v1.1.0 release fix verification - 2026-11-26

## Scope and baseline

This note records verification of the v1.1.0 release fix on
`leader/integration-v1.1` at `7b065e40cfe121d87a4e8f47fbf836eb282f22ac`
(tree `877ec44f3214afe4e828c3a3887e4244efe2d678`). The fix commit is titled
`fix(android): keep release bridges and expose login submit above the IME`.

The work was verification and evidence only:

- no application or test code was edited;
- no commit was pushed, tagged or merged;
- the only commit made by this work is the local evidence/docs commit on
  `leader/integration-v1.1`.

Artifact and device identity:

| Item | Value |
| --- | --- |
| Package | `dev.ridehailing.mobile`, versionName `1.1.0`, versionCode `2` |
| Unsigned APK sha256 | `989fdf7e71c277039ab14533e47bafa4bc7c99968495e1c5bb44751428a11ddb` |
| Installed/signed base.apk sha256 | `0947d63370bea5161f3c4656500abb6ace878e7feb05f3fbfbda0a4df04e5d55` |
| Device | `emulator-5554`, API 36 / Android 16, 1080x1920 @ 420 dpi, skiagl |
| Fingerprint | `google/sdk_gphone64_x86_64/emu64xa:16/BE2A.250530.026.F3/13894323:userdebug/dev-keys` |

## Results

| Gate | Result |
| --- | --- |
| Release landscape-IME, run 1 | **PASS** - `Sign In` text `[904,268][1017,311]`, button `[63,226][1857,352]`, IME top 394, field `r8probe` |
| Release landscape-IME, run 2 | **PASS** - identical bounds and IME top |
| Release startup, 3 cold runs | **PASS** - 591 / 531 / 604 ms, COLD, PID alive, 0 FATAL / 0 ANR / 0 `ClassCastException` |
| `:app:connectedDebugAndroidTest` | **PASS** - 6/6, receipt `20261126T082912Z-03789619` |
| `:presentation:connectedDebugAndroidTest` | **196/197**, receipt `20261126T082025Z-c8b01901` |

Both connected receipts were produced from head `7b065e4`, tree `877ec44`, with
`dirty: false`.

### Landscape-IME detail

The prior bug was `Sign In` absent at ROTATION_90 with the IME open. In both
runs the release app was cold-launched in portrait, rotated to landscape
(1920x1080), the account field tapped, `r8probe` typed, and the UI dumped while
the IME was visible. The IME source frame is
`[136,394][1920,1080] visible=true`; the submit text bottom (311) and clickable
button bottom (352) are above the IME top (394). Screenshots show the keyboard
with the full-width button directly above it.

One operational detail: the emulator window manager was still locked to user
rotation 1 from the earlier repro, so changing `settings put system
user_rotation` alone did not rotate. Verification used
`wm user-rotation lock 0` / `lock 1`.

### Connected-test regression at HEAD

The single presentation failure is:

`dev.ridehailing.mobile.presentation.auth.LoginScreenTest#loginScreen_loadingState_showsProgressIndicator`

- `LoginScreen.kt` now renders `"Verifying session."` (U+002E full stop).
- `LoginScreenTest.kt` still asserts `"Verifying session…"` (U+2026 ellipsis).
- Compose therefore finds no matching node.

The `7b065e4` diff changed the loading copy but not the assertion. This is
deterministic and isolated; the other 196 presentation tests and all 6 app tests
pass. `docs/INTEGRATION-2026-11-26.md` recorded presentation 197/197 at the
prior integrated baseline `bd01832`, so the failure is introduced by this fix
commit rather than pre-existing. It does not affect release startup or the
landscape fix, but it blocks a claim that the connected board is fully green.

## Evidence

- `evidence/integration-2026-11-26/r8-runtime/fix-v1.1.0/README.md` - result
  summary, hashes and file index.
- `evidence/integration-2026-11-26/r8-runtime/fix-v1.1.0/landscape/` - two runs
  with screenshots, uiautomator XML, insets excerpts and parsed assertions.
- `evidence/integration-2026-11-26/r8-runtime/fix-v1.1.0/startup/` - three
  `am start -W` outputs, PID captures and FATAL/ANR checks.
- `evidence/integration-2026-11-26/r8-runtime/fix-v1.1.0/connected/` - receipt
  summaries, result XMLs, the failure case, grants and reproduction commands.

## Boundary

The release APK was uninstalled before the debug connected suites, as required
to avoid the signature conflict; the debug/test APKs were removed by the
connected runner afterwards. The signed release identity is recorded from the
installed `base.apk` before uninstall. `ACCESS_BACKGROUND_LOCATION` is not
declared by the merged debug manifest; the grant attempt has no effect and no
test required it.

Recommended follow-up (not applied here): align the loading copy and the test
assertion in a separate code change, then re-run the presentation connected
suite.
