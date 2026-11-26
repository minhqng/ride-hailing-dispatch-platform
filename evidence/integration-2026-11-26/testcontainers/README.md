# Testcontainers / Docker backend test evidence — 2026-11-26

Worktree: `C:\Users\leanh\AppData\Local\Temp\opencode\leader-docker-tests`
Branch: `ci/testcontainers-evidence`
HEAD: `8ec11bd1dfd5e65efb80710b07664611e94419df` (`docs: finalize v1.1.0 release package and demo overlay`)

Scope: run the requested container-backed .NET test projects sequentially, one at a time.
No application or test code was edited. No commit or push was made. Only this evidence
directory was added (`git status` shows only `evidence/integration-2026-11-26/testcontainers/`).

## Environment

| Item | Value |
|---|---|
| Date | 2026-11-26 (local +07:00) |
| Host OS | Windows 10.0.26200 (win-x64) |
| .NET SDK | 10.0.100 |
| .NET runtime used by tests | 10.0.8 |
| Docker client | 29.10.1 (API 1.51, downgraded from 1.57) |
| Docker server | 28.3.3, linux/amd64, Alpine 3.22, kernel 6.6.87.2-microsoft-standard-WSL2 |
| Docker context | `wsl-codexdocker` → `tcp://127.0.0.1:2375` |
| Testcontainers packages | Testcontainers.PostgreSql/Redis 4.15.0, Testcontainers.RabbitMq 4.11.0; Ryuk 0.14.0 |
| Docker VM memory | 7,978,827,776 bytes (~7.98 GB) |
| Host free RAM at start | ~0.8 GB (tight); one project at a time, builds used `-m:1` |

### Docker endpoint resolution

- `docker version`, `docker info`, `docker context inspect` succeeded.
- `docker run --rm hello-world` succeeded (exit 0), proving image pull/run and daemon reachability.
- `Test-Path \\.\pipe\docker_engine` returned `False`; the Windows named pipe was not available.
- The WSL context endpoint `tcp://127.0.0.1:2375` is reachable from Windows .NET.
- `DOCKER_HOST=tcp://127.0.0.1:2375` was set explicitly for every test run. This is the
  endpoint that worked; no npipe fallback was needed or possible.
- Testcontainers pulled `testcontainers/ryuk:0.14.0` on first use. Ryuk and all test
  containers were gone after the runs (verified with `docker ps -a`); the pre-existing
  `ride-hailing-mobile-integration-*` stack was left untouched.

## Commands

PowerShell, from the worktree root:

```powershell
$env:DOCKER_HOST='tcp://127.0.0.1:2375'
dotnet test backend\tests\Driver.Tests\Driver.Tests.csproj -c Release -m:1 `
  --logger "trx;LogFileName=driver-tests.trx" `
  --results-directory "<evidence>\raw"
```

The same form was used for the other five projects (see `commands.txt` for all exact
commands). Console output was also tee'd to `raw/<name>.log`.

## Results

| # | Project | Containers started by fixtures | Passed | Failed | Skipped | Total | Test duration | Wall time | Outcome |
|---|---|---|---:|---:|---:|---:|---:|---:|---|
| 1 | `backend\tests\Driver.Tests` | PostgreSQL 18.6 (`max_connections=300`), Redis 8.10.2 | 387 | 0 | 0 | 387 | 3m 04s | 3m 26s | Passed |
| 2 | `backend\tests\Matching.Tests` | PostgreSQL 18.6, Redis 8.10.2 | 389 | 0 | 0 | 389 | 58s | 1m 06s | Passed |
| 3 | `backend\tests\DriverMatching.Integration` | PostgreSQL 18.6 (shared and per-class containers), Redis 8.10.2 | 166 | 9 | 0 | 175 | 1m 20s | 1m 30s | Failed (host-OS only) |
| 4 | `backend\tests\Payment.Tests` | PostgreSQL 18.6, RabbitMQ 4.3.6-management | 114 | 0 | 0 | 114 | 1m 50s | 1m 57s | Passed |
| 5 | `backend\tests\Notification.Tests` | PostgreSQL 18.6, RabbitMQ 4.3.6-management | 38 | 0 | 0 | 38 | 36s | 42s | Passed |
| 6 | `backend\src\BuildingBlocks\Messaging.Tests` | PostgreSQL 18.6, RabbitMQ 4.3.6-management | 74 | 0 | 0 | 74 | 2m 50s | 2m 55s | Passed |
| | **Total** | | **1168** | **9** | **0** | **1177** | | **~11m 37s** | |

All suites reported `Skipped: 0`; the passed tests therefore actually executed their
fixtures rather than being skipped for lack of Docker.

### DriverMatching.Integration failure

All 9 failures are in `DriverMatching.Integration.DriverChildProcessTests` and have the
same first error:

```
System.ComponentModel.Win32Exception : An error occurred trying to start process '/bin/sh'
with working directory '...\DriverMatching.Integration\bin\Release\net10.0'.
The system cannot find the file specified.
```

These tests spawn `/bin/sh` child processes to exercise process/session cleanup; `/bin/sh`
does not exist on a Windows host. This is a host-OS test-harness assumption, not a
Testcontainers or Docker failure. The remaining 166 tests in that project, including the
container-backed matching/relay/reservation tests, passed. Because the failure was
understood and confined to one non-container test class, the independent projects were
continued as instructed.

## What this evidence proves

- The `wsl-codexdocker` daemon is reachable from Windows .NET at `tcp://127.0.0.1:2375`.
- Testcontainers 4.15.0 successfully started and disposed real PostgreSQL 18.6, Redis
  8.10.2, and RabbitMQ 4.3.6-management containers for the six projects above.
- 1,168 of 1,177 executed tests passed against those real services; 9 failed only because
  the host is Windows and the test class invokes `/bin/sh`.

## What this evidence does NOT prove

- It does not validate Docker Compose, production images, deployment, or the full backend
  test suite. Suites such as Gateway, Identity, Trip, Security, Observability and the
  mobile/Android projects were outside this task and were not run here.
- It does not prove the 9 `DriverChildProcessTests` pass; they were not made to pass on
  this Windows host and no code was changed.
- No performance or capacity claims beyond these test runs.

## Blockers / limitations

- No Docker blocker was encountered.
- Host free RAM was low (~0.8 GB initially, ~2.7 GB later). This was managed by running
  one project at a time with `-m:1`; no out-of-memory failures occurred.
- `/bin/sh` is unavailable on Windows, causing the 9 failures described above.

## Artifacts

- `commands.txt` — exact preflight and test commands.
- `docker-version.txt`, `docker-info.txt`, `docker-context.json`, `docker-images.txt`,
  `docker-ps-after.txt`, `dotnet-version.txt` — environment snapshots.
- `raw/*.trx` — full VSTest TRX results for all six projects.
- `raw/*.log` — console output (build warnings and the DriverMatching failure details).
