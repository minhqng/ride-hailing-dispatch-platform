# Trip service

Owns the trip lifecycle: quotes and locked fares, the trip state machine,
assignment, pickup PIN, chat, ratings and tips, receipts, cash collection, the
payment saga, scheduled rides, membership, driver earnings, Ride Rescue and the
internal sandbox payment gateway.

- **Database:** `trip_db` (role `trip_app`); EF migrations
  (`DatabaseMigrate:OnStartup`).
- **Messaging:** consumes `trip.driver.events.v1`, `trip.matching.events.v1`,
  `trip.payment.events.v1`; publishes `RideRequested`, payment commands and
  `NotificationRequested` through its outbox.
- **Dependencies:** BuildingBlocks; Driver over authenticated HTTP; Valhalla for
  route metrics.

## State machine

```text
MATCHING → DRIVER_RESERVED → DRIVER_ACCEPTED → DRIVER_ARRIVED / READY_TO_START → IN_PROGRESS → COMPLETED

MATCHING → MATCH_FAILED                 (all stages exhausted)
any state before IN_PROGRESS → CANCELLED (Rider cancel)
DRIVER_ACCEPTED / DRIVER_ARRIVED / READY_TO_START
    → RECOVERING → MATCHING (round + 1)  (Driver unable to pick up; or CANCELLED if no replacement)
```

`READY_TO_START` means the Driver has arrived and payment is authorized; if
authorization lands first, the trip stays `DRIVER_ARRIVED` with
`isPaymentAuthorized=true`. Start accepts either, plus a verified PIN.

Every command checks the expected `statusVersion`, the assignment (Driver,
reservation, round) and an idempotency/operation key. Replays return the
original result; conflicts return `409` and the client refetches.

## Endpoints

**Rider:** `POST /quotes`, `GET /pricing/tiers`, `POST /rides`, `GET /rides`,
`GET /rides/active`, `GET /rides/{id}`, `POST /rides/{id}/cancel`,
`GET /rides/{id}/pickup-challenge`, `GET /rides/{id}/driver-location`,
`GET /rides/{id}/driver-profile`, `GET /rides/{id}/receipt`,
`POST /rides/{id}/rating`, `GET|POST /rides/scheduled`,
`POST /rides/scheduled/{id}/cancel`, `GET /membership/me`,
`POST|GET /rides/{id}/sandbox-payment`.

**Driver:** `GET /driver-offers/current`, `POST /rides/{id}/reject`,
`GET /driver/rides/active`, `GET /driver/rides/{id}`,
`POST /driver/rides/{id}/arrived`, `/pickup/verify`, `/start`, `/complete`,
`POST /rides/{id}/cash-collected` (also `POST /driver/rides/{id}/cash-collection`
with an operation id), `POST /rides/{id}/unable-to-pickup`,
`GET /driver/earnings/summary|daily|trips`, `GET /driver/rating-summary`.

**Both:** chat (`GET|POST /rides/{id}/messages`, `POST .../messages/read`,
`GET .../messages/unread`) and SSE (`GET /rides/{id}/events`,
`GET /driver/rides/{id}/events`: snapshot on change, heartbeat every 15 s,
closed after 10 min).

**Public sandbox:** `GET /sandbox/checkout/{sessionId}`,
`POST /sandbox/checkout/{sessionId}/cancel`, `POST /sandbox/ipn` (HMAC-SHA256).

**Internal (service tokens):** `/internal/trip/candidate-start/check` (Matching),
`/internal/trip/driver-authority` (Driver),
`/internal/trip/replacement-authority/check` (Matching, Ride Rescue).

## Background workers

| Worker | Switch | Role |
|---|---|---|
| Message worker + outbox | `Messaging:Enabled` | Apply Driver/Matching/Payment facts in one transaction per message (deduplicated by message id); publish outbox rows |
| Cleanup executor | `Cleanup:Enabled` | Release Driver reservations / void payments left by cancellations |
| Driver recovery | `DriverRuntime:RecoveryEnabled` | Resend pending Driver completion commands after a restart |
| Offer expiry sweeper | On by default when the database and `DriverAuthority` are configured (`DriverOfferSweeper:Enabled=false` turns it off) | Release offers not answered within `DriverOffer:TtlSeconds` |
| Scheduled rides | `Scheduling:Enabled` | Create the trip and start matching when a scheduled ride is due |

## Configuration

| Key | Notes |
|---|---|
| `ConnectionStrings:TripDatabase` | Required for every worker |
| `Authentication:*`, `ServiceIdentity:DriverServiceSubject`, `ServiceIdentity:MatchingServiceSubject` | JWT validation and accepted service callers |
| `DriverAuthority:BaseUrl/BearerToken` | Calls to Driver (TripService token) |
| `MatchingAdmission:Enabled` | Publish `RideRequested` for new trips (enable together with Matching) |
| `ReplacementTransport:Enabled`, `DriverReplacementEvidence:*` | Ride Rescue; maps `unable-to-pickup` and the replacement authority only when on. One rescue per trip |
| `DriverOffer:TtlSeconds` | Offer lifetime, 1–300 s, default 30; must match Driver |
| `Pricing:*` | Price book `p1-v1`, surge, VAT, commission, promos (`Pricing:Promos`), `ValhallaBaseUrl`, `RouteTimeoutSeconds` |
| `Membership:*` | Tier thresholds, discounts, cap, overrides |
| `Payment:Sandbox:Enabled`, `Secret`, `PublicBaseUrl` | Internal checkout; startup fails if enabled without a secret. Empty `PublicBaseUrl` builds links from the request host |
| `Scheduling:Enabled`, `PollIntervalSeconds` | Scheduled rides (lead time 5 min to 24 h) |

Product rules (pricing, promos, membership, chat limits) are described in
[docs/features.md](../../../../docs/features.md).

Tests: `backend/tests/Trip.Tests` (PostgreSQL and RabbitMQ via Testcontainers).
