# W12 PIN process-death proof (D-W12-08)

Two layers, deliberately separated:

## Activity recreation (configuration)

`PickupPinEntryRecreationTest.enteredPinIsDiscardedOnActivityRecreation`:
enter `123456`, submit once, recreate the Activity; the field is empty, the
progress is `0 of 6`, both actions are disabled, and no second submission is
emitted. This proves no `rememberSaveable`/saved-state path.

## Actual process destruction

`DRIVER_READY_TO_START` harness scenario
(`w13/driver-ready-to-start-process-proof.md`):

1. production `PickupPinEntry` receives synthetic PIN `482915` →
   `6 of 6 digits entered`;
2. no submit is dispatched;
3. logcat, app-private storage (`run-as`) and UI artifacts are checked for the
   clear PIN and must not contain it;
4. `am force-stop` destroys the process; PID absence is transport-confirmed;
5. relaunch in a new PID → `0 of 6 digits entered`, `Unverified`, Start
   disabled, zero VerifyPickupPin/Start.

This is real OS process destruction of a debug-hosted production component,
not the authenticated Driver flow. The authenticated READY_TO_START + real
challenge refetch remains blocked by A-W12-M03/M06.
