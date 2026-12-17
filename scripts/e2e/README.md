# API end-to-end test

`toi_pilot_e2e.py` runs the full Rider/Driver flow against a running stack
through the public Gateway, using HTTP only (Python 3.9+, standard library). It
does not start containers or touch devices.

Covered steps:

- Rider login → session → refresh → logout → revoked-session check → re-login
- Driver admin approval → login → session → state; go-online and location
- Valid promo quote and invalid-promo rejection
- Create ride with `quoteId` → offer → accept → arrive
- Rider pickup PIN → Driver verify → payment ready → start
- Chat send/replay/read/read receipt/unread
- Complete → receipt → earnings summary/daily → membership
- Non-owner trip read → 404; chat after completion → 409 `CHAT_CLOSED`
- A second quote → create → cancel path
- Cleanup: cancel/complete leftover trips, Driver back to `OFFLINE`, logout

Each step prints `PASS`/`FAIL`, the HTTP status and safe ids. Tokens,
passwords, the admin key and the PIN are never printed. The exit code is
non-zero if any step or the cleanup fails.

## Prerequisites

- Stack running with Identity production mode (see
  [docs/operations.md](../../docs/operations.md#3-local-integration-stack)).
- Driver account seeded in `driver_db` with the same subject as its token
  (`scripts/demo/seed-demo.ps1 -DriverId '<email>'`).
- `TOI20` (or the promo you pass) enabled.

The script puts the Driver online with a fresh location before quoting, so
matching finds it.

## Environment

| Variable | Required | Meaning |
| --- | --- | --- |
| `E2E_BASE_URL` | yes | Gateway origin, e.g. `http://127.0.0.1:8090` |
| `E2E_RIDER_IDENTIFIER`, `E2E_RIDER_PASSWORD` | yes | Rider account |
| `E2E_DRIVER_IDENTIFIER`, `E2E_DRIVER_PASSWORD` | yes | Driver account |
| `E2E_ADMIN_KEY` | yes | `X-Identity-Admin-Key`, used to approve the Driver and create a throwaway non-owner Rider |
| `E2E_DRIVER_TOKEN` | for ride commands | Driver JWT carrying `driver_session_epoch` and `driver_session_id` claims that match `GET /driver/state` (mint with `scripts/local-integration/mint-token.py --role Driver --subject <email> --driver-session-epoch <n> --driver-session-id <id>`). Without it the script stops at the `driver.ride-token` step |
| `E2E_DRIVER_SESSION_EPOCH`, `E2E_DRIVER_SESSION_ID`, `E2E_DRIVER_SEQUENCE_NO` | no | Overrides for request bodies / location sequence |
| `E2E_RIDER_TOKEN`, `E2E_WRONG_RIDER_TOKEN`, `E2E_WRONG_RIDER_IDENTIFIER`, `E2E_WRONG_RIDER_PASSWORD` | no | Use existing tokens or a non-owner account instead of creating one |
| `E2E_PROMO_CODE`, `E2E_INVALID_PROMO` | no | Default `TOI20` / `NO_SUCH_PROMO` |
| `E2E_PICKUP_LAT/LON`, `E2E_DROPOFF_LAT/LON` | no | Default Hoàn Kiếm (21.0287, 105.8524) → Lotte Center (21.0313, 105.8128) |
| `E2E_SERVICE_TIER`, `E2E_PAYMENT_METHOD` | no | Default `CAR` / `CASH` |
| `E2E_HTTP_TIMEOUT_SECONDS`, `E2E_OFFER_TIMEOUT_SECONDS`, `E2E_PAYMENT_TIMEOUT_SECONDS`, `E2E_STATE_TIMEOUT_SECONDS`, `E2E_CLEANUP_TIMEOUT_SECONDS`, `E2E_DRIVER_SETTLE_SECONDS`, `E2E_POLL_SECONDS` | no | Timeouts (defaults 20 / 90 / 90 / 30 / 30 / 3 / 1 s) |

A throwaway non-owner Rider created by the script stays in Identity (there is
no delete endpoint).

## Run

```powershell
$env:E2E_BASE_URL = 'http://127.0.0.1:8090'
$env:E2E_RIDER_IDENTIFIER = 'rider-demo@toi.local'
$env:E2E_RIDER_PASSWORD = '<rider password>'
$env:E2E_DRIVER_IDENTIFIER = 'driver-demo@toi.local'
$env:E2E_DRIVER_PASSWORD = '<driver password>'
$env:E2E_ADMIN_KEY = '<IDENTITY_ADMIN_KEY>'
$env:E2E_DRIVER_TOKEN = '<Driver JWT with session claims>'
python scripts/e2e/toi_pilot_e2e.py
```

Syntax check only: `python -m py_compile scripts/e2e/toi_pilot_e2e.py`.

The script is safe to re-run: it first cancels the Rider's pre-start trip or
completes its own `IN_PROGRESS` trip, and on failure makes a best-effort cleanup.
Keep credentials in the shell or a CI secret store, never in a committed file.
