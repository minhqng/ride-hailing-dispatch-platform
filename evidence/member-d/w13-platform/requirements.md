# Android platform verification scope

Scope: D-W13-08, D-W13-09 and D-W13-10. Rider recovery evidence remains in
the separate, preserved `w13-rider-recovery` directory.

## Source of truth

The repository hierarchy is defined by `docs/README.md`. The safety contract
RHI-020/RHL-005, architecture sections 4.4/5, verification sections 12.11-13
and Member D section 17 govern this proof. Navigation and layout changes
never authorize business mutations. Canonical Trip/Driver state remains
server-owned; a debug repository fixture does not establish backend E2E.

Official platform mechanics checked:

- [Android 16 target behavior](https://developer.android.com/about/versions/16/behavior-changes-16):
  target-36 apps cannot opt out of edge-to-edge on Android 16; supported back
  dispatch is required.
- [Predictive back](https://developer.android.com/guide/navigation/custom-back/predictive-back-gesture):
  gesture navigation and supported AndroidX callbacks must be distinguished
  from a legacy key injection.
- [Resizability](https://developer.android.com/develop/adaptive-apps/guides/app-orientation-aspect-ratio-resizability):
  the large-screen threshold is measured smallest width of at least 600dp.

## Existing mechanisms and required proof

| Requirement | Inspection classification | Existing mechanism | Required executable acceptance |
| --- | --- | --- | --- |
| D-W13-08 | PARTIAL | Navigation Compose graphs and Driver Superseded BackHandler; acknowledgement stops local old-trip tracking and navigates without forcing backend offline | Gesture/back/pop/dialog/loading cases preserve repository mutation counts; explicit business control is separate |
| D-W13-09 | PARTIAL | MainActivity enableEdgeToEdge, AppScaffold safeDrawing and existing keyboard/PIN tests | Real system inset bounds, input/action reachability, scrolling and unchanged business state on API36 |
| D-W13-10 | PARTIAL | Rider Home real display-size change and explicit recreation tests | Rider/Driver continuity and mutation assertions under in-place resize and recreation, on phone and measured large-window configuration |

These classifications describe the inspected starting implementation, not
test outcomes. Final command receipts and the verification matrix record
executed results separately.

## Proof boundaries

Test domain ports observe calls from production screens/ViewModels; they are
not production services. Unavailable business command ports must be disclosed
instead of represented by invented counters. Driver process death, background
FGS restart, later platform work and authenticated backend E2E are separate
work boundaries.
