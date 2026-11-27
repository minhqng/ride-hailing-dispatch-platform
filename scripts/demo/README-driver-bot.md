# Remote Driver demo bot

`driver_bot.py` is a real API Driver that reacts to a Rider-created trip. It
never creates or fakes a trip. It logs in, recovers a server-issued Driver
session, goes online, accepts the live offer, verifies the Rider PIN, starts,
streams location updates along the real route, completes the ride, prints the
receipt and restores OFFLINE.

Python 3.9+ standard library only. All secrets come from the environment;
tokens, the Driver session id and the PIN are redacted from output.

## Prerequisites

- A reachable Gateway in `DEMO_BASE_URL`.
- Approved Identity Driver accounts **and** matching Driver authority rows for
  every Driver subject (`driver-demo`, `driver-rescue`, ...).
- A Rider account that is the same account the tablet is using. The bot reads
  the PIN through the Rider API, so the tablet sees the same trip.
- No `ON_TRIP` assignment for either Driver at start. An existing `RESERVED`
  offer is accepted by the bot.
- The current Trip/Gateway backend build, including the
  `X-Driver-Session-Epoch` / `X-Driver-Session-Id` grant headers and the
  `POST /rides/{tripId}/unable-to-pickup` rescue endpoint. Older running images
  ignore those headers/profile endpoints and return `DRIVER_SESSION_INVALID` on
  the first offer; rebuild Gateway and Trip from this tree before the demo.
- Rescue additionally needs the backend replacement transport enabled: Trip
  `ReplacementTransport__Enabled=true` with
  `DriverReplacementEvidence__BaseUrl`/`BearerToken`, and Matching
  `Matching__ReplacementAuthority__Enabled=true` with
  `TripReplacementAuthority__BaseUrl`/`BearerToken`. Without the replacement
  worker the rescue report is accepted but the new matching round never opens,
  so the replacement receives no offer.
- Backend P0 policy: **one rescue cycle per trip**.

## Environment

| Variable | Required | Default | Purpose |
| --- | --- | --- | --- |
| `DEMO_BASE_URL` | yes | - | Gateway origin, no path |
| `DEMO_DRIVER_IDENTIFIER` | yes | - | Primary Driver account |
| `DEMO_DRIVER_PASSWORD` | yes | - | Primary Driver password |
| `DEMO_RIDER_IDENTIFIER` | yes | - | Rider account used by the tablet |
| `DEMO_RIDER_PASSWORD` | yes | - | Rider password |
| `DEMO_REPLACEMENT_DRIVER_IDENTIFIER` | rescue | - | Replacement Driver account |
| `DEMO_REPLACEMENT_DRIVER_PASSWORD` | rescue | - | Replacement password |
| `DEMO_PICKUP_LAT` / `DEMO_PICKUP_LON` | no | `21.0287` / `105.8524` | Online pickup |
| `DEMO_PACE_SECONDS` | no | `3` | Seconds between location posts |
| `DEMO_OFFER_TIMEOUT_SECONDS` | no | `300` | Wait for an offer |
| `DEMO_STATE_TIMEOUT_SECONDS` | no | `90` | Wait for PIN/trip states |
| `DEMO_PAYMENT_TIMEOUT_SECONDS` | no | `90` | Wait for payment/start |
| `DEMO_OFFLINE_TIMEOUT_SECONDS` | no | `30` | Wait for release before OFFLINE |
| `DEMO_HTTP_TIMEOUT_SECONDS` | no | `20` | Per-request timeout |
| `DEMO_MAX_STEPS` | no | `40` | Route samples posted to the map |
| `DEMO_ROUTE_COSTING` | no | `auto` | Valhalla costing |

The replacement identifier must differ from the primary. Both Drivers must be
distinct authority rows.

## Normal demo

Terminal 1, from the repository root:

```powershell
$env:DEMO_BASE_URL = "http://127.0.0.1:8090"
$env:DEMO_DRIVER_IDENTIFIER = "driver-demo"
$env:DEMO_DRIVER_PASSWORD = "<driver password>"
$env:DEMO_RIDER_IDENTIFIER = "rider-demo"
$env:DEMO_RIDER_PASSWORD = "<rider password>"

python scripts/demo/driver_bot.py
```

Wait for `[offer] polling`. Then book the ride on the tablet. The bot:

1. logs in the primary Driver and recovers a fresh session epoch/id;
2. goes online at the configured pickup and publishes a live location;
3. polls `/driver-offers/current` every 2 s, accepts, arrives;
4. logs in the Rider, reads the pickup PIN, verifies it as the Driver;
5. starts, posts `/driver/location` every `DEMO_PACE_SECONDS` along the route
   (or a straight-line fallback), and prints progress;
6. completes, prints the receipt fare/status and goes OFFLINE.

If payment authorizes before arrival, the bot preserves `READY_TO_START`
instead of sending an arrival that would regress the trip to a stuck
`DRIVER_ARRIVED`.

## Rescue demo

Both Driver rows must be seeded and both accounts approved. The primary is
online; the replacement is forced OFFLINE at start. The primary accepts and
arrives, then the bot reads the **exact** `statusVersion` / `reservationId` /
`matchingRound` and posts `unable-to-pickup`. The replacement is brought online
immediately, accepts the replacement offer, arrives, verifies the new Rider PIN,
starts, moves, completes, and both Drivers are restored OFFLINE.

```powershell
$env:DEMO_BASE_URL = "http://127.0.0.1:8090"
$env:DEMO_DRIVER_IDENTIFIER = "driver-demo"
$env:DEMO_DRIVER_PASSWORD = "<primary password>"
$env:DEMO_REPLACEMENT_DRIVER_IDENTIFIER = "driver-rescue"
$env:DEMO_REPLACEMENT_DRIVER_PASSWORD = "<replacement password>"
$env:DEMO_RIDER_IDENTIFIER = "rider-demo"
$env:DEMO_RIDER_PASSWORD = "<rider password>"

python scripts/demo/driver_bot.py --rescue
```

A rejected rescue prints the exact `RESCUE_CONFLICT` or
`RESCUE_LIMIT_REACHED` code and stops. The replacement is not started and the
bot does not fake a rescue or mutate the trip in that path. A trip allows only
one rescue; a second `--rescue` for the same trip is rejected by the backend.

## Dry run and syntax

```powershell
python scripts/demo/driver_bot.py --dry-run
python scripts/demo/driver_bot.py --rescue --dry-run
python -m py_compile scripts/demo/driver_bot.py
```

Dry run validates required env, numeric bounds and the rescue identifier rule;
it makes no network calls.

## Operational notes

- Each run performs a Driver session recovery, which advances the server-owned
  epoch and invalidates any older Driver token/session for that account. Do not
  run two bots concurrently for the same Driver.
- The bot never prints tokens, passwords, the Driver session id or the PIN in
  full. It prints the PIN as `******`.
- On failure the bot makes a best-effort cleanup: completes an `IN_PROGRESS`
  trip, cancels a pre-start trip as the Rider, and restores OFFLINE. On a
  rejected rescue it deliberately skips trip mutation and only reports.
- A rescue failure after the primary accepted but before any rescue report uses
  the normal single-driver cleanup path.
