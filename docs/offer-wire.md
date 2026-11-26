# Driver current-offer wire (leader/offer-wire)

Status: implementation contract for this branch. It is the minimal shape that
fits the existing authorities in `docs/01` §6.6-6.7 and `docs/02` §10.5.

## Endpoints

All routes are Driver-authenticated mobile routes through the Gateway.

### `GET /driver-offers/current`

Owner: **Trip** (workflow projection). Trip reads Driver's authoritative
`RESERVED` assignment through the existing internal
`GET /internal/driver/{driverId}/assignment` contract; it never writes Driver
state. Driver's assignment now exposes its immutable `reservedAt` from
`driver_reservation_history`.

Response `200`:

```json
{
  "outcome": "CURRENT | NONE | EXPIRED",
  "offer": {
    "tripId": "uuid",
    "reservationId": "uuid",
    "matchingRound": 0,
    "driverVersion": 4,
    "correlationId": "offer:<reservationId>",
    "expiresAt": "2026-11-26T10:00:30Z",
    "state": "CURRENT | EXPIRED"
  },
  "serverTime": "2026-11-26T10:00:00Z"
}
```

`offer` is present only while Driver is `RESERVED` **and** the Trip row is
`DRIVER_RESERVED` with the exact `(driverId, reservationId, matchingRound)`.
`NONE` is a confirmed absence. A dependency/session failure is `503`/`403`;
it is never reported as `NONE`.

`expiresAt = Driver.reservedAt + DriverOffer:TtlSeconds` (default 30 s,
bounded 1-300 s). The host clock decides expiry. The Android countdown is
presentation only.

### `POST /rides/{tripId}/reject`

Owner: **Trip** for the workflow outcome; **Driver** for the reservation.

Request:

```json
{
  "reservationId": "uuid",
  "matchingRound": 0,
  "expectedVersion": 4,
  "correlationId": "offer:<reservationId>",
  "reason": "REJECTED | EXPIRED"
}
```

Server sequence:

1. Authenticate Driver and verify the current Driver session against the
   assignment.
2. Require Driver's exact current `RESERVED(tripId, reservationId, round,
   version)`.
3. Require Trip's exact current `DRIVER_RESERVED` assignment and round.
4. For `EXPIRED`, require `serverNow >= Driver.reservedAt + TTL`; otherwise
   `409 OFFER_NOT_EXPIRED`. A `REJECTED` request that arrives after the
   server deadline is recorded as an **expiry**, not a fresh rejection.
5. Durably add the exact `ReleaseReservation` cleanup obligation.
6. Call Driver's guarded internal release with the exact
   `(driverId, tripId, reservationId, round, expectedVersion)` and reason
   `rejected`/`expired`. Driver is still the only writer of reservation state.
7. After conclusive `Applied`/`Replay`, mark the obligation confirmed and have
   Trip conclude the pre-acceptance release (ordinary: open round + 1 and stage
   `RideRequested`; rescue-origin: `CANCELLED(RESCUE_NO_DRIVER)`), then persist
   with the Trip OCC guard.

Responses:

- `200 {"outcome":"Rejected"|"Expired"|"AlreadyResolved","statusVersion":N}`
- `409 STALE_OFFER` - a newer/foreign/absent assignment; refresh.
- `409 OFFER_NOT_EXPIRED` - client requested expiry too early.
- `503 UNKNOWN_OUTCOME` - the durable obligation remains; reconcile/retry.
- `403 DRIVER_SESSION_INVALID`, `401 UNAUTHENTICATED`.

Accept is independently guarded: `AcceptDriverTripService` compares the
authoritative `reservedAt + DriverOffer:TtlSeconds` with the host clock before
its only write and returns `409 Conflict` when expired. An expired offer can
never be accepted by replaying Accept.

## Android slice

- `DriverOfferDto` / `CurrentDriverOfferResponseDto` / reject DTOs mirror the wire.
- `RealDriverOfferRepository` implements `DriverOfferRepository`,
  `DriverAcceptContextRepository`, and `DriverOfferAuthority`:
  - `currentOffer()` returns a typed `Current` / `Expired` / `None` query.
  - `currentContext()` returns exactly the context from a fresh server query
    (trip, reservation, round, driver version, server-issued correlation,
    current durable Driver session).
  - `reject()` / `expire()` submit the server request and map only explicit
    server outcomes; transport ambiguity is `Unavailable`, never local success.
- Existing `FixtureDriverOfferRepository` and
  `UnavailableDriverOfferRepository` are unchanged and remain the debug-fixture
  and fail-closed fallbacks.

## Parent wiring (not changed here)

`DataModule.kt` and `AppContainer.kt` are intentionally untouched.

Required in `DataModule.createDriverOfferRepository`:

```kotlin
fun createDriverOfferRepository(
    config: TransportConfig,
    sessionProvider: SessionProvider,
    store: DriverLifecycleSessionStore,
    credentials: RequestCredentialProvider = NoOpRequestCredentialProvider()
): DriverOfferRepository {
    if (config.isDebug && config.useFixtures) return FixtureDriverOfferRepository()
    if (release / no production transport) return UnavailableDriverOfferRepository()
    val client = HttpClientFactory.createOkHttpClient(config)
    val api = HttpClientFactory.createRetrofit(config, client).create(DriverApiService::class.java)
    return RealDriverOfferRepository(
        api = api,
        authority = LifecycleDriverAcceptAuthority(sessionProvider, store, credentials),
        sessions = LifecycleDriverOfferSessionSource(store)
    )
}
```

Required in `AppContainerImpl`:

```kotlin
override val driverOfferRepository = DataModule.createDriverOfferRepository(
    transportConfig, sessionProvider, driverLifecycleSessionStore
)
override val driverAcceptContextRepository =
    driverOfferRepository as DriverAcceptContextRepository
// expose the same instance as DriverOfferAuthority for reject/expiry UI
```

The existing `DriverOfferViewModel` already accepts
`acceptContextRepository`; pass the same cast instance. A reject/expiry action
needs a small UI/state addition that calls `DriverOfferAuthority.reject/expire`;
no local timer may call either method as an expiry decision - it may only
request server expiry when the displayed deadline passes, and the server may
answer `OFFER_NOT_EXPIRED`.

## Open decisions

1. **Abandoned-offer sweeper.** Lazy expiry remains on query/reject/Accept.
   Additively, Trip's `DriverOfferExpirySweeper` polls bounded batches of
   `DRIVER_RESERVED` rows, reads Driver's exact authoritative assignment, and
   concludes only when Driver is still `RESERVED` for the same
   `(driverId, reservationId, round)` with an authoritative `reservedAt` at or
   past the shared deadline. It then runs the same durable
   `ReleaseReservation` obligation, guarded Driver release (`expired`), and
   Trip pre-acceptance release/rematch (or `CANCELLED(RESCUE_NO_DRIVER)`) as an
   explicit `EXPIRED` reject. It is idempotent through the obligation identity,
   Driver's operation replay, and Trip's `AlreadyResolved` decision; failures
   skip and retry the exact offer, never evict locally. The sweeper starts when
   `ConnectionStrings:TripDatabase` and `DriverAuthority:BaseUrl/BearerToken`
   are configured; `DriverOfferSweeper:Enabled=false` disables it, while an
   explicit `true` without those prerequisites fails startup.
   `DriverOfferSweeper:PollIntervalSeconds` (default 5) and `BatchSize`
   (default 20) bound each cycle. The sweeper does not require a Driver session:
   its authority is the exact reservation plus the server deadline, not a
   mobile caller.
2. **Single shared TTL.** Trip and Driver resolve the same
   `DriverOffer:TtlSeconds` through `RideHailing.Messaging.DriverOfferTtl`
   (default 30, inclusive 1..300). Both hosts validate it at startup; absent
   keeps the default, while a malformed or out-of-range value fails deployment
   instead of silently diverging. Trip's query/Reject and Driver's Accept read
   the same resolved policy, so a deployment must still configure the identical
   value on both services (for example via the same environment variable).
3. **Correlation shape.** `offer:<reservationId>` is server-issued, stable per
   reservation generation and not an authority. If A/C require a UUID
   correlation or a Matching-issued lineage, replace this one function.
4. **Reject reason in Driver outbox.** Driver's internal release body now
   carries an optional `releaseReason`; absent keeps the legacy `cancelled`
   value. The public mobile route never supplies a free-form reason beyond
   `REJECTED`/`EXPIRED`.
