# Trip fare quote (`POST /quotes`)

Status: implemented in Trip, persisted as a `quote-v2` price lock, and redeemed
by CreateRide. The Rider Android booking flow uses it. No device/E2E claim.

## Purpose

`POST /quotes` returns a short-lived, server-owned fare lock before `POST /rides`.
It uses the same `p1-v1` pricing engine as CreateRide (tier, route distance/time,
surge, promo, membership), persists the frozen snapshot plus route hash in
`trip_quotes`, and lets CreateRide redeem that exact price instead of re-pricing.

A quote is **not a reservation**: no Trip row exists until CreateRide succeeds.
`quoteId` remains optional on `POST /rides`; the no-quote path still re-prices
from scratch for compatibility (tracked as `P1-5` in `docs/PRE-DEMO-AUDIT.md`).

## Endpoint

```http
POST /quotes
Authorization: Bearer <Rider token>
Content-Type: application/json
```

Request:

```json
{
  "pickup":  { "latitude": 21.0285, "longitude": 105.8542 },
  "dropoff": { "latitude": 21.0285, "longitude": 105.8042 },
  "serviceTier": "MOTORBIKE",
  "paymentMethod": "CASH",
  "promoCode": "TOI20"
}
```

`pickup`/`dropoff` are required. `serviceTier`
(`MOTORBIKE|CAR|LARGE_CAR`), `paymentMethod` (`CASH|CARD|WALLET`) and
`promoCode` are optional; defaults come from the pricing configuration.

Success: `200 OK`

```json
{
  "quoteId": "0f1e2d3c-4b5a-6978-8a9b-0c1d2e3f4a5b",
  "fare": {
    "amountMinor": 45576,
    "currency": "VND",
    "priceVersion": "p1-v1",
    "frozenAt": "2026-11-27T08:00:00Z"
  },
  "distanceKm": 5.197,
  "etaMinutes": 13,
  "expiresAt": "2026-11-27T08:05:00Z",
  "quoteVersion": "quote-v2",
  "pricing": {
    "priceVersion": "p1-v1",
    "currency": "VND",
    "baseMinor": 12000,
    "distanceMinor": 41970,
    "timeMinor": 3000,
    "bookingMinor": 0,
    "tollMinor": 0,
    "parkingMinor": 0,
    "waitingMinor": 0,
    "subtotalMinor": 56970,
    "minFareAdjustmentMinor": 0,
    "surgeMinor": 0,
    "surgeMultiplier": 1.0,
    "promoCode": "TOI20",
    "promoDiscountMinor": 11394,
    "membershipTier": "BRONZE",
    "membershipDiscountMinor": 0,
    "taxMinor": 3376,
    "taxMode": "INCLUDED",
    "commissionMinor": 8440,
    "driverNetMinor": 33760,
    "totalMinor": 45576,
    "distanceMeters": 5197,
    "durationSeconds": 600,
    "distanceSource": "VALHALLA"
  },
  "promoCode": "TOI20",
  "distanceSource": "VALHALLA"
}
```

`pricing` is the additive breakdown (also returned by create/receipt/earnings).
`quoteVersion` versions the quote envelope; `fare.priceVersion` versions the
pricing table. TTL is fixed at 5 minutes (`expiresAt = frozenAt + 5 min`).

## Pricing and route

- Route metrics come from the configured provider (Valhalla in production, with
  deployment-configured fallback); a routing outage fails closed with
  `503 ROUTE_UNAVAILABLE`.
- `p1-v1` for `HANOI`: MOTORBIKE 12.000đ + 10.000đ/km, CAR 25.000đ + 15.000đ/km,
  LARGE_CAR 35.000đ + 20.000đ/km (first km included), plus time/booking/surge,
  then promo and membership discounts. VAT 8% is included; commission 20%.
- Promo (`TOI20`, `XEMAY15`) is resolved server-side from deployment config;
  clients cannot supply amounts or multipliers.
- ETA is `ceil(distance / 25 km/h)`, minimum 1 minute. It is not a traffic
  promise.

## Redemption by CreateRide

When `quoteId` is supplied, `QuoteLockPolicy` validates before any write:

- quote exists and belongs to the authenticated Rider;
- `now < expiresAt` (else `QUOTE_EXPIRED`);
- pickup/dropoff, tier, payment method and normalized promo match;
- `routeHash`, `distanceSource` and `priceVersion` still match;
- the stored footer sums to the stored total and has a locked breakdown.

Any mismatch is `QUOTE_INVALID`; legacy pre-`quote-v2` rows cannot be redeemed.
A valid quote freezes its stored `FareSnapshot` (with `FrozenAt = now`) into the
Trip; CreateRide does not re-price it. Replay/idempotency returns the stored Trip
fare and never re-reads the quote.

## Validation and errors

Missing/invalid coordinates, unknown tier/payment and body-shape errors return
`400 VALIDATION_FAILED`; an invalid or below-minimum promo returns `PROMO_INVALID`
(or `VALIDATION_FAILED` for malformed input). Missing/invalid auth is
`401 UNAUTHENTICATED`; a non-Rider role is `403 FORBIDDEN`.
`QUOTE_EXPIRED`/`QUOTE_INVALID` are CreateRide errors, not quote errors.

## Tests

- `backend/tests/Trip.Tests/Domain/RideQuotePolicyTests.cs`
- `backend/tests/Trip.Tests/Domain/QuoteLockPolicyTests.cs`
- `backend/tests/Trip.Tests/Domain/PricingEngineTests.cs`
- `backend/tests/Trip.Tests/Integration/RideQuoteApiTests.cs`

Test files existing is not proof they passed; see the demo evidence baseline in
`docs/DEMO-PRESENTATION.md`.

## Related

- `docs/PRICING-ENGINE.md` — table, surge, promo, commission.
- `docs/TRIP-PRODUCT-PARITY.md` — commercial fields and migrations.
- `docs/MEMBERSHIP.md` — membership discount inputs.
- `docs/PRE-DEMO-AUDIT.md` — open `quoteId`-required gap (`P1-5`).

## Not in scope

- Multi-stop or scheduled-ride pricing.
- Treating a quote as a vehicle reservation.
- Waiting/toll/parking inputs from the mobile UI.
