# TỚI v2 backend mode (debug demo)

The v2 UI can run against the real Trip/Driver services. Without tokens it keeps
the original local demo. Tokens are injected through debug Intent extras and are
never persisted or logged.

## What is live

Rider: CreateRide, active-trip polling, cancel, pickup-challenge PIN.
Driver: current offer, accept, PIN verify, start, complete, go online/offline.
Both: status mapping and the shared route (Valhalla, with a bundled fallback).

Still local by design: service tier, payment method, promo, fare/tip/income
amounts, driver profile/car/plate, history list, rating, promotions.

## Prerequisite stack

Use the audit runbook:

```bash
docker compose -p ride-hailing-mobile-integration \
  -f compose.yaml -f compose.integration.yaml \
  up -d postgres redis rabbitmq identity trip payment driver matching gateway
```

Seed a driver row (once per fresh volume):

```sql
INSERT INTO drivers (driver_id,status,version,created_at,updated_at,session_epoch)
VALUES ('driver-a','OFFLINE',0,now(),now(),0)
ON CONFLICT (driver_id) DO NOTHING;
```

For a one-driver demo set the offer TTL to 300 s on Trip and Driver
(`DriverOffer__TtlSeconds=300`).

## Mint tokens (host only)

`scripts/local-integration/mint-token.py` needs the local `.env`
`INTEGRATION_AUTH_SIGNING_KEY`.

1. Mint a Rider token: `--role Rider --subject rider-demo --minutes 60`.
2. Mint a bootstrap Driver token: `--role Driver --subject driver-a
   --driver-session-epoch 0 --driver-session-id bootstrap`.
3. `POST /driver/session-recoveries` with that token and
   `{requestId, expectedEpoch: 0, expectedVersion: 0}`.
4. Mint the real Driver token with the returned `epoch`/`sessionId`.
5. `POST /driver/go-online` with the returned session id/epoch and a location
   near Hồ Hoàn Kiếm (21.0245, 105.8490).
6. Launch the app with the extras below.

Do not commit tokens or `.env`.

## Launch

```bash
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
adb shell am force-stop dev.ridehailing.mobile
adb shell am start -n dev.ridehailing.mobile/.demo.ToiDemoActivity \
  --es gateway http://10.0.2.2:8080 \
  --es riderToken "<rider-jwt>" \
  --es driverToken "<driver-jwt>" \
  --es driverId "driver-a" \
  --es driverSessionEpoch "1" \
  --es driverSessionId "<session-id>"
```

Open Rider: book with any service/payment (sent pickup/dropoff are the fixed
Hồ Hoàn Kiếm → Lotte Center coordinates). The Matching screen polls the backend.
After the driver accepts, the rider sees the real pickup PIN.

Open Driver (Account → role switch or launch driver screens): the offer screen
loads `driver-offers/current`; accept, enter the rider PIN, start, complete.

## Evidence boundary

The backend API path was proven e2e: create → reserve → accept → PIN verify →
start → complete. The v2 UI backend mode is compile/unit-test verified; it has
not yet been exercised on a physical device/emulator in this environment.

## One-command Windows bootstrap (two physical devices)

`scripts/demo/toi-backend-bootstrap.ps1` wraps the steps above for the two demo
devices. It does not change app, backend, Gradle or compose source, and it never
commits or prints tokens.

Prerequisites:

- both devices visible as `device` in `adb devices` (not `unauthorized`);
- WSL distro `CodexDocker` with Docker running;
- an untracked `.env` with the integration auth values and DB passwords;
- ADB platform-tools on `PATH` (or pass `-AdbPath`) and Python 3 on `PATH`.

From PowerShell at the repo root:

```powershell
pwsh -NoProfile -File scripts/demo/toi-backend-bootstrap.ps1
```

Defaults: `fa9ccb21` is Rider (`screen home`), `R83Y203JYNV` is Driver
(`screen driver`); gateway `http://127.0.0.1:8090/`, identity
`http://127.0.0.1:8081/`; Rider and Driver tokens 7 days for the local demo
(override `-TokenMinutes`); Driver row `driver-demo`.

Common options:

```powershell
# launch only one role, or choose devices explicitly
... -Role Rider -RiderSerial <serial>
... -Role Driver -DriverSerial <serial> -SkipBuild

# dry run: check devices/WSL/.env/health, print the plan, change nothing
... -WhatIf

# destructive: remove ONLY the integration project's containers and volumes
... -Reset
```

What it does:

- starts/reconciles `docker compose -p ride-hailing-mobile-integration -f
  compose.yaml -f compose.integration.yaml` for postgres, redis, rabbitmq,
  trip, payment, driver, matching and gateway;
- applies `DriverOffer__TtlSeconds=300` to Trip and Driver through a temporary
  Compose overlay outside the repo (no committed compose change) and verifies
  the value in the running containers. Containers may be recreated; volumes are
  preserved unless `-Reset` is passed;
- seeds `driver-demo` with `ON CONFLICT DO NOTHING`, recovers the Driver session
  when the epoch is zero, mints a Driver token with the server-issued
  epoch/session and calls `/driver/go-online` near Hồ Hoàn Kiếm;
- best-effort `adb reverse tcp:8090` and `tcp:8081` on both devices (only for
  USB/loopback mode; a Cloudflare Tunnel or LAN URL needs no reverse);
- builds one debug APK with the loopback gateway/identity URLs, installs it on
  both devices and launches `ToiDemoActivity` with `--es screen home` (Rider)
  and `--es screen driver` (Driver), plus the token extras above;
- keeps JWTs in process memory and a temporary service-token file outside the
  repo, and redacts them from command output.

`mint-token.py` allows up to 7 days for local demos; production must use
short-lived credentials and a real refresh flow. Re-run the script when tokens
expire. `-SkipBuild` reuses
`android/app/build/outputs/apk/debug/app-debug.apk`. If the script reports
`RESERVED`/`ON_TRIP`, finish the active trip or use `-Reset` (integration
volumes only).

For the deeper queue-consumer and negative-auth check, keep using
`INTEGRATION_STRICT_ACCEPTANCE=1 bash scripts/local-integration/verify-runtime.sh`
after the bootstrap.

The injected demo tokens bypass the Identity demo service, so this bootstrap
does not start `identity`; `identityBaseUrl` is still baked into the APK for the
normal Development login path.

## Routing through the authenticated Gateway

`ToiRoutingClient` now targets the Gateway proxy by default instead of the
Valhalla port. The default base URL is:

```text
http://10.0.2.2:8080/routing
```

so the demo calls `/routing/route`, `/routing/sources_to_targets` and
`/routing/trace_route`. Successful 2xx bodies are parsed exactly as before.
Gateway `503`/`504` envelopes and missing-token failures become
`Result.failure`, so screens keep their bundled polyline (the existing fallback).
Timeouts are 9 s. Routing requests need a Rider or Driver bearer token
(`Authorization: Bearer ...`); the token is never logged.

The Gateway must have an upstream Valhalla address configured:

```yaml
Routing:
  ValhallaBaseUrl: http://valhalla:8002
```

or the equivalent environment variable, `Routing__ValhallaBaseUrl`. A missing
value makes the Gateway return `503 ROUTING_NOT_CONFIGURED`, which the app maps
to the fallback.

### Emulator

Keep the default base URL. The Gateway is reachable at host loopback `10.0.2.2`
from the emulator; no `adb reverse` is needed.

### Physical device

Reverse the Gateway port, then point the client at loopback (for example with
`ToiRoutingClient(baseUrl = ToiRoutingClient.LOOPBACK_BASE_URL, ...)`):

```bash
adb reverse tcp:8080 tcp:8080
```

```text
http://127.0.0.1:8080/routing
```

### Explicit local Valhalla mode

Direct Valhalla is no longer an implicit fallback. To use it on a local-only
stack, construct the client with `mode = ToiRoutingMode.LocalValhalla` and a
Valhalla base URL such as `ToiRoutingClient.DEFAULT_VALHALLA_BASE_URL`
(`http://10.0.2.2:8002`). This mode sends no `Authorization` header, even when a
token is configured.

### Current wiring limit

`ToiDemoState`/`ToiDemoActivity` still construct the default `ToiRoutingClient`
without a token, because those files are outside this change. Until the demo
session's Rider/Driver token is passed to the client, Gateway mode fails closed
with `ROUTING_TOKEN_REQUIRED` and the map uses the bundled polyline. The client
accepts either a constructor `bearerToken` or a per-call `token`, so the wiring
is a small follow-up in `ToiDemoState`.
