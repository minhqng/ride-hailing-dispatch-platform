# Connected device evidence — D Phase 2 repair

Verified 2026-11-26 at source checkpoint `526552500ed9b555b82784123a9fc8457b1189d2` (tree `0ae997ecc41e0a0812a45f3354bd7f996de17e25`), worktree clean in both receipt source snapshots.

## Device profile

- Serial `emulator-5554`; Android SDK emulator with `system-images;android-36;google_apis;x86_64`.
- API 36; `wm size` = `Physical size: 1080x1920`; `wm density` = `Physical density: 420`; `sys.boot_completed=1`.
- Runtime permissions granted before the app suite (the tests assert the runner granted them): `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`, `POST_NOTIFICATIONS`, `ACCESS_BACKGROUND_LOCATION`.

## Presentation suite — 196/196 PASS

- Receipt: `android/build/test-receipts/20261126T032030Z-57c57740` (sha256 `90d3e25c2f60e1c4eb6c078d766d6b5938dd1bb90f662ff5f7f5923791d21db1`).
- Covers `CoreScreenAccessibilityTest` 40/40 (all five Login states and eight Driver Trip states, including the three Login and two Driver Trip identities that previously failed strict ATF checks), `RiderHomeWindowResizeTest` 3/3 (in-place, recreation, ineffective-resize negative control), `PlatformNavigationBehaviorTest` 10/10 resize/recreation identities, `AccessibilityCheckOutcomeTest` 3/3, `W14AccessibilityFindingsSmokeTest` 3/3, and `W14AccessibilityNegativeControlTest` 1/1.
- The run ran the complete presentation connected suite, not a filtered subset.

## App suite — 6/6 PASS

- Receipt: `android/build/test-receipts/20261126T032952Z-8eb77912` (sha256 `4d8299f7535369cb4a4d28a49b27e8712335329222dfaef6bb0e4b37edcf0a75`).
- `TrackingSessionFencingTest` 4/4: production logout and principal replacement stop the foreground service and reject the old grant; explicit display rotation keeps tracking and the current resource; true sw600 tablet keeps the critical action reachable.
- `TrackingWindowResizeTest` 2/2: the two original resize identities (`realInPlaceResizeKeepsSingleForegroundServiceStart`, `recreationAfterResizeKeepsSingleForegroundServiceStart`).
- Logcat proof from the passing run:

```text
TrackingResizeProof: recreated=true serviceIdentity=7388cec lastStartId=1 width=411->329 sw=329 collectors=1 mutations=0 activitySame=false vmSame=true
TrackingResizeProof: restored size=physical density=physical serviceRunning=false
TrackingResizeProof: recreated=false serviceIdentity=7e96398 lastStartId=1 width=411->329 sw=329 collectors=1 mutations=0 activitySame=true vmSame=true
TrackingResizeProof: restored size=physical density=physical serviceRunning=false
```

## Environment note

The first app-suite attempts failed 6/6 at the permission precondition (`expected:<0> but was:<-1>`) because the presentation run removed the app package and its runtime grants. After reinstalling the debug APK and granting the four permissions with `adb shell pm grant`, the suite passed 6/6. The receipt source snapshot is clean; the permission grant is device setup, not a worktree change.

## Limits

- The emulator is not a physical device; the proof covers the specified API 36 1080×1920@420 profile and the debug/release harness, not physical TalkBack or a live authenticated two-device journey.
- Manual TalkBack and live authenticated Android/backend acceptance remain team/human gates (see `../review-findings.md`).
