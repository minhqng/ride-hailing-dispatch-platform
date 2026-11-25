# D-W13-05B Driver ACCEPTED process-death proof

Receipt: `w13/harness/process-kill-summary-DRIVER_ACCEPTED-20261125-102046.md`.

## Scenario

Force-stop of the production `DriverTripViewModel` host with a persisted
canonical fixture: trip `...d013`, reservation `reservation-fixture-d-w13`,
round 2, assignment `driver-fixture-d-w13`, Driver status `RESERVED`.

## Observations

| Item | Before kill | After relaunch (new PID) |
|---|---|---|
| Plan | DriverDefault(validated=true, assignedTripId=…d013) | identical |
| Destination | `DriverTrip(…d013)` | identical |
| Canonical reads | Driver 1, Trip 1 | Driver 1, Trip 1 |
| UI state | `Accepted` | `Accepted` |
| Trip identity | …d013 / DRIVER_ACCEPTED / v12 | same |
| Reservation / round / assignment | reservation-fixture-d-w13 / 2 / driver-fixture-d-w13 | same |
| Verification | Unverified | Unverified |
| Start / Complete | disabled | disabled |
| Accept/Start/Complete replay | NOT_INSTRUMENTED / 0 / 0 | NOT_INSTRUMENTED / 0 / 0 |
| GoOnline / GoOffline | 0 / 0 | 0 / 0 |
| Tracking / FGS | Stopped / absent | Stopped / absent |

## Controls

- `DRIVER_SUPERSEDED`: a trip assigned to `replacement-driver` with no current
  Driver assignment recovers to DriverHome, renders `Superseded`, and cannot
  Start.
- `DRIVER_MISSING_MARKER`: no `currentTripId` → plan assignment `none`; the old probe nevertheless rendered an actionable stale Accepted screen. That historical negative control is invalid.
- `DRIVER_UNKNOWN_READ`: canonical Driver/Trip read failure → UI `Error`,
  no verification, Start disabled.

## Limitation

Fixture authority, not an authenticated backend run. Accept replay is not
measurable in this historical run because its probe had no Accept adapter; it is reported
`NOT_INSTRUMENTED`, never as zero.
