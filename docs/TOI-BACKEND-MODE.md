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
