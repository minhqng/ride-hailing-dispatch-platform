> Historical record corrected during Phase 2 repair. See the superseding [correction ledger](../../phase2-review-repair/historical-evidence-corrections.md). Original bytes remain in the repair snapshot.

# D-W13-07 Driver IN_PROGRESS process-death proof

Receipt: `w13/harness/process-kill-summary-DRIVER_IN_PROGRESS-20261125-102322.md`.

This is a genuine Driver-role scenario, not the historical Rider IN_PROGRESS
receipt.

## Observations

| Item | Before kill | After relaunch (new PID) |
|---|---|---|
| Session role | DRIVER | DRIVER |
| Driver status | ON_TRIP | ON_TRIP |
| Plan | DriverDefault(validated=true, assignedTripId=…d013) | identical |
| Destination | DriverTrip(…d013) | DriverTrip(…d013) |
| Trip / reservation / round | …d013 / reservation-fixture-d-w13 / 2 | same |
| Trip state/version | IN_PROGRESS / 12 | same |
| UI | `InProgress` | `InProgress` |
| Complete allowed | true (current assignment) | true |
| Start allowed | false | false |
| Start/Complete replay | 0 / 0 | 0 / 0 |
| GoOnline/GoOffline replay | 0 / 0 | 0 / 0 |
| Tracking | Stopped (ViewModel default; no coordinator was supplied) | Stopped |
| OS FGS | absent (verified dumpsys) | absent |

The recovery truthfully reports that tracking is not running; it does not
claim that backend ON_TRIP implies an active foreground service.

## Controls

- Superseded/terminal fixture responses render `Superseded`, not a stale active
  trip (see `DRIVER_SUPERSEDED`).
- Unknown canonical read renders `Error` and disables commands
  (`DRIVER_UNKNOWN_READ`).
- Missing recovery marker is not treated as a recovered trip
  (`DRIVER_MISSING_MARKER`).

## Limitation

Fixture authority. Authenticated Driver IN_PROGRESS recovery and legal FGS
recovery remain blocked by the missing session/backend. System-LMK was not
induced.
