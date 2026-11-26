# Redis as a derived read model (B-W15-04)

Source: `backend/src/Services/Driver/Infrastructure/DriverProjectionUpdater.cs`,
`backend/src/Services/Matching/Infrastructure/CandidateDiscoveryAdapter.cs`,
`backend/src/Services/Driver/Domain/DriverProjection.cs`.

## 1. Split of responsibilities

```text
Redis GEO + projection hashes = candidate/location DISCOVERY (derived, stale-able)
PostgreSQL Driver row        = authoritative status/reservation/version
PostgreSQL attempt ledger    = Matching's claimed/unknown/reserved state
Trip row                     = current assignment
```

Redis is never consulted to decide whether a Driver is reserved, who won, or
what the current Trip assignment is. It cannot be: the projection updater only
accepts authority-produced `(status, aggregateVersion, location sample)` inputs
and never generates versions or domain transitions; a Redis outage returns
`Degraded` and leaves authoritative semantics untouched.

## 2. Projection content and write guards

`DriverProjectionUpdater` loads a Lua function library (never overwriting an
incompatible existing library) and applies a state/location update keyed by
Driver. `ProjectionGuard` rejects stale writes:

- state is applied only when the incoming authoritative version is newer than
  the stored projection version; equal/replayed versions are ignored as stale;
- location is applied only when its session/sequence/timestamp ordering is
  newer; duplicate or out-of-order samples are ignored;
- a stale AVAILABLE update cannot resurrect GEO presence after a newer RESERVED
  transition;
- a Redis timeout is reported as Degraded (unknown side effect), not success.

These guards bound projection churn; they do not make Redis consistent with
PostgreSQL. Rebuild is always possible from authority, and Redis is never a
write authority for Driver state.

## 3. Discovery is advisory and revalidated

`CandidateDiscoveryAdapter` performs a bounded, closest-first `GEOSEARCH`
(`COUNT = MaxDiscoveryScan`, never `ANY`) and then reads each member's
projection hash. The GEO selection and hash reads are explicitly **not one
atomic snapshot**: the projection can change between calls. Therefore:

- an incomplete/failed scan is an unavailable dependency, never an empty
  candidate set;
- projection status must be AVAILABLE and location must satisfy the policy
  freshness threshold; stale/expired candidates are excluded and counted;
- eligibility (status, capability, duplicate driver) is applied before ranking;
- rank is deterministic (distance, then DriverId ordinal);
- **every candidate is revalidated against Driver authority at reserve time**;
  a projection that says AVAILABLE cannot win a reservation if PostgreSQL says
  otherwise.

Thus a stale marker can waste an attempt or reduce efficiency, but cannot
create an unsafe assignment: the reservation winner is decided by the Driver
row/version guard.

## 4. Failure behavior

- Redis unavailable: discovery fails closed for that pass; Matching does not
  reinterpret it as "no drivers". The authoritative round/attempt state remains
  intact and recovery/retry policy applies.
- Redis stale or reordered: projection guards ignore the update; discovery may
  omit/include a candidate briefly, but authority revalidation fences it.
- Process restart: the projection is rebuilt from Driver authority; Matching's
  durable ledger and Trip assignment are unaffected.

## 5. Non-claims

- Redis is not strongly consistent with PostgreSQL, and this design does not
  try to make it so.
- No Redlock/Redis lock is used for reservation correctness; the PostgreSQL
  row lock plus guarded write is the correctness mechanism.
- Location freshness bounds are policy configuration, not a safety proof for
  arbitrary production latencies.
