# Features and product flows

This document describes what TỚI 1.0.0 does for Riders, Drivers and
administrators. The architecture is in [architecture.md](architecture.md); how to
run the demo is in [demo-runbook.md](demo-runbook.md).

## 1. Feature overview

| Group | Rider | Driver |
|---|---|---|
| Account | Register/sign in with an email address or phone number, refresh token, logout | Same as Rider; an admin must approve the account before the driver flow opens |
| Map & location | OSM map, real GPS, Nominatim address search, recent destinations | Full-screen map, location sharing through a foreground service |
| Booking | 3 vehicle classes, quote with a 5-minute price lock, promo codes, extra stops, book now or schedule in 15/30/60 minutes | Receive offers (also while the app is in the background), accept/decline |
| During the trip | Driver tracking and ETA, pickup PIN, chat, hotline call, cancel before the start | Voice navigation, PIN verification, start/complete, chat, hotline call, report that the rider cannot be picked up |
| Payment | Cash; online payment through the internal sandbox gateway (when enabled) | Confirm "Đã thu tiền mặt" (Cash collected) |
| After the trip | Receipt, 1–5 star rating + tip, history, membership | Income (gross/commission/tax/net), per-trip history, rating |

Administrators have only an API (header `X-Identity-Admin-Key`): create, approve,
disable and enable accounts. The price table, promos, membership tiers and offer
TTL are deployment configuration.

## 2. Rider flow

### 2.1 Sign-in and role

The access token lives for 15 minutes; the refresh token lives for 30 days and
rotates on every use. Logout revokes the session and deletes the local tokens.
Five wrong passwords within 15 minutes lock the login temporarily. The server
decides the role; the app picks the Rider or Driver interface from the token.

### 2.2 Home, map and destination search

- MapLibre + OpenFreeMap map; the pickup point comes from real GPS. When
  permission is missing, GPS is off or the request times out, the app shows that
  state and does not invent coordinates.
- The search box calls Nominatim (`countrycodes=vn`, Vietnamese, at most 5
  results, 5 s timeout); reverse geocoding shows a readable address.
- The 5 most recent destinations are stored on the device and shown while the
  search box is empty.
- When the Rider has a pending scheduled trip, Home shows it as a card with a
  cancel button.

### 2.3 Quote, vehicle class, stops, promos

- `POST /quotes` is the only source of fares: the server computes them from the
  vehicle class, Valhalla's distance and time, surge, promo and membership, and
  returns a breakdown that adds up to the total.
- Vehicle classes are `MOTORBIKE` / `CAR` / `LARGE_CAR`; changing the class
  requests a new quote.
- **Stops:** the "+ Thêm điểm dừng" (Add stop) button adds one intermediate stop
  (the backend accepts up to 2); the fare covers the whole route and the trip
  screen shows the stop.
- **Promo codes:** enter `TOI20` or `XEMAY15` on the confirmation screen; the
  server checks the code and returns a discount line. A wrong code returns
  `400 PROMO_INVALID`.
- Trips are booked with cash; card and wallet are shown but disabled.
- When a quote expires (5 minutes), the booking button is blocked until a new
  quote arrives.

### 2.4 Book now or schedule

- **Book now:** `POST /rides` with `quoteId`, vehicle class, payment method,
  promo, stops and an idempotency key. Trip checks the quote (owner, expiry,
  coordinates, class, promo, route hash, price table version) and then freezes
  exactly that snapshot. Tapping again or retrying does not create a second trip.
- **Schedule:** choose Bây giờ (Now) / 15 / 30 / 60 minutes. The app calls
  `POST /rides/scheduled`; a Trip worker creates the trip and starts matching when
  it is due, even if the app is closed (the fare is computed again at dispatch
  time). List with `GET /rides/scheduled`, cancel with
  `POST /rides/scheduled/{id}/cancel`. The server accepts times from 5 minutes to
  24 hours ahead.

### 2.5 Waiting for a driver

The waiting screen shows an mm:ss timer that counts from the server's `createdAt`
and always shows the cancel button. An error appears only when the server returns
`MATCH_FAILED`. The Rider does not see the driver's name/plate until the driver
accepts the trip.

### 2.6 Active trip

- The map draws the pickup/stop/drop-off points, the Valhalla route and the
  driver's position (`GET /rides/{id}/driver-location`). Without a position the
  marker is hidden, not interpolated.
- The driver card comes from `GET /rides/{id}/driver-profile` (name, vehicle,
  plate, rating).
- The ETA reads "Tài xế còn ~N phút" (Driver is ~N min away); it is hidden when
  the driver's position is more than 2 minutes old.
- **Pickup PIN:** 6 digits, valid for 30 minutes; the Rider reads it out to the
  driver.
- **Chat** with the driver; the **hotline call** opens the phone dialer with the
  TỚI hotline and reveals neither side's phone number.
- **Cancel the trip** before it starts, with a confirmation dialog that depends on
  the state; after cancelling, Back does not return to the old trip screen. There
  is no cancellation fee.

### 2.7 Completion, receipt, rating

- As soon as the trip completes, the Rider sees the completion screen with the 1–5
  star rating and tip. Each trip takes one rating; sending the same content again
  returns the earlier result, different content returns `RATING_CONFLICT`.
- The receipt (`GET /rides/{id}/receipt`) contains the fare, promo discount,
  membership discount (a separate line), tax, tip, total and payment status. A
  cash trip shows "Đã thu tiền mặt" (Cash collected) only after the driver
  confirms; a trip paid online shows "Đã thanh toán online" (Paid online).
- History (`GET /rides`) uses cursor pagination and reopens receipts and ratings.
  "Đặt lại" (Book again) keeps the destination/stops and requests a new quote.

### 2.8 Membership

The membership card in the Account tab reads `GET /membership/me`: current tier,
benefits, 30-day statistics and progress to the next tier. The tier is computed
again when a trip completes and when the driver confirms that cash was collected.
The formula is in section 4.

### 2.9 Recovery after the app is closed

The app stores only references (account, open trip), never business state. When it
is reopened it reads `/rides/active` and shows the right screen; if the trip has
ended, it goes to Home.

## 3. Driver flow

### 3.1 Account approval and profile

- A self-registered Driver starts as pending; the app shows a waiting screen and
  the backend returns `403 DRIVER_NOT_APPROVED` for every driver API. An admin
  approves with `POST /auth/accounts/{id}/approve`; the driver signs in again so
  that the token carries the new claim.
- The Home header shows the name and plate from `GET /driver/profile`. The vehicle
  profile belongs to the Driver service (`display_name`, `vehicle_model`,
  `vehicle_color`, `vehicle_plate`).

### 3.2 Going online and sharing location

- The "Bắt đầu nhận chuyến" (Start receiving trips) button needs location
  permission, GPS on and a backend response. While online, the foreground service
  takes a new GPS fix every 15 s (even while stationary) so that the driver stays
  within Matching's 60 s freshness window.
- While waiting for a new fix, the screen shows "Đang cập nhật vị trí" (Updating
  location) with advice to check GPS/network, instead of claiming to receive trips
  with an old position.
- If the server reports that the location-sharing session is no longer valid
  (409), the app recovers the session once by itself. "Tạm dừng nhận chuyến"
  (Pause receiving trips) sets the driver to OFFLINE and stops tracking.

### 3.3 Offers

- An offer appears automatically while the driver is online (banner + new-trip
  screen with a countdown); pickup/drop-off addresses are reverse-geocoded, and
  "Đang cập nhật địa chỉ" (Updating address) is shown until they arrive.
- While the app is in the background, a high-priority "Chuyến mới" (New trip)
  notification opens the offer screen.
- The countdown is only for display; the server decides when the offer expires
  (default 30 s, configurable 1–300 s). Accept:
  `POST /driver/trips/{id}/accept`; decline: `POST /rides/{id}/reject`; Trip's
  sweeper takes back unanswered offers.
- If the driver already holds a trip (RESERVED/ON_TRIP), Home opens the trip
  screen by itself.

### 3.4 Pickup, start, completion

- `POST /driver/rides/{id}/arrived` records `DRIVER_ARRIVED`.
- The driver enters the PIN read out by the Rider
  (`POST /driver/rides/{id}/pickup/verify`); a wrong PIN shows the remaining
  attempts, and 5 wrong attempts within 15 minutes lock it for 15 minutes.
- `start` needs the state `READY_TO_START` (or `DRIVER_ARRIVED` with the payment
  authorized), the right assignment and a verified PIN.
- Navigation: before pickup, from the driver's position → pickup point; after the
  start, from the driver's position → drop-off point; recalculated after every
  ~300 m; Vietnamese voice guidance reads the turns ("Sau 180 m, rẽ phải", in
  180 m, turn right) and can be muted; the ETA banner reads "Còn 2,3 km · 7 phút"
  (2.3 km · 7 min left).
- `complete` records `COMPLETED` and updates the Rider's membership in the same
  transaction; the trip stays completed even if the payment capture fails later.

### 3.5 Confirming cash collection

A completed CASH trip has a **Đã thu tiền mặt** (Cash collected) button that calls
`POST /rides/{id}/cash-collected`. Only the assigned driver can call it; the
command is idempotent (a repeated call returns the first recorded time). The
Rider's receipt, income and membership all read this one record. A trip already
paid online no longer shows the button, and the command returns `409`.

### 3.6 Unable to pick up the rider (Ride Rescue)

Before the trip starts, the driver can report "Không thể đón khách" (Cannot pick
up the rider) (`POST /rides/{id}/unable-to-pickup`). Details are in section 5.2.

### 3.7 Income, history, account

- Income tab: today's and daily totals from
  `GET /driver/earnings/summary|daily`, shown net of commission and tax; the
  rating comes from `GET /driver/rating-summary` ("Chưa có đánh giá", No ratings
  yet, when there is none).
- Trips tab: the trip in hand, daily totals and the per-trip history
  (`GET /driver/earnings/trips`) with gross → commission → tax → net and the
  cash/tip status. Income is an estimate based on the locked fare, not a payout.
- Account tab: profile, dispatch status, the "Về TỚI" (About TỚI) screen and
  logout. Logout stops tracking and revokes the session; it does not change the
  trip state.

## 4. Pricing, promos and membership

### 4.1 Price table `p1-v1` (VND)

| Class | Base fare | Km included | Per km | Per minute | Booking fee | Minimum |
|---|---:|---:|---:|---:|---:|---:|
| `MOTORBIKE` | 12,000 | 1 | 10,000 | 300 | 2,000 | 20,000 |
| `CAR` | 25,000 | 1 | 15,000 | 500 | 5,000 | 55,000 |
| `LARGE_CAR` | 35,000 | 1 | 20,000 | 700 | 5,000 | 85,000 |

`GET /pricing/tiers` returns the "from …" prices shown on Home; they are not
locked.

### 4.2 Calculation order

```text
base + km + minutes + booking fee
  → surge (17:00–19:59 Hanoi time, +20%, capped at +50%)
  → promo (one code per trip)
  → membership discount (capped at 50,000 VND per trip)
  → minimum fare of the class
  → 8% VAT (included in the price)
  → 20% commission on the pre-tax amount → driver net
```

Each component is rounded half away from zero to a whole dong; the breakdown
always adds up to the total. The tip is added after tax/commission.

### 4.3 Route and quote lock

- Valhalla costing is `motorcycle` for motorbikes and `auto` for cars; 2 s
  timeout; 5-minute cache.
- The route hash (rounded coordinates, vehicle class, 100 m buckets) accepts small
  differences but rejects a clearly different route.
- Production fails closed with `503 ROUTE_UNAVAILABLE` when Valhalla fails; only
  Development falls back to straight-line distance.
- A quote stores its snapshot for 5 minutes; `POST /rides` with a `quoteId` does
  not compute the fare again. Any mismatch returns `QUOTE_INVALID` or
  `QUOTE_EXPIRED` before anything is written.

### 4.4 Promo codes

| Code | Discount | Condition |
|---|---|---|
| `TOI20` | 20%, up to 30,000 VND | Fare of at least 50,000 VND |
| `XEMAY15` | 15,000 VND | Fare of at least 30,000 VND |

Promos are configured in Trip's `Pricing:Promos`; codes are case-insensitive and
are frozen in the fare snapshot.

### 4.5 Membership

| Tier | Completed trips (30 days) | or spending (30 days) | Discount |
|---|---:|---:|---:|
| BRONZE | — | — | 0% |
| SILVER | 5 | 1,000,000 VND | 3% |
| GOLD | 20 | 5,000,000 VND | 5% |
| PLATINUM | 50 | 15,000,000 VND | 8% |

- Only paid `COMPLETED` trips count: CASH trips confirmed as collected by the
  driver, and trips with other methods authorized by Payment. Spending is the fare
  after discounts, without tips.
- By default, reaching one of the two thresholds is enough
  (`RequireBothThresholds=false`).
- The tier of a specific account can be overridden with the `Membership:Overrides`
  setting.

## 5. Matching and Ride Rescue

### 5.1 Staged matching

| Stage | Radius | Maximum candidates |
|---|---:|---:|
| S0 | 3 km | 5 |
| S1 | 10 km | 10 |
| S2 | 25 km | 20 |

- Candidates come from Redis GEO: they must be `AVAILABLE`, have a location from
  the last 60 s and match the vehicle class. The ranking is deterministic for a
  given snapshot and configuration.
- Matching moves to the next stage only when every current attempt has an outcome;
  after S2 the trip becomes `MATCH_FAILED`. The Driver service decides the real
  reservation in PostgreSQL.
- The stage radii are configured in `Matching:Progressive`; the defaults are wide
  so that two devices in different districts can still be matched.
- `GET /nearby-drivers` (Rider) returns anonymous 250 m grid cells (cells with
  fewer than 3 drivers are hidden); it is informational only, and Home draws no
  vehicle markers.

### 5.2 Ride Rescue

1. The driver reports that the rider cannot be picked up, with the current
   assignment.
2. Trip moves to `RECOVERING`, revokes the old PIN and releases exactly the old
   reservation.
3. Once the release has an outcome: `matchingRound += 1` and the trip returns to
   `MATCHING` with the same `tripId` and locked fare.
4. A new driver accepts the trip → a new PIN; the old driver sees that the trip
   was reassigned and loses control of it.
5. No replacement driver → `CANCELLED (RESCUE_NO_DRIVER)`.

Each trip can be rescued once. Rescue needs `ReplacementTransport` enabled in Trip
and `Matching:ReplacementAuthority` in Matching (the integration stack enables
both); when it is off, the `unable-to-pickup` endpoint is not mapped.

## 6. Payment

- **Cash:** the default. The Payment service is an authorize/capture/void
  simulator driven by the Trip saga over RabbitMQ; the amount actually collected
  is recorded when the driver confirms it (section 3.5).
- **Online payment (internal sandbox):** part of the Trip service, off by default
  (`Payment:Sandbox:Enabled`, enabled in `compose.integration.yaml`).
  1. While the trip is in progress, the Rider taps **Thanh toán online (Sandbox)**
     (Pay online) on the active-trip screen. Once the trip completes, the app moves
     to the completion screen, which has no such button.
  2. The app calls `POST /rides/{id}/sandbox-payment`, receives a `checkoutUrl` and
     opens the browser.
  3. The checkout page clearly says "Sandbox nội bộ, không phải giao dịch thật"
     (Internal sandbox, not a real transaction) and offers **Thanh toán thử** (Test
     payment) / **Huỷ** (Cancel).
  4. The form sends `POST /sandbox/ipn` signed with HMAC-SHA256; Trip checks the
     signature and marks the trip as paid (idempotent, keeps the first timestamp).
  5. The app polls `GET /rides/{id}/sandbox-payment` every 2 s; the receipt changes
     to "Đã thanh toán online" (Paid online); the success page links to
     `toi://payment/return?tripId=…`.
- A trip can never be both collected in cash and paid online: the API opens an
  online session only for a trip that is in progress or completed and has no
  payment record yet.

## 7. Realtime and notifications

- **SSE:** Rider and Driver receive a snapshot when the trip state changes and a
  heartbeat every 15 s; reconnects use backoff, and polling always runs alongside.
- **Polling:** active trip 5 s (15 s while SSE is healthy), chat 2 s, unread badge
  5 s. Every action is followed by a refetch of the canonical state.
- **Chat:** open from `DRIVER_RESERVED` to `IN_PROGRESS`; at most 500 characters
  and 20 messages/minute; with read receipts and an unread count; after the trip
  ends it returns `409 CHAT_CLOSED`.
- **FCM:** the backend sends a data message when the trip/payment changes; the app
  shows the generic text "Bạn có cập nhật chuyến đi." (You have a trip update) or
  "Bạn có cập nhật thanh toán." (You have a payment update) and never shows
  identifiers or payment results.
- **Background offers:** see section 3.3.

## 8. Out of scope

Not part of the product: real card/wallet payment, refunds, payouts and
settlement, driver KYC/document checks, masked calls (hotline only), SOS/trip
sharing, a notification center, cancellation/waiting fees, an admin interface and
MFA in the app.
