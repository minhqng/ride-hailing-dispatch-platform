# Booking layout and coordinate proof

## Native baseline and repair

The baseline APK was built from an archive of the exact original W14 head
`1c6ad36f491ee243c8894c929bdc22be8a5ccbb7`, without changing any branch or
worktree. Device: API 36 emulator, 1920x720 pixels at 320dpi (960x360dp).

Actual captures under `android/build/w14-evidence/`:

- `baseline-short-initial.png`: native OpenFreeMap tiles, heading and selectors.
- `baseline-after-header-swipe.png`: header moved above the native surface.
- `baseline-after-map-swipe.png`: native map consumed the center swipe; journey
  controls remained outside the visible hierarchy.
- `baseline-after-gutter-swipe.png`: x=15px gutter swipe reached summary and
  Submit, demonstrating a legal alternative and an observed S2 classification.
- `fixed-short-map-hidden.png` and `fixed-short-submit-reachable.png`: the
  explicit Hide map action and normal scrolling expose summary and Submit.

The repaired-layout capture APK is preserved at
`android/build/w14-evidence/native-layout-captured.apk`, SHA-256
`4b62ca44658acbb141a0a630a2fcbef4559549e096a6e6d73ca50bb853645a03`.
It was captured before the later contrast repair; the native adapter and Booking
layout source are unchanged by that repair. It is a debug presentation fixture,
not production CreateRide E2E. Final-candidate artifacts are separately indexed
by the evidence manifest; the earlier APK is not mislabeled as final release.

Native height now uses half the available window, bounded to 120..340dp, rather
than width alone. Selection controls wrap, journey rows stack, and the renderer
can be hidden without discarding input. Manual input is available during loading,
failure and successful style loading. No business command is emitted by resizing
or hiding/reloading the map.

## Independent input and lifecycle assertions

BookingCoordinateSummaryTest preserves +/-180 controls and rejects 181, -181,
540 and nonfinite values. The original parser ran red (2 cases, 1 failure);
the final JVM suite includes the green repaired cases. Submit still uses the
existing ViewModel/domain validation and cannot accept an invalid raw value.

BookingActivityRecreationTest proves a replacement Activity with the same
retained ViewModel, both selected endpoints, saved target selection, visible
validation after another recreation, zero requests from invalid input and only
one attempted valid CreateRide across subsequent recreation. Its repository
fails offline and never fabricates a Created Trip.

BookingCompactLayoutTest checks maximum 320x480, 640x240 and 320x400dp / fontScale
2 constraints. Actual dimensions are limited by the device window: a portrait
phone cannot by itself prove an actual 640dp-wide region. Large-window execution
is recorded separately in the validation summary. Assertions require summary,
manual fields and Submit to become displayed through legal scrolling, with zero
implicit actions and exactly one explicit Submit callback.

## Offline native observation

With app data cleared, airplane mode enabled and Wi-Fi confirmed disabled, the
real native style attempt remained LOADING during the recorded observation.
Reload, Hide map and manual entry remained usable; `offline-manual-fields.png`
and its hierarchy show real coordinate fields. No delay was used to fabricate
Ready or Failed. This is actual loading/fallback evidence, not a proven Failed
callback, a reproduced TLS failure or complete native tile readiness.
