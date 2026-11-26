# Driver earnings projection (Trip-owned)

Status: implemented 2026-11-27. Backend only; Android is not changed.

## Endpoints

```http
GET /driver/earnings/summary?days=30
GET /driver/earnings/daily?days=30
Authorization: Bearer <Driver token>
```

`days` defaults to 30 and is bounded to 1..365. The window is UTC-day based:
`[today - days + 1 00:00Z, tomorrow 00:00Z)`.

## Source of truth

The projection reads only rows inside Trip's own database:

| Fact | Source |
| --- | --- |
| included Trip | `trips.state = 'COMPLETED'` and `trips.assigned_driver_id = <auth subject>` |
| occurrence / daily bucket | `trips.completed_at`, falling back to `trips.updated_at` for legacy rows |
| fare | frozen `trips.fare_amount_minor`, `fare_currency` |
| tip | `trip_ratings.tip_minor` |
| payment authorized | `trips.is_payment_authorized` |
| captured | `trip_sagas.CaptureResolved` for the same Trip |

No Driver, Payment, Gateway or Matching database is queried. No HTTP fan-out
occurs. The authenticated Driver subject comes from the validated bearer
claim, never from a query/body field.

## Response semantics

`summary` returns completed trips, payment-authorized trips, captured trips,
gross fare, tips, total (gross + tips), and a per-service-tier breakdown.
`daily` returns the same money facts grouped by UTC day, newest first.

`totalMinor` is a Trip-side gross projection: fare + rider tip. It is **not**
a payout, bank transfer, commission calculation or tax statement.

## Caveats

- Capture is Payment's authority. Trip only reports capture evidence that
  already reached its own Saga (`CaptureResolved`); it never infers a capture
  from Trip completion.
- A cash ride can be COMPLETED without a payment authorization/capture row and
  still appears in the completed/gross totals; the `paymentAuthorizedTrips`
  and `capturedTrips` counters keep that visible.
- Tips are recorded by the Rider rating endpoint on the Trip receipt model.
  This slice does not issue an extra Payment capture for the tip.
- Cancelled and failed Trips never contribute to earnings.

## Tests

`backend/tests/Trip.Tests/Integration/ProductParityApiTests.cs` covers owned
completed trips, tips, tier grouping, daily buckets, invalid `days`, role
denial and cross-driver isolation.
