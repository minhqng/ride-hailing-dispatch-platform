# Driver demo bot

`driver_bot.py` acts as a real Driver through the public API so a demo can run
with a single phone (the Rider). It never creates or fakes a trip: it logs in,
recovers a Driver session, goes online, accepts the live offer, verifies the
Rider's PIN, starts, posts locations along the route, completes, prints the
receipt and goes back OFFLINE.

Python 3.9+ standard library only. Secrets come from the environment; tokens,
the session id and the PIN are redacted in output.

## Prerequisites

- Gateway reachable at `DEMO_BASE_URL` (e.g. `http://127.0.0.1:8090`).
- Approved Driver accounts with matching `driver_db` rows (`driver_id` = account
  subject, see `scripts/demo/seed-demo.ps1`).
- The Rider account is the same one used on the phone; the bot reads the PIN
  through the Rider API.
- Neither Driver is `ON_TRIP` at start (an existing `RESERVED` offer is accepted).
- Rescue mode needs Ride Rescue enabled on Trip and Matching, which
  `compose.integration.yaml` does. A trip allows one rescue.

## Environment

| Variable | Required | Default | Purpose |
| --- | --- | --- | --- |
| `DEMO_BASE_URL` | yes | – | Gateway origin, no path |
| `DEMO_DRIVER_IDENTIFIER`, `DEMO_DRIVER_PASSWORD` | yes | – | Primary Driver |
| `DEMO_RIDER_IDENTIFIER`, `DEMO_RIDER_PASSWORD` | yes | – | Rider used on the phone |
| `DEMO_REPLACEMENT_DRIVER_IDENTIFIER`, `DEMO_REPLACEMENT_DRIVER_PASSWORD` | rescue | – | Replacement Driver (must differ from the primary) |
| `DEMO_PICKUP_LAT`, `DEMO_PICKUP_LON` | no | `21.0287`, `105.8524` | Position when going online |
| `DEMO_PACE_SECONDS` | no | `3` | Seconds between location posts |
| `DEMO_OFFER_TIMEOUT_SECONDS` | no | `300` | Wait for an offer |
| `DEMO_STATE_TIMEOUT_SECONDS` | no | `90` | Wait for PIN / trip states |
| `DEMO_PAYMENT_TIMEOUT_SECONDS` | no | `90` | Wait for payment before start |
| `DEMO_OFFLINE_TIMEOUT_SECONDS` | no | `30` | Wait for release before OFFLINE |
| `DEMO_HTTP_TIMEOUT_SECONDS` | no | `20` | Per-request timeout |
| `DEMO_MAX_STEPS` | no | `40` | Route samples posted |
| `DEMO_ROUTE_COSTING` | no | `auto` | Valhalla costing |

## Normal run

```powershell
$env:DEMO_BASE_URL = 'http://127.0.0.1:8090'
$env:DEMO_DRIVER_IDENTIFIER = 'driver-demo@toi.local'
$env:DEMO_DRIVER_PASSWORD = '<driver password>'
$env:DEMO_RIDER_IDENTIFIER = 'rider-demo@toi.local'
$env:DEMO_RIDER_PASSWORD = '<rider password>'
python scripts/demo/driver_bot.py
```

Wait for `[offer] polling`, then book on the phone. The bot polls
`/driver-offers/current` every 2 s, accepts, arrives, reads and verifies the PIN,
starts, posts `/driver/location` every `DEMO_PACE_SECONDS` along the Valhalla
route (straight line if routing is unavailable), completes and goes OFFLINE.

## Rescue run

```powershell
$env:DEMO_REPLACEMENT_DRIVER_IDENTIFIER = '<second driver>'
$env:DEMO_REPLACEMENT_DRIVER_PASSWORD = '<second driver password>'
python scripts/demo/driver_bot.py --rescue
```

The primary accepts and arrives, then reports `unable-to-pickup` with the exact
`statusVersion`, `reservationId` and `matchingRound`. The replacement goes
online, accepts the new offer, verifies the new PIN and finishes the trip; both
Drivers end OFFLINE. A rejected rescue prints `RESCUE_CONFLICT` or
`RESCUE_LIMIT_REACHED` and stops without touching the trip.

## Dry run

```powershell
python scripts/demo/driver_bot.py --dry-run
python scripts/demo/driver_bot.py --rescue --dry-run
```

Validates the environment without network calls.

## Notes

- Each run rotates the Driver session, invalidating any other client signed in
  as that Driver. Do not run the bot and the Driver app (or two bots) on the same
  account at once.
- On failure the bot cleans up best-effort: completes an `IN_PROGRESS` trip,
  cancels a pre-start trip as the Rider and restores OFFLINE.
