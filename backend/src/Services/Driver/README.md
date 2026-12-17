# Driver service

Owns the Driver aggregate: availability (OFFLINE / AVAILABLE / RESERVED /
ON_TRIP), the Driver lifecycle session, accepted location samples, reservations,
the current assignment and the vehicle profile.

- **Database:** `driver_db` (role `driver_app`).
- **Redis:** derived projection only (`driver:candidates` GEO set + per-driver
  metadata), written through the `driver_projection_v4` function library.
- **Dependencies:** BuildingBlocks; Trip over authenticated HTTP. It never reads
  another service's database.

## Endpoints

| Route | Caller | Purpose |
|---|---|---|
| `GET /driver/state` | Driver | Business state, version, assignment, `sessionEpoch` |
| `GET /driver/profile` | Driver | Own display name and vehicle |
| `POST /driver/go-online`, `POST /driver/go-offline` | Driver | Availability commands (operation id + expected version) |
| `POST /driver/location` | Driver | Location sample for the current session (AVAILABLE, RESERVED, ON_TRIP) |
| `POST /driver/session-recoveries`, `GET /driver/session-recoveries/{requestId}` | Driver | Rotate the lifecycle session after a stale grant; replay-safe |
| `POST /driver/trips/{tripId}/accept` | Driver | Accept the reserved offer; writes a `DriverAccepted` fact |
| `POST /driver/runtime-operations/query` | Driver | Look up the outcome of an earlier command |
| `/internal/driver/reservations/reserve`, `/release`, `/internal/driver/release` | Matching / Trip | Reserve or release a Driver for a trip round |
| `/internal/driver/trips/start`, `/complete` | Trip | Move the Driver to ON_TRIP / back to AVAILABLE |
| `GET /internal/driver/{driverId}/assignment`, `/location`, `/profile`, `GET /internal/driver/reservations/{id}` | Trip / Matching | Read-only lookups for trip views and Ride Rescue |

The Driver id always comes from the JWT subject. Driver requests carry the
session grant (`sessionEpoch` + session id); a retired session cannot change
state or location. Internal routes require the configured service subjects
(`ServiceIdentity:TripServiceSubject`, `ServiceIdentity:MatchingServiceSubject`).

## Behaviour

- Every state change is a PostgreSQL transaction guarded by the row lock,
  expected version and operation id. Replays return the original result.
- Reserve, release, accept and online/offline transitions write an outbox row in
  the same transaction. `DriverFactRelay` publishes `DriverReserved`,
  `DriverAccepted` and `DriverReservationReleased` to RabbitMQ when enabled.
- Only AVAILABLE drivers with a fresh sample enter the GEO set; RESERVED and
  ON_TRIP samples update metadata only. Redis is updated after commit; a Redis
  failure never undoes a committed transition.
- `DriverProjectionRepairService` rebuilds disagreeing projection rows from
  PostgreSQL 5 s after startup and every minute (samples up to 5 minutes old),
  so matching recovers after a Redis restart or flush.
- An offer accept after the offer TTL (`DriverOffer:TtlSeconds`, same value as
  Trip) is rejected.

## Configuration

| Key | Notes |
|---|---|
| `ConnectionStrings:DriverDatabase` | Required; `/health/ready` reports not-ready without it |
| `DatabaseMigrate:OnStartup` | Apply EF migrations at startup (on in integration and prod compose) |
| `Authentication:Issuer/Audience/SigningKey` | Shared JWT validation |
| `TripAuthority:BaseUrl`, `TripAuthority:BearerToken` | Trip lifecycle checks (DriverService token) |
| `MatchingReservation:Enabled` | Accept reservations from Matching; requires `ServiceIdentity:MatchingServiceSubject` |
| `DriverFactRelay:Enabled` + `Messaging:*` | Publish Driver facts; cannot run with `IsolatedOutboxRelay:Enabled` (test-only sink relay) |

HTTPS is required for authority URLs outside Development. Outbox and lifecycle
migrations refuse to roll back once data exists; restore from backup instead.

## Tests

`backend/tests/Driver.Tests` (domain, PostgreSQL, Redis projection, fault
injection) and `backend/tests/DriverMatching.Integration` (relay against a real
broker).
