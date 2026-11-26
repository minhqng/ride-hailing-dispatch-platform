# Explicit rotation and true sw600 adaptive proof (F-06 §25–§26)

Scripted instrumented proof: `TrackingSessionFencingTest.window(false|true)` on the production `RideHailingNavHost` fixture host with the real tracking coordinator and real OS FGS. Device: `emulator-5560` (AVD `D_PHASE2_REPAIR`, physical 1080×1920 @420 dpi).

## Explicit rotation (real display change)

- Rotation controlled by `UiAutomation.setRotation(ROTATION_FREEZE_0 / ROTATION_FREEZE_90)`; unfreeze in cleanup — a real platform rotation, not a resize relabel.
- Observed configuration (orientation, widthDp, heightDp, smallestWidthDp):
  - before: `[1, 411, 731, 411]` (portrait)
  - after: `[2, 731, 411, 411]` (landscape)
- `activityCreations=1` (in-place configuration change, no recreation), transport collectors `1`, business mutations `0`; the same `ServiceRecord` identity is retained and the canonical trip (`platform-trip`) plus the `View Trip Details` action remain present (asserted via the live Compose hierarchy).

Receipt: `platform/fencing-rotation-metrics.txt` (`RotationTabletProof: tablet=false …`).

## True sw600 window

- `wm size 1600x2560`, `wm density 240` on the resizable emulator; waited until the override was active before launch.
- Observed configuration: `[1, 1067, 1707, 1067]` — a genuine `smallestScreenWidthDp = 1067 ≥ 600` window (not a wide-landscape phone at sw411).
- Critical action reachable, canonical resource visible, `activityCreations=1`, collectors `1`, mutations `0`.

Receipt: `platform/fencing-rotation-metrics.txt` (`RotationTabletProof: tablet=true …`).

Classification: this is an emulator window override producing a real sw≥600 configuration; it is **not** claimed as physical tablet hardware. The separate 320 dp constrained-component evidence from W14 remains a composable-scope proof, not device-wide coverage.

## Environment notes

- The reviewer AVD `W14_REVIEW` retains the Phase 2 display profile `1920x720 @320 dpi` (landscape). Two configurations were used for regression:
  - **Reset to physical portrait** (`wm size/density reset`): the full app-module instrumentation suite passes **6/6**, including this explicit rotation proof and the sw600 proof.
  - **Historical profile restored** (`1920x720 @320`): used for the presentation suite, which reproduces the historical accessibility/resize results; the rotation scenario cannot start from that landscape baseline and is not run there.
- One earlier full-suite attempt on `emulator-5560` observed a display restore from a preceding resize leaking into the rotation start; the test now re-freezes rotation once if the activity is not portrait after launch. All subsequent runs (standalone, app suite on the reset W14_REVIEW) pass.
- Cleanup restores `wm size/density` to the captured values and unfreezes rotation; `emulator-5560` returned to `1080x1920 @420`, no overrides. `W14_REVIEW` was left with its original historical profile after the final presentation run.
