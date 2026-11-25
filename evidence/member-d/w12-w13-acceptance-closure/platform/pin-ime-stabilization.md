> Historical record corrected during Phase 2 repair. See the superseding [correction ledger](../../phase2-review-repair/historical-evidence-corrections.md). Original bytes remain in the repair snapshot.

# PIN IME assertion stabilization (W12-10 / platform)

## Failure

During ledger run A (2026-11-25 11:10–11:20, fresh emulator boot):

```text
PlatformNavigationBehaviorTest.pinSubmitRemainsAboveRealImeAndBackOnlyHidesKeyboard
java.lang.AssertionError at PlatformNavigationBehaviorTest.kt:203
TestRunner: run finished: 192 tests, 1 failed, 0 ignored
```

The failing assertion was the safe-top bound check (not the IME-clear check).
The original test waited only for `WindowInsetsCompat.Type.ime().isVisible`,
then sampled the submit bounds once. During the IME/layout settle the button
can be measured outside the safe area for a frame even though the production
layout is correct; the bare assertion had no values, so the exact transient
was invisible.

The failed XML/log are preserved as
`validation/connected-ledger-A-failed.xml` / `.log`.

## Fix

The test now polls the real submit bounds and real inset values until:

```text
bounds.bottom <= imeTop + 1
bounds.top    >= safeTop - 1
```

with the standard 20 s bound. Timeout throws an AssertionError containing
`bounds`, `imeTop` and `safeTop`. The explicit assertions remain, the real IME
is still requested, back still only hides the keyboard, and the submission
counter still proves no implicit submit.

No production layout was changed: the button is in the same scaffold/IME
padding path as before.

## Verification

- 3/3 isolated executions PASS after the fix.
- Ledger runs are recorded in `navigation-stabilization.md` and
  `validation/validation-summary.json`.
