# Rider membership (Trip-owned)

Status: implemented 2026-11-27 for the demo. Backend only; Android is not
changed. Membership is one additive layer on top of the p1-v1 pricing engine.

## Endpoint

```http
GET /membership/me
Authorization: Bearer <Rider token>
```

The authenticated subject is the only identity input. There is no riderId
parameter, no client-supplied tier and no admin HTTP surface in this slice.
The response contains:

- effective `tier` (`BRONZE|SILVER|GOLD|PLATINUM`), `isOverride`, `nextTier`;
- `benefits`: `discountPercent`, `discountBps`, `maxDiscountMinor`;
- rolling `stats`: window days, completed+paid trip count, spend in VND minor
  units, `from`/`to`;
- `progress` to the next tier: required/remaining trips and spend, trip/spend
  percentages, and overall percentage; `null` at PLATINUM;
- `updatedAt` of the persisted membership row.

## Tiers and computation

Default thresholds (configurable under `Membership:Tiers`):

| Tier | Completed+paid trips | Spend (VND) | Discount |
| --- | ---: | ---: | ---: |
| BRONZE | - | - | 0% |
| SILVER | 5 | 1,000,000 | 3% |
| GOLD | 20 | 5,000,000 | 5% |
| PLATINUM | 50 | 15,000,000 | 8% |

Default qualification is **either** metric (`RequireBothThresholds=false`).
Set `Membership:RequireBothThresholds=true` to demand both trips and spend.
The rolling window is `Membership:WindowDays` (default 30) ending at the
request time. Only `COMPLETED` trips count; CANCELLED/MATCH_FAILED are
excluded. A trip is "paid" when Payment authorized it or it is a completed CASH
ride. Spend is the frozen `fare_amount_minor` (rider spend after discounts,
tips excluded). There is no refund marker in this slice; a future refund state
must be excluded from this query.

## Storage and update

`rider_memberships` stores one row per Rider subject: effective tier,
`IsOverride`, override reason, created/updated timestamps. Stats are not
duplicated; they are recomputed from Trip rows and the tier is updated
idempotently. `GET /membership/me` refreshes the row only when the effective
tier/override changes; repeated reads do not create duplicates.

Driver completion (`POST /driver/rides/{tripId}/complete`) calls the same
idempotent recompute inside the completion transaction after the Trip row is
saved, so the fifth paid trip promotes the Rider immediately. Concurrent
first-time inserts are resolved by the primary key; the loser re-reads the
winner.

## Demo seed / override

The demo override is deployment configuration, never HTTP input:

```json
"Membership": {
  "Overrides": { "rider-demo": "GOLD" }
}
```

`rider-demo` resolves as GOLD with the GOLD 5% benefit even before any trip
exists. Remove the override after the demo to return to computed tiers. A row
marked `isOverride=true` is persisted on first read.

## Pricing integration

Membership is resolved server-side for `POST /quotes` and `POST /rides` and
frozen into the quote/trip FareSnapshot. The discount is applied in this order:

```text
base + distance + time + booking
  -> surge
  -> promo
  -> membership discount (config rate, cap)
  -> minimum-fare clamp
  -> tolls/parking/waiting
  -> tax
```

The membership discount is computed on the post-promo ride amount, capped by
`Membership:MaxDiscountMinor` (default 50,000 VND per trip), and can never
reduce the fare below the minimum. Because the minimum-fare clamp runs after
the discount, a discounted short ride still costs the tier's minimum fare.

`PricingBreakdownDto` (quote, create/replay snapshot, receipt) adds:

- `membershipTier`
- `membershipDiscountMinor`

A locked quote freezes the membership tier/discount along with the rest of
the price; `CreateRide` without a quote resolves the current membership. No
request field can choose a tier or discount.

## Configuration

```yaml
Membership__WindowDays: 30
Membership__RequireBothThresholds: "false"
Membership__MaxDiscountMinor: 50000
Membership__Discounts__SILVER: 0.03
Membership__Discounts__GOLD: 0.05
Membership__Discounts__PLATINUM: 0.08
Membership__Overrides__rider-demo: GOLD
```

Invalid thresholds, duplicate tiers, bad rates or malformed overrides fail
startup.

## Limitations

- The tier model is a configured demo policy, not a production loyalty ledger.
- No refund/chargeback marker exists yet; only terminal trip state is excluded.
- No membership expiry, downgrade schedule, points ledger, or promo budget.
- The override is deployment config; there is no authenticated admin endpoint.
- Android/UI is not wired to `GET /membership/me`.

## Tests

- `Trip.Tests/Domain/MembershipPolicyTests.cs` - thresholds (either/both),
  progress, benefits, override, validation, pricing order/cap/minimum.
- `Trip.Tests/Integration/MembershipApiTests.cs` - auth, demo GOLD, quote
  discount, normal BRONZE.
- `Trip.Tests/Integration/MembershipDbTests.cs` - five completed trips ->
  SILVER, idempotent row, create/receipt membership fields (PostgreSQL).
- Migration/model tests cover `rider_memberships` and the new fare columns.
