# D-W13-06 Driver READY_TO_START process-death and PIN proof

Receipt: `w13/harness/process-kill-summary-DRIVER_READY_TO_START-20261125-102252.md`.

## Scenario

READY_TO_START trip, current RESERVED assignment, round 2. Launch 1 seeds the
DEBUG-ONLY test seam `Verified` to represent a current server verification.
A synthetic PIN `482915` is typed into the production `PickupPinEntry`
component (field shows `6 of 6 digits entered`). Then a real force-stop and
relaunch without reseeding.

## Observations

| Item | Launch 1 | Launch 2 (new PID) |
|---|---|---|
| Verification | Verified (test seam only) | **Unverified** |
| Start enabled | true (client guard) | **false** |
| PIN entry | `6 of 6 digits entered` | **`0 of 6 digits entered`** |
| Trip/reservation/round | …d013 / reservation-fixture-d-w13 / 2 | same |
| Redirect | DriverTrip(…d013) | DriverTrip(…d013) |
| VerifyPickupPin / Start | none | none |
| Mutations | all 0 | all 0 |
| Tracking / FGS | Stopped / absent | Stopped / absent |

The harness asserts that the clear PIN is absent from `logcat -d`, from
`files/shared_prefs/databases` via `run-as`, and from the UI text and raw XML
artifacts. A leak fails the run.

## Meaning

- A local Verified result cannot survive process destruction.
- A clear PIN cannot survive process destruction.
- Start fails closed until the current canonical challenge is verified.
- No verification or Start command is replayed after relaunch.

## Limitation

The canonical verification port does not exist, so the authenticated
READY_TO_START + verified challenge flow remains blocked (A-W12-M03/M06).
`Verified` in launch 1 is explicitly a DEBUG-ONLY seam, not a server result.
