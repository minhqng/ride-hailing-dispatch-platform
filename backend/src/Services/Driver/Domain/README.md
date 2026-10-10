# Driver Domain (W04 implemented)

Implemented pure domain (B-W04-01..04):
`DriverStatus`, `DriverAggregate` (guards + version, no DB/OCC),
`LocationSample/Validator/Dedup`, `DriverProjection` metadata + `ProjectionGuard`.

Executable derived projection (B-W04-05..07):
`RedisProjectionFunction` (real `driver_projection_v1` function library,
version/freshness guard + metadata/GEO mutation, loaded via FUNCTION LOAD,
invoked via FCALL) and `DriverProjectionUpdater` (input validation, load
lifecycle, Applied/IgnoredAsStale/Degraded mapping). Redis stays derived-only.

Deferred: DB OCC/fencing (W06/W07), UNKNOWN reconcile (W07), ranking (W05).
