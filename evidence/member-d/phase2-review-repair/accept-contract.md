# Server Accept contract (executable source, repaired revision)

Sources inspected unchanged at this revision:

- `backend/src/Services/Driver/Api/DriverRuntimeEndpoints.cs`
- `backend/src/Services/Driver/Application/AcceptDriverTripService.cs`
- `backend/src/BuildingBlocks/Messaging/DriverRuntimeContracts.cs`
- `backend/src/Gateway/MobileAuthorityRoutes.cs`

## Endpoint

| Element | Observed contract |
|---|---|
| Method / path | `POST /driver/trips/{tripId:guid}/accept`, authorization policy `Driver` |
| Body | `AcceptanceBody(Guid OperationId, Guid ReservationId, int MatchingRound, int ExpectedVersion, string CorrelationId)` |
| Reply | `DriverRuntimeResult(string Outcome, int? Version = null)` |
| Actor | authenticated subject (`RuntimeAuthentication.Subject`); a client-supplied Driver identity is never read |
| Session | `driver_session_id` claim plus parseable `driver_session_epoch`; both compared to the Driver row (`AcceptDriverTripService` lines 25–26) |
| Idempotency | prior ledger row with the same serialized command ⇒ `Replay`; same operation with a different command ⇒ `Conflict` |
| Assignment fences | reserved driver, trip, reservation, exact `ExpectedVersion`, reservation history and matching round |

## Outcomes and HTTP mapping

Mapping from `Result(...)` (lines 185–189) and `AcceptDriverTripService`:

| Outcome | HTTP | Meaning |
|---|---|---|
| `Applied` | 200 | Driver command committed; canonical Trip convergence is separate |
| `Replay` | 200 | Same operation already applied; acknowledgement, not new authority |
| `ValidationFailure` | 400 | Malformed command |
| `Unauthorized` | 403 | Subject/session/epoch mismatch |
| `NotFound` | 404 | Driver missing |
| `Conflict` | 409 | Operation reuse, reservation/version/round drift, released/started/completed history |
| `UnknownOutcome` / `DependencyUnavailable` | 503 | Uncertain result; client must reconcile, never guess |

`PreconditionFailed` (412) belongs to the shared endpoint mapper but is not returned by Accept itself.

## Gateway reachability

`MobileAuthorityRoutes.cs`: `MapMethods("/driver/{**path}", ["GET","POST"])` forwards to the configured Driver service for authenticated principals (forwarding path guard keeps the `/driver/` prefix). Therefore the route is reachable through the Gateway *if* the runtime binds the Driver service and an authenticated driver session exists.

Runtime credentials and an authenticated backend were not available in this environment; authenticated reachability is `NOT_RUN` and is not claimed.
