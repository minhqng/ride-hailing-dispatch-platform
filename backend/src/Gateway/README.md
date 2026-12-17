# Gateway

Public API edge. Validates the JWT, checks the role, forwards the request to
the owning service and streams Server-Sent Events. Holds no business data and
no database.

## Routes

| Path | Target | Access |
|---|---|---|
| `/auth/**` | Identity | Public |
| `/notifications/**` | Notification | Authenticated |
| `/rides/**` | Trip | Rider or Driver (Trip checks ownership) |
| `/driver/rides/**`, `/driver-offers/current` | Trip | Approved Driver |
| `/driver/earnings/{summary,daily,trips}`, `/driver/rating-summary` | Trip | Driver |
| `/driver/**` (everything else) | Driver | Driver |
| `/quotes`, `/membership/me`, `/pricing/tiers` | Trip | Rider |
| `/nearby-drivers` | Matching | Rider |
| `/sandbox/**` | Trip | Public (checkout page and HMAC-signed IPN) |
| `GET /rides/{id}/events`, `GET /driver/rides/{id}/events` | Trip (SSE) | Rider or Driver |
| `POST /routing/{route,sources_to_targets,trace_route}` | Valhalla | Rider or Driver |

Literal routes win over the `/driver/{**path}` catch-all. Internal service APIs
(`/internal/**`) are never exposed.

## Forwarding

- `Authorization`, idempotency, correlation and trace headers are forwarded;
  client identity headers are not trusted. The original `Host` header is kept so
  Trip can build absolute links (sandbox checkout URL) for the public host.
- Normal requests have a 10 s deadline. A transport failure before a response
  becomes `503` with `RECONCILE_EXISTING`, so clients refetch state instead of
  blindly retrying.
- SSE responses are unbuffered and flushed per chunk (`X-Accel-Buffering: no`);
  an idle stream closes after `Gateway:EventStreamIdleTimeoutSeconds` (default
  600). `Last-Event-ID` is forwarded.
- Request bodies, tokens and event payloads are never logged.

## Routing proxy (Valhalla)

- Bodies up to 64 KiB; `Authorization` is not sent to Valhalla.
- 2xx/4xx pass through unchanged. Upstream 5xx, transport errors and timeouts
  map to `503 ROUTING_UPSTREAM_ERROR`, `503 ROUTING_UNAVAILABLE`,
  `504 ROUTING_TIMEOUT`; a missing base URL gives `503 ROUTING_NOT_CONFIGURED`.
- Deadline `Routing:TimeoutSeconds` (default 7 s).
- Successful `/route` and `/sources_to_targets` responses are cached in memory
  (key = canonical request JSON with coordinates rounded to 6 decimals): 5 min,
  256 entries, 32 MiB. Tune with `Routing:Cache:TtlSeconds`, `MaxEntries`,
  `MaxBytes`.

## Configuration

| Key | Notes |
|---|---|
| `Authentication:Issuer/Audience/SigningKey` | Same values as Identity |
| `Services:TripBaseUrl`, `DriverBaseUrl`, `IdentityBaseUrl`, `NotificationBaseUrl`, `MatchingBaseUrl` | Missing target returns `503 DEPENDENCY_UNAVAILABLE` |
| `Routing:ValhallaBaseUrl` | Default `http://127.0.0.1:8002`; compose uses `http://valhalla:8002` (`VALHALLA_BASE_URL`) |

Upstream URLs must be HTTPS outside Development. The Gateway does not rate
limit; Identity and Trip enforce their own limits, and Caddy terminates TLS in
production.

Tests: `backend/tests/Gateway.Tests`.
