# TOI pilot API E2E

`toi_pilot_e2e.py` drives the Rider/Driver pilot flow through the public
Gateway using only HTTP. It does not start or stop containers, touch devices,
or modify application/backend source.

It covers:

- Rider login -> session -> refresh -> logout -> revoked-session check -> re-login
- Driver admin approval -> login -> session -> state
- Driver go-online and location heartbeat
- Valid promo quote and invalid-promo rejection
- Create ride with `quoteId`, then matching offer -> accept -> arrive
- Rider pickup PIN -> Driver verify -> payment ready -> start
- Chat send/replay/read/read-receipt/unread
- Complete -> receipt -> earnings summary/daily -> membership
- Wrong-rider trip read -> 404
- Terminal chat -> 409 `CHAT_CLOSED`
- A second quote/create/cancel path
- Cleanup of the script's active trips and restoration of Driver `OFFLINE`

Each step prints `PASS`/`FAIL`, the HTTP status, and safe IDs only. Tokens,
passwords, the admin key and the pickup PIN are never printed. The exit code is
non-zero if any step or cleanup fails.

## Requirements

- Python 3.9+ (standard library only).
- A reachable Gateway base URL with `/auth`, `/quotes`, `/rides`,
  `/membership/me`, `/driver/**`, `/driver/earnings/**` and `/driver-offers/current`
  routed as in the pilot deployment.
- Production Identity enabled (login/session/refresh/logout and admin approval).
- An approved Driver account seeded in the Driver service with the same subject
  as the Driver token.
- A current Driver JWT carrying the Driver session claims (see below).
- `TOI20` (or your configured promo) active for the service tier and fare used.

The script makes the Driver `AVAILABLE` with a fresh location before quoting.
This ordering is intentional: Matching is time-bounded and a ride created while
no Driver is matchable can reach `MATCH_FAILED`.

## Environment

Required:

| Variable | Meaning |
| --- | --- |
| `E2E_BASE_URL` | Gateway origin, for example `http://127.0.0.1:8090` or the tunnel URL. No path/query. |
| `E2E_RIDER_IDENTIFIER` | Rider email or E.164 phone. |
| `E2E_RIDER_PASSWORD` | Rider password. |
| `E2E_DRIVER_IDENTIFIER` | Driver email or E.164 phone (must exist in Identity). |
| `E2E_DRIVER_PASSWORD` | Driver password. |
| `E2E_ADMIN_KEY` | Identity admin key (`X-Identity-Admin-Key`) used to approve the Driver and optionally create the wrong-rider account. |

Driver token:

| Variable | Meaning |
| --- | --- |
| `E2E_DRIVER_TOKEN` | Current Driver JWT with `sub`, role `Driver`, `driver_session_epoch` and `driver_session_id`. The values must match `GET /driver/state`. Required for the ride-command portion. |
| `E2E_DRIVER_SESSION_EPOCH` | Optional override for request bodies only. The token claims are still required. |
| `E2E_DRIVER_SESSION_ID` | Optional override for request bodies only. The token claims are still required. |
| `E2E_DRIVER_SEQUENCE_NO` | Optional starting sequence number for go-online/location/go-offline. Defaults to a monotonic nanosecond value. |

Password login tokens from Identity do **not** contain
`driver_session_epoch` / `driver_session_id`, while Driver accept/arrive/start/
complete require those claims. If `E2E_DRIVER_TOKEN` is omitted, the script
still verifies Driver login/session, then fails at `driver.ride-token` before
creating a ride, with a message to supply a re-minted Driver token. This is a
backend contract, not a script limitation.

Optional:

| Variable | Meaning |
| --- | --- |
| `E2E_RIDER_TOKEN` | Use this Rider JWT for the ride flow instead of the re-login access token. It must belong to the same Rider account. |
| `E2E_WRONG_RIDER_TOKEN` | Authenticated non-owner Rider JWT for the 404 check. |
| `E2E_WRONG_RIDER_IDENTIFIER` / `E2E_WRONG_RIDER_PASSWORD` | Existing non-owner Rider account instead of creating a throwaway one. |
| `E2E_PROMO_CODE` | Valid promo code. Default `TOI20`. |
| `E2E_INVALID_PROMO` | Invalid code for the negative quote. Default `NO_SUCH_PROMO`. |
| `E2E_PICKUP_LAT` / `E2E_PICKUP_LON` | Pickup coordinates. Defaults `21.0287` / `105.8524` (Hoan Kiem). |
| `E2E_DROPOFF_LAT` / `E2E_DROPOFF_LON` | Dropoff coordinates. Defaults `21.0313` / `105.8128` (Lotte Center). |
| `E2E_SERVICE_TIER` | `MOTORBIKE`, `CAR` (default) or `LARGE_CAR`. |
| `E2E_PAYMENT_METHOD` | `CASH` (default), `CARD` or `WALLET`. |
| `E2E_HTTP_TIMEOUT_SECONDS` | Per-request timeout. Default 20. |
| `E2E_OFFER_TIMEOUT_SECONDS` | Offer wait. Default 90. |
| `E2E_PAYMENT_TIMEOUT_SECONDS` | `READY_TO_START` wait. Default 90. |
| `E2E_STATE_TIMEOUT_SECONDS` | Trip-state wait. Default 30. |
| `E2E_CLEANUP_TIMEOUT_SECONDS` | Active-trip/Driver release wait. Default 30. |
| `E2E_DRIVER_SETTLE_SECONDS` | Wait after Driver location before the first quote. Default 3. Increase if Matching is slow. |
| `E2E_POLL_SECONDS` | Poll interval. Default 1. |

If neither an existing wrong-rider account nor a wrong-rider token is supplied,
the script creates a random throwaway Rider through Identity admin (or public
registration as fallback). That account remains in Identity; there is no delete
endpoint in this slice.

## Run

PowerShell:

```powershell
$env:E2E_BASE_URL = 'http://127.0.0.1:8090'
$env:E2E_RIDER_IDENTIFIER = 'rider@example.com'
$env:E2E_RIDER_PASSWORD = '<from your secret store>'
$env:E2E_DRIVER_IDENTIFIER = 'driver@example.com'
$env:E2E_DRIVER_PASSWORD = '<from your secret store>'
$env:E2E_ADMIN_KEY = '<from your secret store>'
$env:E2E_DRIVER_TOKEN = '<current Driver JWT with session claims>'

python scripts/e2e/toi_pilot_e2e.py
```

Do not commit real credentials. Prefer setting the variables in the current
shell or your CI secret store, not in a repository file.

## Re-run and cleanup

The script is re-run safe:

- At start it cancels the Rider's active pre-start trip, or completes its own
  `IN_PROGRESS` trip with the Driver token.
- On failure it makes a best-effort attempt to cancel/complete the current trip.
- At the end it waits for the Driver assignment to release, sends `go-offline`,
  verifies `OFFLINE`, and logs out both sessions.
- A stale Driver reservation is bounded by `E2E_CLEANUP_TIMEOUT_SECONDS`; if it
  cannot be released, the script exits non-zero with a manual-action hint.

## Syntax check only

```powershell
python -m py_compile scripts/e2e/toi_pilot_e2e.py
```

This repository change was syntax-checked only; the script was not run against
a live stack in this task.
