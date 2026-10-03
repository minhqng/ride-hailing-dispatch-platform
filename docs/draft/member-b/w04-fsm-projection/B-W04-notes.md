# B-W04 — Notes (blocked + mobile)

## Blocked (needs owner C)

* Real Redis Function execution + GEO roundtrip on Testcontainers:
  needs Redis client package in `Directory.Packages.props`.
  Covered pure here: `ProjectionGuardTests`, `RedisProjectionFunction.Script`.
* Driver DB persistence/OCC: arrives W06. W04 `DriverAggregate` is pure domain only.

## B-W04-M01 review checklist for D

* Online status vs authoritative state mapping sufficient?
* Location accept/reject contract sufficient for FGS adapter?
* Server owns expiry; local countdown presentation only (RHI-021).
* Recovery = refetch canonical Driver/Trip (no local authority).

## B-W04-M02

* `LiveMapDriverContract` = projection only; assignment only from Trip snapshot.
