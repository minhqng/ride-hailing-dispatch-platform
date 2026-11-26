# W13 HEAD Validation

Commit under test: `7a11c80c64c9c2ca8deedd739be46cbcedf87b69`
(branch `feature/B-W13-performance-progressive`; W13 experiments used the same
source plus the E01/M test harnesses).

## Build

```text
docker run ... mcr.microsoft.com/dotnet/sdk:10.0.402 \
  dotnet build RideHailing.Backend.slnx -c Release
```

Result: **Build succeeded, 0 errors, 12 warnings** (repository warnings; no new
W13 source warnings). Log: `../validation-build.log`.

## Backend/real-infrastructure suites

Executed sequentially inside the SDK container with:

```text
TESTCONTAINERS_RYUK_DISABLED=true
TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal
POSTGRES_TEST_HOST=192.168.65.254
```

| Suite | Passed | Failed | Skipped | Duration | Log |
|---|---|---|---|---|---|
| Security.Tests | 13 | 0 | 0 | 0.8 s | `security.log` |
| Messaging.Tests | 52 | 0 | 0 | 2 m 59 s | `messaging.log` |
| Identity.Tests | 2 | 0 | 0 | 0.3 s | `identity.log` |
| Driver.Tests | 376 | 0 | 0 | 3 m 1 s | `driver.log` |
| DriverMatching.Integration | 170 | 0 | 0 | 1 m 22 s | `driver-matching-integration.log` |
| Gateway.Tests | 2 | 0 | 0 | 0.4 s | `gateway.log` |
| Matching.Tests | 359 | 0 | 0 | 1 m 3 s | `matching.log` |
| Notification.Tests | 21 | 0 | 0 | 34 s | `notification.log` |
| Payment.Tests | 112 | 0 | 0 | 1 m 49 s | `payment.log` |
| Trip.Tests | 386 | 0 | 0 | 2 m 7 s | `trip.log` |
| **Total** | **1493** | **0** | **0** | — | — |

Real infrastructure: PostgreSQL 18.6, Redis 8.10.2 and RabbitMQ 4.3.6-management
Testcontainers where each suite requires them. `Driver.Tests` includes the
performance-tagged E01 contention workload (376 = 375 W12 + E01);
`Matching.Tests` includes the deterministic M01–M05 simulation (359 = 358 + 1).

## Android relevant JVM gates

Command (Git Bash, JDK 21 Corretto, Android SDK):

```bash
cd android
JAVA_HOME="/c/Program Files/Amazon Corretto/jdk21.0.12_9" \
ANDROID_HOME="$LOCALAPPDATA/Android/Sdk" \
ANDROID_SDK_ROOT="$ANDROID_HOME" \
./gradlew :domain:test :data:testDebugUnitTest --no-build-cache --rerun-tasks
```

Result: **BUILD SUCCESSFUL**; domain 61 tests, data 190 tests, 0 failures,
0 errors, 0 skipped (251 total). Log: `android-jvm.log`.

No Android production source changed in W12/W13 (the diagnostics endpoint is
backend-only and Development-only), so instrumentation/device tests were not
required; `adb devices` is empty and no device execution is claimed.

## Explicit gaps

- Remote GitHub Actions: `WAIVED_DUE_TO_BILLING`; never reported green.
- Physical two-device E2E: `NOT_RUN`.
- PickupChallenge positive Start→Complete: team dependency (A/C); current Start
  remains fail-closed `412 PICKUP_VERIFICATION_REQUIRED`.
- E03 canonical C-owned Payment/Notification consumer scaling: `TEAM_DEPENDENCY`.
