# F1 negative control

Test: `PlatformNavigationBehaviorTest.homeRouteAssertionRejectsWrongDestination`

Scenario: launch the production Driver graph directly on `DriverTrip`, wait
for “Driver Accepted”, then call the corrected `assertHomeRoute(driver = true)`
with a 2-second bound. No back gesture is executed.

Expected and observed:

- the synchronized assertion detects that `DriverHome` never commits;
- it throws `AssertionError` with
  `Back navigation never committed to DriverHome within 2000ms;
  currentDestination=<DriverTrip route>`;
- the message names the actual destination (`DriverTrip`), so a wrong or
  absent destination cannot silently pass;
- no business-command counter is incremented.

The test passed in the isolated run and in the full 190-test run
(`connected/run1-pre-w12.xml`). It deliberately exercises the failure branch;
it is a control for the assertion, not for the app’s back behavior.
