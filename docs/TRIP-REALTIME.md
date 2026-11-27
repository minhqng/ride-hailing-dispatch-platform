# Trip realtime snapshot stream (SSE)

Status: implemented in Trip, proxied by Gateway, and consumed by the Android
Rider/Driver active-trip screens. No two-device or device/E2E claim.

## Endpoints

| Endpoint | Role | Ownership |
| --- | --- | --- |
| `GET /rides/{tripId}/events` | `Rider` | `trips.rider_id` must equal the authenticated Rider subject |
| `GET /driver/rides/{tripId}/events` | `Driver` | `trips.assigned_driver_id` must equal the authenticated Driver subject |

Both require a validated bearer principal via the existing `Rider`/`Driver`
authorization policies. Identity never comes from a query/body value.

Failure semantics match the canonical snapshot reads and happen before any
response bytes:

- missing authentication → `401 UNAUTHENTICATED`;
- wrong role → `403 FORBIDDEN`;
- foreign Rider/Driver or missing Trip → `404 ACTIVE_TRIP_NOT_FOUND`
  (indistinguishable, so existence is not leaked).

For the Driver route, ownership is the current Trip assignment. If the
assignment changes (rescue/replacement) while streaming, the next poll returns
null and the stream closes; the former Driver receives no further snapshots.

## Response contract

Successful headers:

```http
HTTP/1.1 200 OK
Content-Type: text/event-stream
Cache-Control: no-store
X-Accel-Buffering: no
```

Response buffering is disabled and every frame is flushed. Frames are UTF-8,
LF-terminated SSE blocks:

```text
event: snapshot
data: {"tripId":"...","state":"IN_PROGRESS","statusVersion":7,...}

```

```text
event: heartbeat
data: {}

```

- The first `snapshot` is emitted immediately from a row read that also proves
  ownership.
- The Trip row is polled every 1 second. A `snapshot` is emitted only when
  `statusVersion` differs from the last emitted version; repeated versions are
  silent. If several versions are skipped between polls, only the latest
  snapshot is sent (coalescing, not an event log).
- `heartbeat` is emitted every 15 seconds while the stream is open (`data`
  is an empty JSON object; it carries no state).
- The stream closes on a terminal state (`COMPLETED`, `CANCELLED`,
  `MATCH_FAILED`) after emitting that terminal snapshot, when the row becomes
  invisible/unassigned, when the client disconnects, or at the 10-minute
  connection bound.
- No `Last-Event-ID`/resume, replay buffer, or server-side event storage
  exists. Reconnect performs a fresh snapshot read.

## Payload

`data` is the existing `TripSnapshotDto` serialized with the same web JSON
options as the canonical read endpoints:

- Rider route: `GET /rides/{tripId}` shape, including
  `pickupVerificationState`/`pickupPinExpiresAt` when present.
- Driver route: `GET /driver/rides/{tripId}` shape, additionally carrying
  `paymentStatus` and `driverSynchronizationStatus`.

No new fields are introduced. The payload contains no pickup PIN, protected
PIN, reservation/payment operation keys, bearer material, or database
internals. The snapshot exposes only the Trip facts the same actor can already
read from the canonical endpoint.

## Clients and Gateway

- Gateway proxies both endpoints with the authenticated Rider/Driver token,
  disables response buffering, flushes each upstream chunk, preserves
  `text/event-stream`/`Cache-Control`, and applies a configurable 10-minute idle
  read timeout (`Gateway:EventStreamIdleTimeoutSeconds`).
- Android `TripEventClient` reads the same frames over OkHttp for Rider and
  Driver active-trip flows; the ViewModels reconnect with backoff and keep
  canonical polling/refetch as fallback.
- A non-2xx response, disconnect, or mid-stream failure ends the client stream;
  the client reconnects and performs a fresh snapshot read.

## Tests

No Docker is required for this slice's tests:

```bash
dotnet test backend/tests/Trip.Tests/Trip.Tests.csproj -c Release --nologo \
  --filter "FullyQualifiedName~TripSnapshotStreamTests|FullyQualifiedName~TripRealtimeEndpointTests"
```

- `Realtime/TripSnapshotStreamTests` uses a MemoryStream and a step clock to
  prove immediate first snapshot, version dedupe, 15-second heartbeat framing,
  terminal close, missing-row close, and the duration bound.
- `Integration/TripRealtimeEndpointTests` runs the real Program pipeline with
  the test-only auth scheme and a fake snapshot source (no PostgreSQL) to
  prove SSE headers, first-frame framing, 401/403/404 behavior, Rider and
  Driver ownership, and absence of PIN material.
- Gateway tests cover authenticated SSE proxying and pending-Driver rejection;
  Android `TripEventClientTest`, `RiderActiveTripEventStreamTest` and
  `DriverTripEventStreamTest` cover framing, reconnect/fallback and driver
  approval behavior.

PostgreSQL-backed behavior is covered indirectly: the production source calls
the same `CreateRideEndpoints.SnapshotAsync` and
`DriverTripEndpoints.SnapshotAsync` projections as the canonical reads.

## Caveats

- One database row read per second per open connection; a 10-minute cap bounds
  each connection but there is no per-subject or global connection cap in this
  slice.
- Changes that do not increment `statusVersion` (for example a pickup
  verification state flip before `Start`) are not pushed until a version
  change or reconnect. This is intentional per the statusVersion-only
  contract; clients still refetch canonical state on lifecycle actions.
- Driver-session validity (`DRIVER_SESSION_INVALID`) is enforced by the
  existing Driver command endpoints through the external Driver authority.
  This read stream checks role plus current Trip assignment; no Driver
  authority call is made per poll.
- A database failure mid-stream aborts the connection; the client reconnects
  and performs a fresh canonical read. SSE is a hint/refresh channel, never
  correctness authority.
- Android currently shares a 10-second OkHttp read timeout, shorter than the
  15-second heartbeat; an idle stream may reconnect before the first heartbeat.
  The ViewModel backoff recovers, but a dedicated SSE timeout is still pending
  (`P1-7` in `docs/PRE-DEMO-AUDIT.md`).

## Rider map current driver location

`GET /rides/{tripId}/driver-location` (`Rider`) is a point-in-time map read
alongside the stream. Trip requires ownership plus an active, assigned Trip,
then calls Driver's service-only `GET /internal/driver/{driverId}/location`
(`TripService`). Responses share `{driverId, latitude, longitude, capturedAt,
accuracyMeters, status}`; a missing assignment or location is
`404 DRIVER_LOCATION_UNAVAILABLE`, never a default coordinate. Foreign or
missing Trip is `404 ACTIVE_TRIP_NOT_FOUND`.

## Rider active-trip driver profile

`GET /rides/{tripId}/driver-profile` (`Rider`) uses the same ownership plus
active/assigned gate, then calls Driver's `GET /internal/driver/{driverId}/profile`
(`TripService`). It returns `{driverId, displayName, vehicleModel,
vehicleColor, vehiclePlate, ratingAverage, ratingCount}`. Profile columns are
nullable and ratings come only from Trip-owned `trip_ratings` rows; with no
ratings `ratingAverage` is `null` and `ratingCount` is `0`. A missing
assignment/profile is `404 DRIVER_PROFILE_UNAVAILABLE`; foreign or missing
Trip stays `404 ACTIVE_TRIP_NOT_FOUND`. Seed local demo values with
`scripts/demo/seed-driver-profile.ps1 -DriverId <id>` plus any optional
`-DisplayName/-VehicleModel/-VehicleColor/-VehiclePlate`.
