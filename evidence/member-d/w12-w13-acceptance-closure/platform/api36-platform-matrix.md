> Historical record corrected during Phase 2 repair. See the superseding [correction ledger](../../phase2-review-repair/historical-evidence-corrections.md). Original bytes remain in the repair snapshot.

# API 36 platform matrix (D-W13-08/09/10, D-W14 requirements)

## Device profile

```text
AVD: W14_REVIEW (sdk_gphone64_x86_64)
API: 36 (SDK 36), targetSdk 36
Display override: 1920x720 px
Density: 320 dpi
Window: 960x360 dp, smallestScreenWidth 360 dp
Navigation mode: 2 (gesture)
Edge-to-edge: enabled by the host activities
Font scale: default (resize tests also cover 1.0/1.3 scenarios)
```

Measured from `PlatformProof` logcat in final connected run 1
(`validation/platformproof/platformproof-ledger-A.txt`) and the per-test logs.

## Predictive back / gesture / dialog

| Case | Result | Evidence |
|---|---|---|
| Rider gesture back pops active trip without cancellation | PASS | `PlatformNavigationBehaviorTest`, command map `{}` |
| Driver gesture back pops active trip without mutation | PASS | command map `{}` |
| Gesture back during Driver loading | PASS | one canonical read, no command |
| System back pops offer without rejecting | PASS | `{}` commands; Offer port query-only |
| Dialog gesture dismissal | PASS | dialog gone, `{}` before explicit confirm |
| Rider confirmation back never cancels | PASS | `{}` until explicit confirm |
| Superseded acknowledgement stops only local tracking | PASS | tracking stops, no command |
| Explicit Start/Complete followed by back | PASS | exactly one command |
| Back navigation does not commit | Negative control verified | `homeRouteAssertionRejectsWrongDestination` |

The final source runs all 192 tests with 0 failures (see
`validation/validation-summary.json`).

## Edge-to-edge / insets

Measured safe bounds at 1920x720 px / density 320:
`safe=(left=0, top=48, right=1920, bottom=672)` — status bar 24 dp, navigation
bar 24 dp. Controls stayed inside those bounds:

```text
Rider Home / View active trip        bounds=80..1840 x 192..624
Rider Trip / Current Ride            bounds=826..1095 x 192..281
Rider Trip / Cancel ride             bounds=48..1872 x 528..624
Driver Home / Driver Dashboard       bounds=774..1146 x 192..281
Driver Home / View Trip Details      bounds=80..1840 x 492..588
Driver Home / Refresh Status         bounds=48..1872 x 528..624
Driver Trip / Driver Accepted        bounds=883..1070 x 200..228
Driver Trip / Unable to Pick Up      bounds=139..1781 x 544..624
```

All controls have non-empty bounds and no command is dispatched by the inset
checks.

## Keyboard / IME

`pinSubmitRemainsAboveRealImeAndBackOnlyHidesKeyboard`:

```text
IME visible: true
IME top = 318 px (159 dp at density 320)
PIN submit bounds = (131,222)-(1920,318)
safe top = 48 px
backSubmissions = 0 (back hides keyboard only)
explicitSubmissions = 1
```

The PIN submit action clears the real IME. The wider landscape-login IME
condition is recorded separately in `landscape-ime.md`.

## Large / resizable windows

All eight resize cases (Rider Home/Trip, Driver Home/Trip; in-place and
recreation) measured `960 -> 768 dp` width, `smallestScreenWidth 360 -> 324`,
and asserted:

- in-place resize keeps the same Activity and ViewModel;
- explicit recreation keeps the ViewModel but replaces the Activity;
- one FGS/service instance, no duplicate command;
- pending cancel/complete remain single after recreation;
- recovery marker and visible identity survive.

Raw lines: `validation/platformproof/platformproof-ledger-A.txt` (`resize entry=...`).

## Scope limitation

This is a constrained 960×360 dp emulator profile with programmatic window
resize, not a full physical-device-wide matrix. Status/navigation reachability
is asserted for the listed controls, not every screen state. Manual TalkBack is
separate (`talkback-status.md`).
