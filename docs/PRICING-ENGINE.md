# Trip pricing engine (P1/P2)

Status: implemented 2026-11-27. Backend only; Android and other services are
unchanged. This document is the source of truth for the Trip-owned production
pricing contract; older P0 notes remain historical.

## 1. Version and table

Production quotes and `CreateRide` use the versioned table `p1-v1` (region
`HANOI`, currency `VND`). Money is always an integer number of VND minor units
(dong). The legacy `P0FarePolicy` values (`p0-v1`, `p0-v1-car`,
`p0-v1-large-car`) stay only as frozen fixtures for old rows/tests and are not
used for new rides.

| Tier | Base | Included | Per km | Per minute | Booking | Minimum |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `MOTORBIKE` | 12,000 | 1 km | 10,000 | 300 | 2,000 | 20,000 |
| `CAR` | 25,000 | 1 km | 15,000 | 500 | 5,000 | 55,000 |
| `LARGE_CAR` | 35,000 | 1 km | 20,000 | 700 | 5,000 | 85,000 |

`PricingTable` is pure and versioned. An unsupported `Pricing:TableVersion` or
region fails startup instead of falling back silently.

### Rider tier summary

`GET /pricing/tiers` (Rider auth) is a read-only projection of the same table
for Rider Home "from" labels; it needs no destination, quote or database and
never locks a price:

```json
{
  "tableVersion": "p1-v1",
  "currency": "VND",
  "region": "HANOI",
  "tiers": [
    { "serviceTier": "MOTORBIKE", "minimumFareMinor": 20000,
      "baseFareMinor": 12000, "perKilometerMinor": 10000,
      "perMinuteMinor": 300 }
  ]
}
```

`tiers` lists every table tier ordered by `minimumFareMinor` then
`serviceTier`, so the first entry is the cheapest "from" price. A
missing/mismatched table returns `503 INFRASTRUCTURE_ERROR` with
`RETRY_SAME_COMMAND`; no price is invented.

## 2. Formula and rounding

```text
distanceMinor  = round(max(0, km - includedKm) * perKm)
timeMinor      = round(minutes * perMinute)
subtotal       = base + distanceMinor + timeMinor + booking
minAdjustment  = max(0, minimumFare - subtotal)
fareBeforeSurge= subtotal + minAdjustment
surge          = round(subtotal * surgeBps / 10000)
rideGross      = subtotal + surge
promoDiscount  = eligible ? min(cap, percentOrFixed) : 0
afterPromo     = max(0, rideGross - promoDiscount)
membershipDisc = round(afterPromo * membershipBps / 10000), capped
afterMembership= max(0, afterPromo - membershipDisc)
minAdjustment  = max(0, minimumFare - afterMembership)
preTax         = afterMembership + minAdjustment + tolls + parking + waiting
tax            = INCLUDED ? round(preTax * vat / (1 + vat))
                           : round(preTax * vat)
total          = preTax + (EXCLUDED ? tax : 0)
commissionBase = total - tax
commission     = round(commissionBase * commissionRate)
driverNet      = max(0, commissionBase - commission)
```

One explicit rounding rule applies to every fractional monetary component:
**round half away from zero to the nearest whole dong**. There is no second
global rounding step, so the breakdown is additive:

```text
total = base + distance + time + booking + toll + parking + waiting
      + minAdjustment + surge - promoDiscount - membershipDiscount
      + (tax when TaxMode = EXCLUDED)
```

The fixture route `10.772,106.698 -> 10.818,106.652` (~7.1699 km,
~17.21 min straight-line) produces:

| Tier | Total | Tax (8% included) | Commission (20%) | Driver net |
| --- | ---: | ---: | ---: | ---: |
| MOTORBIKE | 80,861 | 5,990 | 14,974 | 59,897 |
| CAR | 131,153 | 9,715 | 24,288 | 97,150 |
| LARGE_CAR | 175,444 | 12,996 | 32,490 | 129,958 |

The actual production route distance/duration comes from Valhalla, so these
are fixture golden values, not a promise for the same coordinates in traffic.

## 3. Route metrics

`IRouteMetricsProvider` calls Valhalla `POST /route` at
`Pricing:ValhallaBaseUrl` (default `http://valhalla:8002`) with:

- `Pricing:RouteTimeoutSeconds` (default 2 s);
- costing `motorcycle` for MOTORBIKE and `auto` for CAR/LARGE_CAR;
- `units: kilometers`;
- an in-memory cache keyed by pickup/dropoff rounded to 5 decimals
  (~1.1 m) plus tier, TTL `Pricing:RouteCacheMinutes` (default 5).

The route hash stored on quotes is SHA-256 over rounded coordinates, tier,
100 m distance buckets and source. It rejects a materially different route
while tolerating sub-100 m provider jitter.

Failure policy:

| Environment | Default behavior |
| --- | --- |
| Development | Haversine straight line, `distanceSource=STRAIGHT_LINE` |
| Production | fail closed `ROUTE_UNAVAILABLE` (HTTP 503, `RETRY_SAME_COMMAND`) |
| Any | `Pricing:AllowStraightLineFallback=true` explicitly allows fallback |

`Pricing:StraightLineFallbackInDevelopment=false` disables the Development
fallback for tests/staging that must exercise fail-closed behavior.
Straight-line duration is `distance / 25 km/h`, deterministic but not traffic.

## 4. Quote lock

`POST /quotes` (`quote-v2`, 5-minute TTL) persists the complete price snapshot,
route hash, tier, payment method, promo and `expiresAt` in `trip_quotes`.
`CreateRide` with `quoteId`:

1. requires the quote to belong to the authenticated Rider;
2. rejects `now >= expiresAt` with `QUOTE_EXPIRED`;
3. requires pickup/dropoff, tier, payment method and promo code to match;
4. recomputes the route hash and requires the same route/source;
5. requires `p1-v1` and an internally additive, unchanged amount;
6. freezes the QUOTE snapshot (it does **not** re-price).

Failures are `QUOTE_INVALID` or `QUOTE_EXPIRED` before any write. Legacy
advisory quote rows without a locked breakdown are not redeemable.
`CreateRide` without `quoteId` prices from scratch on the server. Idempotent
replay is resolved from the committed claim first, so a retried successful
create still replays after quote expiry. A routing outage during redemption is
`ROUTE_UNAVAILABLE`, never a silently different price.

## 5. Surge

`Pricing:Surge` is a deterministic HANOI local-time bucket (`UTC+07:00`, no
DST): default 17:00-19:59, `Bps=2000` (+20%), cap `MaxBps=5000` (+50%).
`SurgeBps` is stored in the fare snapshot and returned as `surgeMinor` +
`surgeMultiplier`. No client field, header or query parameter can supply a
multiplier. There is no demand or traffic engine; the bucket is configuration.

## 6. Promo

Promos are deployment config (`Pricing:Promos`): code, percent or fixed amount,
`MaxDiscountMinor`, `MinSubtotalMinor`, active window, `Active`. Codes are
case-insensitive, normalized to upper case, and one per trip. Unknown,
inactive or out-of-window codes return `400 PROMO_INVALID`; a code below
`MinSubtotalMinor` is also rejected rather than silently ignored. The applied
code and `promoDiscountMinor` are frozen in the fare snapshot and persisted on
the trip. There is no fake global max-use counter and no promo budget table.

## 7. Tax, commission and earnings

Config: `Pricing:Tax:Mode` (`INCLUDED`/`EXCLUDED`, default `INCLUDED`),
`Pricing:Tax:VatRate` (default 0.08), `Pricing:Commission:Rate` (default 0.20).
Tax is stored even when included so receipts can show it. Commission is
charged on the tax-exclusive rider amount; driver net is tax-exclusive amount
minus commission. Tips are added after tax/commission and are not taxed by
Trip.

`GET /rides/{tripId}/receipt` adds a `pricing` breakdown plus `taxMinor`,
`taxMode`, `commissionMinor`, `driverNetMinor` (fare net, tip excluded) while
keeping the old `fareMinor/tipMinor/discountMinor/totalMinor/chargedMinor`
fields. The pricing breakdown also carries `membershipTier` and
`membershipDiscountMinor`; see `docs/MEMBERSHIP.md`.
`GET /driver/earnings/summary|daily` keeps gross/tips/total and adds
`taxMinor`, `commissionMinor`, `driverNetMinor`, `netTotalMinor` and the same
fields per tier/day. Legacy `p0-v1` rows project `base = frozen amount` and
`distanceSource = LEGACY`; no components are invented.

## 8. Tolls, parking, waiting, cancellation

The engine accepts `tollMinor`, `parkingMinor` and `waitingMinutes`
(`Pricing:WaitingPerMinuteMinor`, default 2,000). Today's quote/create paths
pass zero because Trip has no persisted toll/parking/waiting facts. The
`PricingInputs` contract is the hook for a future lifecycle integration; no
endpoint/client can set these amounts.

`CancellationFeePolicy` implements the configured rider fee after a free-wait
window (`Pricing:CancellationFeeMinor`, `CancellationFreeWaitMinutes`), but the
cancel endpoint does **not** apply it: Trip has no persisted cancellation
timestamp or driver-entered adjustment, and this slice refuses to fabricate
one. Wiring requires a new lifecycle timestamp/endpoint and is a documented
follow-up.

## 9. Configuration

```yaml
Pricing__ValhallaBaseUrl: http://valhalla:8002
Pricing__TableVersion: p1-v1
Pricing__Region: HANOI
Pricing__RouteTimeoutSeconds: 2
Pricing__RouteCacheMinutes: 5
Pricing__AllowStraightLineFallback: "false"
Pricing__Surge__Enabled: "true"
Pricing__Surge__Bps: 2000
Pricing__Surge__MaxBps: 5000
Pricing__Tax__Mode: INCLUDED
Pricing__Tax__VatRate: 0.08
Pricing__Commission__Rate: 0.20
Pricing__Promos__0__Code: TOI10
Pricing__Promos__0__Percent: 10
Pricing__Promos__0__MaxDiscountMinor: 20000
```

Invalid table/region/rates/windows fail startup. The integration overlay and
base compose expose `Pricing__ValhallaBaseUrl` to the Trip container.

## 10. Production limitations

- No real demand engine, ML surge, traffic feed or ETA promise; surge is a
  configured clock bucket and straight-line ETA is an emergency estimate.
- No promo budget/reservation/global-use table; limits are configuration only.
- No tax jurisdiction/VAT filing integration; tax is an informational Trip
  projection, not a tax statement.
- No toll/parking/waiting lifecycle source and no cancellation-fee wiring.
- Commission is a configured Trip-side projection, not a Payment settlement.
- Valhalla is self-hosted; production must keep it behind the authenticated
  gateway, with auth/rate limits, cache monitoring and tile release process.

## Tests

- `Trip.Tests/Domain/PricingEngineTests.cs` - table, golden amounts, rounding,
  minimum fare, additivity, surge cap, promo caps/windows, tax/commission.
- `Trip.Tests/Domain/RouteMetricsProviderTests.cs` - Valhalla success,
  fallback, fail-closed, explicit override, cache, route hash.
- `Trip.Tests/Domain/QuoteLockPolicyTests.cs` - expiry, mismatch, route hash,
  legacy quote, amount consistency.
- `Trip.Tests/Domain/TripPricingServiceTests.cs` - promo case-insensitivity,
  invalid/expired promo, route closed, surge window.
- `Trip.Tests/Domain/MembershipPolicyTests.cs` - membership thresholds,
  progress, benefits, override, discount order/cap/minimum.
- `Trip.Tests/Integration/RideQuoteApiTests.cs` - quote breakdown, promo,
  `PROMO_INVALID`, `ROUTE_UNAVAILABLE`.
- `Trip.Tests/Integration/PricingTiersApiTests.cs` - `/pricing/tiers` shape,
  table-owned values, Rider auth, `503` when the table is unavailable.
- `Trip.Tests/Integration/MembershipApiTests.cs` - auth, demo GOLD, quote
  discount, normal BRONZE.
- `Trip.Tests/Integration/MembershipDbTests.cs` - computed tier, idempotent
  update, create/receipt membership fields.
- Existing product-parity/API tests assert `p1-v1` amounts and the additive
  quote/create/receipt fields.
