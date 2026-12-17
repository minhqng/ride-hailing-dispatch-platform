# Matching service

Finds a Driver for each trip round. Owns matching rounds, stages and attempts,
candidate ranking and the Rider-facing nearby-drivers read model.

- **Database:** `matching_db` (role `matching_app`).
- **Redis:** reads the Driver-owned `driver:candidates` GEO set; never writes it.
- **Dependencies:** BuildingBlocks; Trip and Driver over authenticated HTTP;
  RabbitMQ.

## Flow

1. `MatchingIntakeWorker` consumes Trip's `RideRequested` (queue
   `matching.intake.v1`) and records one round per trip round.
2. `MatchingExecutionWorker` runs the stages. Each stage reads candidates from
   Redis GEO (AVAILABLE, location ≤ 60 s old, matching vehicle type), ranks them
   deterministically, asks Trip for permission to offer (`CandidateStartAuthority`)
   and reserves the Driver through Driver (`DriverReservationAuthority`).
3. A stage advances only after all its attempts have an outcome. A lost reply is
   stored as `UNKNOWN` and reconciled with the same Driver/Trip/reservation ids;
   it is never treated as a rejection.
4. When every stage is exhausted the round ends `NO_DRIVER` and a
   `MatchingFailed` event is written to the outbox in the same transaction; the
   outbox worker publishes it and Trip marks the trip `MATCH_FAILED`.
5. `MatchingCancellationWorker` (`matching.cancellation.v1`) stops a round when
   the Rider cancels.

Default stages (`Matching:Progressive`): 3 km / 5 candidates, 10 km / 10,
25 km / 20. The wide radii suit a two-device demo across districts; a dense
city deployment would use smaller ones.

## Ride Rescue

With `Matching:ReplacementAuthority:Enabled=true`, `MatchingReplacementWorker`
consumes Trip's replacement command (`matching.commands.v1`). It admits round
N+1 only after Trip's authority endpoint grants it and Driver confirms that the
old reservation was released. Trip's `ReplacementTransport:Enabled` must be on
as well; enable the Matching consumer first and disable it first.

## Nearby drivers

`GET /nearby-drivers` (Rider): 250 m grid cells with anonymous counts and
distance buckets; cells with fewer than 3 drivers are hidden; radius clamped to
200–5000 m, at most 20 cells. No driver ids, plates or raw coordinates. It is
informational only and returns `503` (not an empty list) when Redis is down.

## Configuration

| Key | Notes |
|---|---|
| `ConnectionStrings:MatchingDatabase`, `DatabaseMigrate:OnStartup` | Required for any worker |
| `Messaging:Enabled` + `Messaging:*` | Outbox publisher and cancellation consumer |
| `Matching:Ordinary:Enabled`, `PollMilliseconds` | Intake and execution workers; require the database, messaging and both authority URLs |
| `CandidateStartAuthority:*`, `DriverReservationAuthority:*` | `BaseUrl` + `BearerToken` (MatchingService token) |
| `Matching:ReplacementAuthority:Enabled`, `TripReplacementAuthority:*` | Ride Rescue consumer |
| `Matching:Progressive` | Stage radii and candidate budgets |

Startup fails when an enabled feature is missing a prerequisite. A process-local
circuit breaker opens for 10 s after five consecutive Driver authority failures.
`/dev/matching/diagnostics/{tripId}/{round}` is available in Development only.

Tests: `backend/tests/Matching.Tests`, `backend/tests/DriverMatching.Integration`.
