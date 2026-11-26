# Trip fare quote (`POST /quotes`)

Status: implemented in the Trip service (2026-11-27). Backend-only slice;
Android is **not wired** to this endpoint yet and CreateRide behavior is
unchanged.

## Purpose

`POST /quotes` gives the Rider app a short-lived, read-only fare preview before
`POST /rides`. It uses the same deterministic P0 fare policy and price
version (`p0-v1`, `VND`) as CreateRide, so the amount does not depend on
traffic, surge, tier, payment method, promo or a routing provider.

A quote is **not authority**:

- no Trip row is created. When a Trip database is configured the quote is
  recorded in `trip_quotes` only for optional redemption; on a Trip host with
  no database provider the endpoint still returns a preview and the quote
  simply cannot be redeemed;
- `quoteId` is optional input to CreateRide. When supplied, it must belong to
  the Rider, be unexpired and match the pickup/dropoff, tier and payment
  method; otherwise CreateRide rejects it with `QUOTE_EXPIRED` or
  `QUOTE_INVALID`;
- `expiresAt` is server-enforced for redemption (5-minute TTL) but is not a
  reservation or price lock;
- `POST /rides` remains the authoritative operation: after a matching quote it
  re-prices using `P0FarePolicy` and freezes a fresh `FareSnapshot` in the
  Trip.

Repeated quote calls are safe and may return a new `quoteId`; only CreateRide
is idempotent. Optional `serviceTier` (`MOTORBIKE|CAR|LARGE_CAR`) and
`paymentMethod` (`CASH|CARD|WALLET`) preview the tier price without changing
the quote response shape. See `docs/TRIP-PRODUCT-PARITY.md`.

## Endpoint

```http
POST /quotes
Authorization: Bearer <Rider token>
Content-Type: application/json
```

Request (same pickup/dropoff shape as `POST /rides`):

```json
{
  "pickup":  { "latitude": 10.772, "longitude": 106.698 },
  "dropoff": { "latitude": 10.818, "longitude": 106.652 }
}
```

Success: `200 OK`

```json
{
  "quoteId": "0f1e2d3c-4b5a-6978-8a9b-0c1d2e3f4a5b",
  "fare": {
    "amountMinor": 101000,
    "currency": "VND",
    "priceVersion": "p0-v1",
    "frozenAt": "2026-11-27T08:00:00Z"
  },
  "distanceKm": 7.16994,
  "etaMinutes": 18,
  "expiresAt": "2026-11-27T08:05:00Z",
  "quoteVersion": "quote-v1"
}
```

`quoteVersion` versions the quote envelope. `fare.priceVersion` versions the
pricing policy (the same value CreateRide freezes). Quote TTL is fixed at
5 minutes; `expiresAt` is always `frozenAt + 5 min`.

## Computation

- Distance: Haversine straight-line km, Earth radius 6 371 000 m (shared with
  `P0FarePolicy`; no geocoding/routing/ETA provider).
- Fare: `15 000 + distanceKm * 12 000`, rounded to the nearest 1 000 minor
  units (away from zero). Identical to CreateRide for the same points.
- ETA: deterministic P0 estimate, `ceil(distanceKm / 25 km/h)`, minimum
  1 minute. It is not a routing promise.

## Validation and errors

Missing `pickup`/`dropoff`, a missing latitude/longitude field, non-finite
values and out-of-range WGS-84 coordinates are rejected before any pricing.
Errors use the established envelope:

```json
{
  "code": "VALIDATION_FAILED",
  "message": "Latitude must be finite and within [-90, 90]. (Parameter 'latitude')",
  "retryDirective": "DO_NOT_RETRY",
  "resourceId": null,
  "correlationId": "..."
}
```

Missing or invalid authentication returns `401 UNAUTHENTICATED`; a
non-Rider role returns `403 FORBIDDEN` (both with `REAUTH_OR_USER_ACTION`).

## Tests

Pure unit proofs live in
`backend/tests/Trip.Tests/Domain/RideQuotePolicyTests.cs`; HTTP contract tests
live in `backend/tests/Trip.Tests/Integration/RideQuoteApiTests.cs` and use the
test-auth WAF host with no PostgreSQL/Testcontainers.

```bash
dotnet test backend/tests/Trip.Tests/Trip.Tests.csproj -c Release --nologo
```

## Related

- Tier/payment preview and optional `quoteId` redemption are documented in
  `docs/TRIP-PRODUCT-PARITY.md`, together with the additive
  `AddCommercialContract` migration (`trip_quotes`).

## Not in scope

- Android/UI wiring (follow-up; no client changes in this slice).
- Promo, surge or routing-backed ETA.
- Treating a quote as a reservation or price lock.
