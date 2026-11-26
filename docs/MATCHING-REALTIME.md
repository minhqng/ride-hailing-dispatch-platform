# Matching nearby-driver read model and realtime invalidation

> Status: implemented nearby read slice; SSE invalidation deliberately deferred.
> Owner: Matching. No Trip, Driver, Android, Notification, Payment, or Identity
> change is part of this slice.

## 1. `GET /nearby-drivers`

Rider-authenticated, privacy-limited projection of the existing Matching-owned
Redis GEO projection (`driver:candidates` + `driver:projection:{id}`).

| Query | Rule |
|---|---|
| `lat`, `lon` | required, finite, lat `[-90, 90]`, lon `[-180, 180]`; invalid values return `400 INVALID_NEARBY_QUERY` |
| `radiusMeters` | optional, default `1000`, clamped to `[200, 5000]`; non-positive/non-numeric is rejected |
| `maxResults` | optional, default `8`, clamped to `[1, 20]`; non-numeric is rejected |

Only drivers whose derived projection is `AVAILABLE` and whose location is fresh
under the same 60-second eligibility rule used by matching are aggregated.
Discovery is one closest-first `GEOSEARCH` bounded to 200 members; metadata
reads are bounded batches. Redis failure returns `503
DEPENDENCY_UNAVAILABLE`, never an empty world.

### Privacy rule

The response is **not a driver-location feed**:

- Exact coordinates and driver ids are consumed server-side only for one
  aggregation pass and are never serialized.
- Positions are aggregated into a fixed **250 m grid**. Each returned cell
  contains only the cell centroid, an anonymous count, and a distance bucket.
- Cells with fewer than **three** eligible drivers are suppressed
  (k-anonymity), so an individual driver cannot be singled out or tracked.
- The response never contains driver ids, plates, reservation ids, trip ids,
  device/session ids, or raw coordinates.
- The total is exposed only as an anonymous bucket: `0`, `fewer-than-3`,
  `3-5`, `6-10`, `11-20`, `21-50`, `51+`.
- At most `maxResults` cells are returned; `truncated: true` means more
  eligible cells exist.
- `Cache-Control: no-store` and `X-Projection: coarse-cells-v1` are set.

The projection is advisory read-model evidence only. It cannot assign a
driver, prove availability, or replace Driver authority (RHI-007). A client
must not treat a cell as a reservation.

### Response shape

```json
{
  "asOf": "2026-11-27T10:00:00.0000000Z",
  "radiusMeters": 1000,
  "quantizationMeters": 250,
  "minimumCellCount": 3,
  "countBucket": "3-5",
  "cells": [
    { "cellId": "c4792_46741", "latitude": 10.76312, "longitude": 106.68187,
      "count": 4, "distanceBucket": "0-250m" }
  ],
  "truncated": false,
  "hintOnly": true,
  "projection": "coarse-cells-v1"
}
```

### Gateway mapping

`Gateway/MobileAuthorityRoutes.cs` maps `GET /nearby-drivers` to the Matching
service, requires an authenticated subject with the `Rider` role, and rejects
Driver tokens. The Matching host enforces the same `Rider` policy again, so the
Gateway is not the only authorization boundary. Forwarding requires
`Services:MatchingBaseUrl`; `compose.integration.yaml` sets
`http://matching:8080` and provisions the same integration signing settings on
Matching that the Gateway uses.

## 2. Realtime invalidation: SSE deferred in this slice

No SSE endpoint is added, and no `/rides/{tripId}/events` Gateway route is
mapped. This is a deliberate refusal to ship an unsafe hint, not an oversight.

Reasons:

1. **Ownership cannot be proven in Matching.** Matching persistence stores
   `tripId`, `matchingRound`, and attempted driver ids, but no Rider identity
   and no authoritative record that a given Driver is currently participating
   in the trip. Authorizing subscription on "a round exists for this trip"
   would leak trip existence and allow any authenticated user to watch another
   user's trip. Deriving Rider ownership requires Trip data or a Trip-issued
   subscription ticket; confirming current Driver participation requires an
   authoritative Trip/assignment check. Both are outside this slice's
   ownership boundary.
2. **Gateway streaming is not in scope.** The existing mobile forwarder has a
   fixed 10-second deadline and is not an SSE pass-through. An events route
   added as route-mapping only would disconnect every 10 seconds. Extending it
   to long-lived streaming is a Gateway transport change, not a route addition.
3. **No new external service or cross-service write is justified** for a hint
   that canonical polling already provides.

Until a properly authorized channel exists, FCM remains a hint and clients
poll/refetch canonical Trip state. RHL-006 and RHI-024 continue to hold: a
notification/realtime outage cannot mutate or block canonical convergence.

### Preconditions for a future SSE slice

If revisited, the endpoint (for example `GET /rides/{tripId}/events`) must:

- require a validated Rider or Driver bearer **and** prove participation
  through a Trip-issued, short-lived, trip-bound subscription ticket or an
  authoritative Trip ownership check made with the caller's identity;
- cap concurrent connections per subject and globally, reject excess with a
  bounded error, and never queue unbounded events;
- send a heartbeat comment (for example every 15 seconds) and close idle or
  expired subscriptions;
- carry only invalidation hints (`event: invalidate`, a monotonic version or
  event id), never trip state, driver identity, coordinates, tokens, or PII;
- instruct clients to refetch the canonical `/rides/{tripId}` state after any
  event; an event is never treated as truth;
- be verified for framing, heartbeat, authorization, ownership, connection
  bounds, and disconnect cleanup before exposure through the Gateway.

## 3. Verification

`backend/tests/Matching.Tests/NearbyDriversTests.cs` proves coordinate
validation, radius/result clamping, grid quantization, k-anonymity suppression,
distance/count buckets, result caps, truncation propagation, determinism, and
absence of driver ids/plates in the serialized payload.

`backend/tests/Matching.Tests/NearbyDriversEndpointTests.cs` proves 401 without
a token, 403 for a Driver token, 200 with a Rider token, `400` for invalid
coordinates without touching the source, `503` on dependency failure, and the
privacy-limited wire shape. These are unit/host tests with an in-memory source;
no Docker is required and no existing dispatch/reservation test is changed.
