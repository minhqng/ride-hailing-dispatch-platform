# Environment and Reproducibility

## Source under test

- Baseline main: `f32aa6b14c441650242d603b039bf1f096861bd8`, tree
  `9f22c1a44f93c88e1dfc4bd755be74ee2a53188d`.
- W12 checkpoint: `f6372c4757a6a4e239e07e2cf6bc2f0f6d033337`, tree
  `05bc03b4ef7990633f12a2ee69f5781c47f804d0`.
- W13 experiment source: `3f39fac3143b1754b4a968ad184d98776a13622c`
  (E01 harness `f751742…`; M harness `b607ea4…` plus fairness fixes;
  image builds use the W13 source at `3f39fac`).
- Harness + evidence base: `7a11c80c64c9c2ca8deedd739be46cbcedf87b69`.
- Full validation HEAD: `7a11c80c64c9c2ca8deedd739be46cbcedf87b69`
  (1493 backend tests; 251 Android JVM tests).
- Branch: `feature/B-W13-performance-progressive`.
- Worktree: `D:/ride-hailing-b-w13-performance`.

## Toolchain

| Component | Version |
|---|---|
| Docker Engine / Desktop | 29.8.2 |
| Build/test image | `mcr.microsoft.com/dotnet/sdk:10.0.402` |
| .NET runtime in tests | 10.0.13 |
| PostgreSQL | 18.6 (`max_connections=300` for Driver.Tests) |
| Redis | 8.10.2 |
| RabbitMQ | 4.3.6-management |
| k6 | `grafana/k6:0.54.0` |
| Service images | `b-w13-driver:3f39fac`, `b-w13-matching:3f39fac` |
| Host | 12 logical processors, ~7.9 GB available to the test container |
| Android | Gradle 9.6.0, JDK 21 Corretto, Android SDK (`ANDROID_HOME`) |

## Deterministic datasets

Seed `20261031`; sizes 50/100/300/500; SHA-256 in
`progressive-vs-nearest/summary.md` and each fixture. Datasets are frozen before
results and were not altered after seeing them.

## Reproduce

1. Backend build:

```bash
docker run --rm -v D:/ride-hailing-b-w13-performance:/src \
  -v /var/run/docker.sock:/var/run/docker.sock -w /src/backend \
  mcr.microsoft.com/dotnet/sdk:10.0.402 \
  dotnet build RideHailing.Backend.slnx -c Release
```

2. E01 (writes raw JSON when `W13_EVIDENCE_DIR` is set):

```bash
docker run --rm -v D:/ride-hailing-b-w13-performance:/src \
  -v /var/run/docker.sock:/var/run/docker.sock -w /src/backend \
  -e TESTCONTAINERS_RYUK_DISABLED=true \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal \
  -e POSTGRES_TEST_HOST=192.168.65.254 \
  -e W13_EVIDENCE_DIR=/src/evidence/member-b/w13-performance \
  -e W13_COMMIT=<commit> \
  mcr.microsoft.com/dotnet/sdk:10.0.402 \
  dotnet vstest tests/Driver.Tests/bin/Release/net10.0/Driver.Tests.dll \
  --TestCaseFilter:"FullyQualifiedName~ContentionCurveTests"
```

3. M01–M05:

```bash
# same container/host variables, filter ProgressiveExperimentTests
dotnet vstest tests/Matching.Tests/bin/Release/net10.0/Matching.Tests.dll \
  --TestCaseFilter:"FullyQualifiedName~ProgressiveExperimentTests"
```

4. E02 (Git Bash, Docker Desktop):

```bash
bash evidence/member-b/w13-performance/k6/scripts/run-open-model.sh
```

The runner builds nothing; build the Driver image first:

```bash
docker build -f backend/Dockerfile \
  --build-arg PROJECT_PATH=src/Services/Driver \
  --build-arg ASSEMBLY_NAME=Driver -t b-w13-driver:<commit> .
```

5. E03/E04:

```bash
python evidence/member-b/w13-performance/consumer-scaling/scripts/run-consumer-experiments.py
```

Prerequisites: Docker Desktop, the Matching image built from this commit, and
bounded local resources. The script removes its containers/network unless
`KEEP=1`.

## Thresholds and run metadata

- k6 thresholds: `k6/raw-results/thresholds.json` (baseline-derived, not invented).
- Every raw JSON carries the commit, runtime, database/queue details, and the
  configuration used.
- Invalid exploratory k6 runs are retained in `k6/invalid-run1/` with the
  reason recorded in `experiment-design.md`.
