# W14 regression summary

Date: 2026-11-21. Worktree `D:/ride-hailing-b-w14`, branch
`feature/B-W14-broker-ha-mobile-hardening`, parent `8d4f596` (PR #101 reviewed
head, unmerged). Windows 11, 12 logical processors, Docker Desktop 29.8.2.

## Backend build

```text
dotnet build RideHailing.Backend.slnx -c Release --no-incremental -m:1
17 Warning(s)
0 Error(s)
```

Warnings are the pre-existing analyzer findings in test projects (xUnit/EF
analyzers); no new warning came from the two W14 test additions (their project
build reports 0 warnings).

## W14 targeted integration tests (real infrastructure)

Command (from `backend/`):

```bash
TESTCONTAINERS_RYUK_DISABLED=true dotnet test \
  tests/DriverMatching.Integration/DriverMatching.Integration.csproj -c Release \
  --filter "FullyQualifiedName~MatchingBrokerRedeliveryTests|FullyQualifiedName~Replayed_ride_requested_after_reservation|FullyQualifiedName~CommitThenLostResponse|FullyQualifiedName~CircuitOpenReply|FullyQualifiedName~OldNotObserved" \
  --logger "console;verbosity=normal" \
  --logger "trx;LogFileName=w14-identity.trx" \
  --results-directory "D:/ride-hailing-b-w14/evidence/member-b/w14-ha-mobile/raw-results/run1"
```

Result: **6 passed, 0 failed, 0 skipped** (24.76 s). Raw log and TRX in
`raw-results/run1/`.

Infrastructure actually started by these tests: PostgreSQL 18.6 (Testcontainers),
RabbitMQ 4.3.6-management, Redis 8.10.2, in-process Kestrel Trip/Driver/Matching
hosts with production DI graphs for the full-path replay test.

Test-layer labels:

- broker redelivery and intake identity: REAL_RABBITMQ + REAL_POSTGRESQL;
- full-path replay with reservation: REAL_POSTGRESQL + REAL_REDIS +
  REAL_RABBITMQ + REAL_SERVICE_HOSTS (in-process);
- timeout/circuit/reconciliation cases: REAL_POSTGRESQL + controlled HTTP
  transport fault (unit-realm adapter), not a production network emulator.

## Android JVM regression

Command (from `android/`):

```bash
ANDROID_HOME=... ANDROID_SDK_ROOT=... ./gradlew \
  :domain:test :data:testDebugUnitTest :presentation:testDebugUnitTest \
  --no-daemon --max-workers=1 --no-build-cache --rerun-tasks \
  -Pkotlin.compiler.execution.strategy=in-process
```

Result: BUILD SUCCESSFUL in 4m 26s. JUnit XML totals:

| Module | Tests | Failures | Errors | Skipped |
|---|---:|---:|---:|---:|
| domain | 61 | 0 | 0 | 0 |
| data | 190 | 0 | 0 | 0 |
| presentation | 392 | 0 | 0 | 0 |
| **Total** | **643** | **0** | **0** | **0** |

Raw XML reports: `raw-results/run1/android-jvm-results.zip` (77 files).
These are JVM tests only. Connected/instrumented device tests
(`:presentation:assembleDebugAndroidTest`, Rider/Driver screen instrumentation,
API 36 window-resize test) were **NOT_RUN**: `adb devices` is empty in this
environment. They are not claimed as passed.

## Broker experiments

| Run | Result | Raw |
|---|---|---|
| single-node broker restart during drain | 400/400/400 durable, 0 duplicates, no violations, reconnect observed | `raw-results/run1/broker-restart.json` |
| consumer absence + backlog | 1,000/1,000/1,000 durable, 0 duplicates, no violations, 15.183 s attach-to-final settlement (publishing still in progress; see correction) | `raw-results/run1/consumer-absence.json` |

## Not executed / blocked

- Canonical RabbitMQ 3-node quorum campaign: `BLOCKED_BY_C_TOPOLOGY`.
- Physical/API 36 device tests: `NOT_RUN`.
- A/C/D cross-team reviews: `PENDING`.
- Remote GitHub Actions: `WAIVED_DUE_TO_BILLING` (not a pass).
