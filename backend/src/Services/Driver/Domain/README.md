# Driver Domain (W04 implemented)

Implemented pure domain (B-W04-01..04):
`DriverStatus`, `DriverAggregate` (guards + version, no DB/OCC),
`LocationSample/Validator/Dedup`, `DriverProjection` metadata + `ProjectionGuard`.

Deferred: DB OCC/fencing (W06/W07), UNKNOWN reconcile (W07), ranking (W05).
