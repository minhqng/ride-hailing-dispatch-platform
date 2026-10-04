# B-W03 — Blocked real-dependency harness (needs owner C)

> Parents: `05B §7`, `03 §8.1-8.2`, `04 W3`. Status: BLOCKED, not silently dropped.

## Blocked

* B-W03-03 PostgreSQL primitives (`conditional update` + `unique/partial unique`):
  needs `Testcontainers.PostgreSQL` in `backend/Directory.Packages.props` (owner C).
  Placeholder: `backend/tests/Driver.Tests/PostgresBoundaryTests.cs` (`Skip`).
* B-W03-04 Redis primitives (`GEOADD/GEOSEARCH/metadata/cleanup`):
  needs `Testcontainers.Redis` (owner C).
  Placeholder: `backend/tests/Matching.Tests/RedisBoundaryTests.cs` (`Skip`).
* DB migrations + role negative test (`03 §8.2`: fresh DB, constraints exist,
  `matching_app` cannot write `driver_db`): needs Npgsql/EF packages + C infra.
  Current boundary tests only check connection-string strings (weak).

## Required from C

1. Approve/add Testcontainers packages pinned to runtime
   (`postgres:18.6`, `redis:8.10.2` per `compose.yaml`).
2. Confirm migration framework choice (EF Core / plain SQL).
3. Confirm `compose.yaml` DB env wiring for driver/matching services.

## B exit actually met

* Boundary + seed + contracts + health green: DONE.
* `Driver/Matching DB migrate` + `Redis GEO smoke` on real deps: BLOCKED.
