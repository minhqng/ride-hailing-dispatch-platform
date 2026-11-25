> Historical retention correction: the superseded full-run XML and its stack are missing. The retained Gradle failure log is genuine; no XML/stack has been reconstructed.

# Navigation stabilization proof (F1)

## Change

`PlatformNavigationBehaviorTest.kt`:

- `assertHomeRoute` now polls the **committed** `currentDestination` on the
  main thread with a 20 s bound and fails with the observed route when the pop
  never commits.
- The dialog case waits (bounded) for the dialog title to leave the semantics
  tree before asserting absence, then keeps the visible trip assertion.
- A negative control (`homeRouteAssertionRejectsWrongDestination`) proves a
  wrong destination still fails the assertion.
- The real edge swipe, role-correct route checks, visible-screen assertions and
  business-command counters are unchanged. No sleeps, retries, skips or direct
  `NavController` navigation were added.

## Isolated executions

| Case | Result |
|---|---|
| `driverGestureBackPopsActiveTripWithoutMutation` | PASS |
| `riderGestureBackPopsActiveTripWithoutCancellation` | PASS |
| `driverDialogGestureDismissesWithoutConfirmingBusinessAction` | PASS |
| `homeRouteAssertionRejectsWrongDestination` (negative control) | PASS |

Device: `W14_REVIEW` API 36, 1920×720 px / density 320 (960×360 dp),
`navigation_mode=2`, verified by `settings get secure navigation_mode` inside
`gestureBack`.

Final isolated XML receipts are stored under `validation/isolated/` after the
final source checkpoint.

## Full connected runs

| Run | Source | Tests | Failed | Ignored | Duration | Artifact |
|---|---|---|---|---|---|---|
| Pre-change reproduction review | `7906c70` (reviewed tested source) | 189 | 3 | 0 | 14m21s | `connected-full-review.xml` (external review dir) |
| Pre-ledger run (F1 fix only, before W12 additions) | Phase 2 worktree build at 2026-11-25 10:04 | 190 | 0 | 0 | 8m31s | `validation/connected-run1-pre-w12.xml` |
| Pre-ledger run (final source) | Phase 2 worktree, 2026-11-25 10:27 | 192 | 0 | 0 | 25m26s | `validation/connected-run1-final.xml` |
| Ledger attempt 1 | final source, same boot | no result | n/a | n/a | hung | `connected-run2-attempt1-hang.log` |
| Ledger A (first) | final source, same boot | 192 | 1 | 0 | 9m55s | `validation/connected-ledger-A-failed.xml` (PIN IME settle) |
| Ledger A (retry) | IME fix, same boot | 192 | 1 | 0 | 31m26s | MISSING full-run XML; retained external `connected-ledger-A-retry-failed.log` (BUILD FAILED) |
| Cold-boot A (first) | final source, fresh boot | 192 | 1 | 0 | 9m38s | `validation/connected-coldA-failed.xml` (PIN submit display settle) |
| Cold-boot A (second) | display-settle fix, fresh boot | 192 | 1 | 0 | 8m26s | `validation/connected-coldA2-failed.xml` (PIN oscillation during IME animation) |
| Cold-boot A (final) | IME stabilization + single scroll | 192 | 0 | 0 | 8m30s | `validation/connected/ledger-A-final.xml` |
| Cold-boot B (final) | final source, fresh boot | 192 | 0 | 0 | 9m08s | `validation/connected/ledger-B-final.xml` |
| Cold-boot C (final) | final source, fresh boot | 192 | 0 | 0 | 9m20s | `validation/connected/ledger-C-final.xml` |

Ledger attempt 1 (2026-11-25 10:59–11:07) stalled inside
`CompactRecoveryActionTest[empty]` with no test result: the instrumentation
main thread was blocked in `HardwareRenderer.nDestroy`, the process stayed at
~57% CPU, and no TestRunner event appeared for 7+ minutes. The run was killed,
the attempt preserved, and the emulator was cold-rebooted. It is not counted as
either a PASS or a test failure; it is an emulator graphics-infrastructure hang.

Ledger A (first, 9m55s) failed `pinSubmitRemainsAboveRealImeAndBackOnlyHidesKeyboard`
because the safe-top bound was sampled before the IME/layout settled. The test
now polls the real bounds; see `platform/pin-ime-stabilization.md`. Three
isolated reruns passed.

Cold-boot A first attempt (9m38s) failed the same PIN IME test even earlier:
`performScrollTo().assertIsDisplayed()` ran before the IME reflow reached the
scrollable column, so the submit action was momentarily off screen. The test
now polls scroll+display with the standard bound and then lets the bounds/inset
settle. Five isolated reruns passed.

Ledger A retry (31m26s, same boot) failed
`supersededGestureAcknowledgementOnlyStopsLocalTrackingAndPops`: after a real
edge swipe, `Driver Dashboard` never appeared within 20 s (26.8 s test). The
gesture cases now assert the committed route first, so a future non-commit
reports the actual destination; the superseded case then passed 5/5 isolated
runs. No retry of the gesture is performed inside a run. The failure occurred
under sustained emulator load (Choreographer skipped 30–189 frames, guest load
>4 on 4 cores, no ANR logged). To isolate the remaining ledger from cumulative
emulator degradation, each ledger run starts from a cold boot of the same
documented AVD/image/profile with no concurrent host build load. Reboots are
recorded; the tests themselves are consecutive and no result-bearing failure is
hidden. Any result-bearing failure restarts the ledger from zero and is
preserved.
