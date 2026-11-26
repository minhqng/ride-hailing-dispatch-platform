# Compact and adaptive coverage

Final executed results are linked from validation-summary.md. A constrained
Compose region and an actual OS window are labelled separately.

| Configuration | Mechanism / oracle | Scope |
|---|---|---|
| 320dp compact | BookingCompactLayoutTest at 320x480; CompactRecoveryActionTest at 320x240 | Production form and recovery controls must scroll into view and dispatch exactly one explicit event |
| Ordinary phone | API36 task AVD, physical 1080x1920 at 420dpi | Phone subset exposed offscreen assumptions; final full suite ran at 960x360dp, as recorded by accessibility sidecars |
| Short/wide | Native baseline and fixed Booking at 1920x720 / 320dpi | Actual 960x360dp window, real native gesture behavior and explicit map-hide alternative |
| Large text | LocalDensity fontScale=2 in 320dp constrained Booking/recovery tests | Actual Compose glyph/layout scaling; not labelled as a system display-setting or TalkBack walk |
| Keyboard | Existing PIN tests require real visible IME and button bounds; Booking field interaction is separately recorded when executed | No keyboard screenshot alone proves reachability |
| >=600dp / resizable | Actual large OS window and existing lifecycle/FGS harness where executed | Results and measured smallest width in the final summary; no claim from the historical mislabeled visual captures |
| Activity destruction | Explicit ActivityScenario.recreate with identity and ViewModel observations | Distinct from in-place configChanges handling and actual process death |

The first full phone run executed 189 tests and found 12 failures in existing
interaction tests that assumed all controls were initially on-screen. The
permission subset independently failed visibility assertions on all four
targets (8 cases, 4 failures). Legal scrolling before tapping made that subset
pass 8/8 without changing any production callback. Related Driver Trip, Rider
refresh, Booking retarget and logout tests now require displayed targets after
scrolling and retain their original event/state assertions. Permission callback
assertions now use JUnit and remain active without JVM assertion flags.

These repairs do not force every item above the fold, increase the test window
to conceal clipping, invoke callbacks directly, disable checks or remove prior
assertions. Final full-suite results supersede the failed interaction run;
both receipts remain available.

Final presentation suite: 189/189 pass at API36, 960x360dp, density320, fontScale1. The large-window supplemental run passes all three Booking layout cases in an actual 2160x1920px / 420dpi window (about 823x731dp), allowing the requested 640dp-wide region. Its preceding emulator-exit interruption is retained separately. No single configuration proves all physical-device layouts.
