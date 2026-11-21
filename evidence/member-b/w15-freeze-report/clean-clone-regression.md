# B-W15-02 — Clean-clone regression

Date: 2026-11-21. Host: Windows 11, 12 logical processors, Docker Desktop
29.8.2, .NET SDK 10.0.403, JDK 21.0.12, WSL Ubuntu with .NET SDK 10.0.403.
No developer `.env`, secrets, untracked binaries or running services were used.

## 1. Procedure

```bash
git clone --no-hardlinks D:/ride-hailing-b-w15 D:/rh-w15-clean2
cd D:/rh-w15-clean2
git checkout --detach e97dbaac539dc58e902f7ca77d8b5e308788b348
git rev-parse HEAD   # exact frozen source; clean working tree

cd backend
TESTCONTAINERS_RYUK_DISABLED=true dotnet build RideHailing.Backend.slnx \
  -c Release --no-incremental -m:1
# For each project (10 total), build-enabled:
TESTCONTAINERS_RYUK_DISABLED=true dotnet test <project>.csproj -c Release \
  --logger "trx;LogFileName=<Project>.trx" --results-directory <raw>/clean-clone-final
```

The Source is W14 `caced235` plus one test-only correction `e97dbaa` (see
§3). The clone contains only committed files; build outputs are produced from
scratch.

## 2. Environment split (honest classification)

- Nine projects + most of `DriverMatching.Integration` run on the Windows host
  with native .NET and Testcontainers (real PostgreSQL/Redis/RabbitMQ).
- `DriverChildProcessTests` spawns `/bin/sh`; Windows testhost cannot execute
  it. Those 11 tests were run **additionally** under WSL Ubuntu at the same
  commit/tree, with no Docker dependency. Result: 11/11 passed. The 9 Windows
  failures from the initial run are therefore environment-only, not source
  failures.
- Instrumented Android/device tests were not run (`adb` unavailable); JVM tests
  were run in the clean clone.

## 3. Initial run at `caced235` and the one correction

The first clean clone (`D:/rh-w15-clean`, initial W14 source) produced:

- 9 `Win32Exception: /bin/sh` failures in `DriverChildProcessTests`
  (environment-only; WSL re-run 11/11 pass);
- 1 `/bin/sh`-unrelated failure:
  `NoDriverExhaustsAllStagesAndTripReachesMatchFailed` observed a
  `MatchingProgressed` outbox row still `PENDING` immediately after
  `MATCH_FAILED`.
- 2 path-selection errors in the harness script for `Messaging.Tests` and
  `Security.Tests` (projects live under `src/BuildingBlocks`, not `tests`);
  they were re-run correctly in the final campaign.

Root cause of the outbox failure: the production relay claims rows by
`MessageId` (random UUID), so the terminal `MatchingFailed` delivery can occur
before another progress row. The test asserted all progress rows `SENT`
immediately, while the sibling rematch test already uses a bounded wait for
eventual settlement. Correction `e97dbaa` adds the same bounded wait; the
`SENT` assertions are unchanged. Three independent focused reruns passed, then
the full suite was rerun from a new clean clone. No production code changed.

## 4. Final results at `e97dbaa`

Final campaign: `raw/clean-clone-final/` (per-project console logs, TRX, exit
codes; `build.log` for Release build).

| Project | Passed | Failed | Skipped | Evidence |
|---|---:|---:|---:|---|
| Driver.Tests | 380 | 0 | 0 | `Driver.Tests.trx/log` |
| Matching.Tests | 389 | 0 | 0 | `Matching.Tests.trx/log` |
| DriverMatching.Integration (Windows) | 166 | 9 env-only | 0 | `DriverMatching.Integration.trx/log` |
| DriverMatching.Integration — `DriverChildProcessTests` (WSL) | 11 | 0 | 0 | `wsl/DriverChildProcessTests-wsl.trx` |
| Trip.Tests | 386 | 0 | 0 | `Trip.Tests.trx/log` |
| Gateway.Tests | 2 | 0 | 0 | `Gateway.Tests.trx/log` |
| Identity.Tests | 2 | 0 | 0 | `Identity.Tests.trx/log` |
| Messaging.Tests | 52 | 0 | 0 | `Messaging.Tests.trx/log` |
| Notification.Tests | 21 | 0 | 0 | `Notification.Tests.trx/log` |
| Payment.Tests | 112 | 0 | 0 | `Payment.Tests.trx/log` |
| Security.Tests | 13 | 0 | 0 | `Security.Tests.trx/log` |
| **Unique suite total** | **1532** | **0** | **0** | environment split above |

Release build: `build.log` / `build.exit=0`; 17 pre-existing analyzer warnings,
0 errors. The 9 Windows failures are exactly the `/bin/sh` process tests, all
11 of which pass in WSL at the same commit/tree; no behavior is unverified.

Two tooling corrections were needed in the final campaign (not source
defects): (1) `dotnet test --no-restore` exposed missing cross-project NuGet
assets for Gateway/Notification/Payment/Messaging/Security after the solution
build; rerunning those projects with restore enabled produced the passing logs
above. (2) The first campaign under concurrent WSL/Gradle load had one transient
`PaymentMessageWorkerTests.Worker_recovers_across_three_spaced_broker_outages`
timeout; the final isolated campaign passed 112/112. Both are retained in the
record rather than hidden.


Android JVM: **643 passed, 0 failed, 0 skipped** (domain 61, data 190,
presentation 392), archive `raw/clean-clone-final/android-jvm-results.zip`.
BUILD SUCCESSFUL in 1m 57s (Gradle cache warm; `--rerun-tasks`).

## 5. Warnings and empty categories

The Release build reports the pre-existing analyzer warnings (xUnit2013,
xUnit2000, EF1002) in test projects; no new warnings were introduced by the
W15 correction. No test was skipped. Remote GitHub Actions was not run
(`WAIVED_DUE_TO_BILLING`) and is not claimed green.

## 6. Limits

- Windows-native test execution differs from the Linux container used in W12
  evidence for `/bin/sh` process tests; the split is stated above.
- Single host; Testcontainers behavior and timing are host-specific.
- Physical device/API 36 tests remain NOT_RUN.
- The clean clone validates the local checkpoint, not a team release commit.
