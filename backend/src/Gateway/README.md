# Gateway

Authority: authenticated API edge and correlation; no business aggregate.

Database: None.

Dependencies: BuildingBlocks only; never another deployable service.

Owner: C. [Mobile routes](MobileAuthorityRoutes.cs) forward `/rides` and `/driver/rides` to
Trip and other `/driver` mobile routes to Driver. Internal service APIs are not proxied.
The edge validates the existing JWT mechanism, permits Rider/Driver roles, forwards the
original Authorization and idempotency/correlation headers, and leaves resource ownership
to the backend. Client identity headers are not forwarded as authority.

## Routing (Valhalla)

[Routing routes](RoutingRoutes.cs) expose Valhalla behind the same Rider/Driver identity
gate as the mobile routes. Android must stop calling `:8002` directly; that wiring is still
pending. All three endpoints are `POST`, require a rider/driver bearer token (policy
`RoutingClient`; anonymous requests get 401, other roles 403), and accept the normal
Valhalla JSON body. `Authorization` is not forwarded to Valhalla.

| Gateway endpoint | Valhalla action |
| --- | --- |
| `/routing/route` | `POST /route` |
| `/routing/sources_to_targets` | `POST /sources_to_targets` |
| `/routing/trace_route` | `POST /trace_route` |

Request bodies are capped at 64 KiB. Upstream 2xx and 4xx responses pass through
byte-for-byte with their status and content type. 5xx, transport errors and deadlines
collapse to `{ code, message, retryDirective, correlationId }`:

- `503 ROUTING_UPSTREAM_ERROR` — Valhalla returned 5xx (body is not exposed).
- `503 ROUTING_UNAVAILABLE` — connection/DNS/transport failure.
- `504 ROUTING_TIMEOUT` — the per-request deadline expired.
- `503 ROUTING_NOT_CONFIGURED` — base URL missing or not allowed.
- `413 PAYLOAD_TOO_LARGE` — body over 64 KiB.

The deadline is 7 s (`Routing:TimeoutSeconds`, clamped 0.05–8) and covers the whole
upstream exchange. The Valhalla client has `AllowAutoRedirect = false` and no independent
timeout. Tokens, bodies and headers are never logged.

### Cache

Only successful (`2xx`) `/route` and `/sources_to_targets` responses are cached;
`trace_route` is never cached. The key is SHA-256 over canonical request JSON: object
properties sorted, `costing` trimmed/lower-cased, coordinates rounded to six decimal places
(~0.11 m), array order preserved. Additional options that change the answer (units,
language, date_time, costing options, etc.) are part of the key, so differing options miss.
Invalid JSON, oversized bodies and requests without a valid coordinate/costing shape are
forwarded uncached. Entries live 5 minutes, the cache holds at most 256 entries and 32 MiB
(LRU eviction; a single response over 512 KiB is not stored). These are process-local and
lost on restart. Overrides: `Routing:Cache:TtlSeconds`, `Routing:Cache:MaxEntries`,
`Routing:Cache:MaxBytes`.

## Configuration

Configure `Authentication:Issuer`, `Authentication:Audience`, `Authentication:SigningKey`,
`Services:TripBaseUrl`, `Services:DriverBaseUrl` and `Routing:ValhallaBaseUrl` from approved
deployment configuration. `Routing:ValhallaBaseUrl` defaults to
`http://127.0.0.1:8002`; compose sets `http://valhalla:8002` (override with
`VALHALLA_BASE_URL`). No Identity issuance or credential fallback is provided. Backend and
Valhalla URLs require HTTPS in Production (plain HTTP is accepted only in Development, for
the local container); user info, query strings and fragments are rejected. Disable
redirects. Valhalla is not started by the base compose stack or the integration overlay.

Request/response bodies stream with a bounded transport deadline; lost outcomes require
canonical reconciliation. Health/info behavior is retained. A proxy framework, external
TLS termination, private Valhalla ingress and edge rate limiting remain separate production
prerequisites; this code does not implement rate limiting.
