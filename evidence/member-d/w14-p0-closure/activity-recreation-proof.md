# Lifecycle proof boundaries

| Boundary | Mechanism | Evidence and limits |
|---|---|---|
| In-place configuration handling | Existing debug map harness / existing explicit configChanges hosts | Resize can preserve one Activity; it is not Activity destruction |
| Authentic Activity recreation | New BookingRecreationTestActivity has no configChanges override; ActivityScenario.recreate | Test requires different Activity identity and same retained ViewModel, selections, target, validation and command counts |
| Actual process termination | Existing process-kill harness uses am force-stop, healthy-transport PID absence and new PID after relaunch | Historical fixture receipts are audited in w12-w13-gap-handoff.md; force-stop is not system LMK or authenticated backend recovery |

The Booking recreation fixture uses a failing TripRepository. Invalid manual
longitude never reaches createRide; one valid attempted request remains one
after another recreation. No optimistic Created/Completed state is introduced.
The normal screen state holder, actions, use case and layout are production code.

Camera continuity across renderer disposal/retry is not asserted or promised.
The library's style readiness cannot prove complete tiles, and saved READY from
a prior renderer is no longer restored as current evidence. Pickup PIN remains
remember-only transient input; the existing PIN recreation/privacy tests remain
part of the connected regression.

Fresh command, XML totals and actual window profile belong to validation-summary.md.
No rotation screenshot is promoted into process-death proof.
