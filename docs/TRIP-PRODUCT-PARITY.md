# Trip product parity (backend)

Status: implemented 2026-11-27. Backend/API only; Android is not changed.
This annex records the additive commercial, arrival, rating, receipt, history
and driver-earnings surface owned by the Trip service.

## 1. Commercial contract on CreateRide

`POST /rides` keeps its existing shape and accepts three optional additions:

```json
{
  "pickup":  { "latitude": 10.772, "longitude": 106.698 },
  "dropoff": { "latitude": 10.818, "longitude": 106.652 },
  "serviceTier": "CAR",
  "paymentMethod": "CARD",
  "quoteId": "0f1e2d3c-4b5a-6978-8a9b-0c1d2e3f4a5b"
}
```

- `serviceTier`: `MOTORBIKE` (default) | `CAR` | `LARGE_CAR`.
- `paymentMethod`: `CASH` (default) | `CARD` | `WALLET`.
- Omitted fields preserve the old client contract exactly: MOTORBIKE, CASH,
  price version `p0-v1`, and the same idempotency fingerprint.
- Both values are persisted on `trips.service_tier` / `trips.payment_method`
  and exposed in every Trip snapshot.
- Unknown values return `400 VALIDATION_FAILED`.

Tier pricing is deterministic on the shared P0 formula:

| Tier | Amount | Price version |
| --- | --- | --- |
| MOTORBIKE | `15 000 + km * 12 000` | `p0-v1` |
| CAR | 1.5 x raw P0 formula | `p0-v1-car` |
| LARGE_CAR | 2.0 x raw P0 formula | `p0-v1-large-car` |

The multiplier is applied before the single final rounding to the nearest
1 000 VND minor units. For the fixture route (10.772,106.698 ->
10.818,106.652) that is 101 000 / 152 000 / 202 000. No surge, promo,
commission or routing provider is introduced.

### Quote redemption

`POST /quotes` keeps the same response shape and remains advisory. It now
accepts optional `serviceTier` / `paymentMethod` so a tier quote previews the
same amount. When a Trip database is configured, the quote is also written to
`trip_quotes`; without a database the endpoint still returns a preview.

When `POST /rides` receives `quoteId`:

1. the quote must exist for the authenticated Rider;
2. it must not be expired (5-minute TTL);
3. pickup, dropoff, tier and payment method must match the request;
4. the quoted fare/version must still match current policy.

Failures return `400 QUOTE_EXPIRED` or `400 QUOTE_INVALID` before any write.
A matching quote does not become the price authority: CreateRide re-freezes the
server fare. Idempotent replay is resolved from the committed claim before
quote expiry is checked, so a retried successful create still replays.
`trip_quotes` rows are append-only in this slice; no periodic purge job is
scheduled yet (they are inert after expiry and only consulted by quoteId).

## 2. Canonical arrival

New canonical state: `DRIVER_ARRIVED` (C# `TripState.DriverArrived`). Existing
state names and persisted rows are unchanged.

`POST /driver/rides/{tripId}/arrived` requires the Driver policy, a valid
Driver session, the current `(tripId, reservationId, matchingRound)` and the
expected Trip version. It uses the same durable `trip_driver_operations`
idempotency convention as start/complete (`Kind = "Arrived"`).

Domain order:

- usual: `DRIVER_ACCEPTED -> DRIVER_ARRIVED -> READY_TO_START -> IN_PROGRESS`
- a late arrival after payment is also accepted:
  `READY_TO_START -> DRIVER_ARRIVED -> IN_PROGRESS`
- the old payment path `DRIVER_ACCEPTED -> READY_TO_START` still works.

`StartTrip` requires payment authorization and accepts `READY_TO_START` or a
payment-authorized `DRIVER_ARRIVED`. The PIN challenge gate is unchanged.
`arrivedAt` is persisted and exposed in snapshots; it is cleared when a release
opens a new matching round.

## 3. Rating

`POST /rides/{tripId}/rating` (Rider policy), body
`{ "stars": 1..5, "tipMinor": 0..10000000 }`.

- Owned Trip only; foreign Trip is `404`.
- Only `COMPLETED` Trips: otherwise `409 RATING_NOT_ALLOWED`.
- One rating per Trip (`trip_ratings` PK = `TripId`).
- Identical retry returns `200`; a different rating returns
  `409 RATING_CONFLICT`.
- `tipMinor` is recorded on the rating/receipt projection; it is **not** sent
  to Payment or added to the captured amount by this slice.

`GET /driver/ratings/summary` (Driver policy) returns the authenticated
Driver's count, average, tip total and 1..5 distribution from `trip_ratings`
only.

## 4. Receipt

`GET /rides/{tripId}/receipt` (Rider policy, owned Trip). Only terminal Trips
(`COMPLETED`, `CANCELLED`, `MATCH_FAILED`); active Trips return
`409 RECEIPT_NOT_AVAILABLE`.

Response contains: terminal state, service tier, payment method, pickup,
dropoff, Haversine distance, fare amount/currency, tip, `discountMinor = 0`,
total, charged amount (0 for non-completed), payment
authorized/status (`CAPTURED` only when Trip's own Saga has capture evidence,
otherwise `AUTHORIZED` / `NOT_AUTHORIZED` / `NOT_CHARGED`), driver id,
requested/arrived/completed timestamps and the Rider rating if present.

No payment operation key, reservation id, idempotency key or other internal
authority value is returned.

## 5. History

`GET /rides?limit=20&cursor=...` (Rider policy).

- Includes active and terminal Trips for the authenticated Rider only.
- Stable keyset order: `created_at DESC, trip_id DESC`.
- `limit` defaults to 20, max 100.
- `nextCursor` is opaque base64url; invalid cursors return `400`.
- Foreign Trips never appear.

## 6. Driver earnings

`GET /driver/earnings/summary?days=30` and
`GET /driver/earnings/daily?days=30` (Driver policy). `days` is 1..365.

Source is exclusively Trip-owned state:

- `trips` rows that are `COMPLETED` and assigned to the authenticated Driver;
- fare from the frozen `FareSnapshot`;
- tip from `trip_ratings`;
- captured count from Trip's own `trip_sagas.CaptureResolved` evidence.

No Driver, Payment or Gateway database is read. No commission is invented.
Cash/authorization/capture settlement remains Payment truth; these endpoints
are the Trip-side projection. See `docs/TRIP-EARNINGS.md`.

## Migrations

Additive migrations:

- `20261126190604_AddCommercialContract` (`service_tier`, `payment_method`,
  `trip_quotes`);
- `20261126190904_AddArrivalAndCompletion` (`arrived_at`, `completed_at`);
- `20261126191041_AddTripRating` (`trip_ratings`).

## Tests

- `Trip.Tests/Domain/ProductParityDomainTests.cs` — tier pricing, defaults,
  arrival guards, payment ordering, rehydration, fingerprint.
- `Trip.Tests/Integration/ProductParityApiTests.cs` — create/replay, quote
  redemption/mismatch/expiry, rating, receipt, history, earnings.
- `Trip.Tests/Integration/DriverRuntimeHttpTests.cs` — arrival endpoint
  session/assignment/idempotency.
- `Trip.Tests/Integration/CreateRideMigrationTests.cs` — applied migrations and
  schema objects.
