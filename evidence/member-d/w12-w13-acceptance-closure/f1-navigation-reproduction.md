# F1 navigation failure reproduction and classification

## Source reviewed

`android/presentation/src/androidTest/kotlin/dev/ridehailing/mobile/presentation/platform/PlatformNavigationBehaviorTest.kt`

Pre-fix state at `ac6456ecb60cf2d10b3f7dff4cb9579faa0e0148`:
`assertHomeRoute` read `navController.currentDestination` immediately after
`visible(...)`.

## Prior failure evidence (independent review)

Directory: `D:/d-w14-independent-review-20261125`.

- `connected-full-review.xml`: 189 testcases; 3 failures.
  1. `driverGestureBackPopsActiveTripWithoutMutation` —
     `AssertionError` at `PlatformNavigationBehaviorTest.kt:288` inside
     `assertHomeRoute`.
  2. `riderGestureBackPopsActiveTripWithoutCancellation` — same assertion at
     the same line.
  3. `driverDialogGestureDismissesWithoutConfirmingBusinessAction` —
     `assertDoesNotExist` found the “Unable to Pick Up?” dialog still present
     at `PlatformNavigationBehaviorTest.kt:78` right after the edge swipe.
- `full-run-lastanr.txt` / `full-run-logcat.txt`: input-dispatch ANR on the
  loaded API 36 emulator during the same run.
- `gesture-focused-review.txt`: isolated reruns — dialog passed; driver gesture
  failed once then passed twice; rider gesture failed once.
- Device profile: 1920×720 px at density 320 = 960×360 dp, API 36,
  `navigation_mode=2` (recorded in `land2.xml` bounds and the review scripts).

## Classification

The three failures share one cause, not three product defects:

1. `visible("Rider Home"/"Driver Dashboard")` observes composed content.
   Predictive back composes the incoming destination during the gesture
   preview, before the navigation pop is committed. `compose.waitForIdle()`
   after `adb input swipe` does not cover the system gesture commit, so the
   immediate `currentDestination` read can still observe the Trip destination.
2. Dialog dismissal has the same asynchronous boundary: the dialog leaves the
   semantics tree only after the committed back action. The immediate
   `assertDoesNotExist` could observe the pre-dismiss frame.
3. The input-dispatch ANR lengthens those windows; it does not change the
   contract. Treating the failures as “environment flakes” would hide a real
   assertion-timing defect.

No evidence of a production navigation defect was found: in every passing
rerun the destination eventually committed to Home, and the business-command
counters stayed empty. The fix is test synchronization, not a navigation
change.
