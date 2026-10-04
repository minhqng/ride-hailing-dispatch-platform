# Contributing

## Greenfield independence (non-negotiable)

This repository is standalone. Forbidden: Git submodules to another project,
shared source directories, symlinks outside this repo, runtime dependencies on
another repository, reusing another project's Docker images, copying another
repository's implementation during bootstrap. Later instructor-authorized reuse
happens only by explicitly porting code INTO this repo, which must then
build/test/run independently.

## Toolchain (no global installs)

- Android: Gradle wrapper (`android/gradlew`) + JDK 17 toolchain
  (auto-provisioned; or point `org.gradle.java.home` at the Studio JBR).
  Never `apt install` SDKs on dev machines.
- Backend: official `mcr.microsoft.com/dotnet/sdk:10.0` container for all
  `dotnet` generation/build/test work; no host .NET required.
- First builds need network (Gradle distribution, Google/Maven, NuGet).
- Android SDK package `platforms;android-36` is required:
  `android sdk install "platforms;android-36"`.

## Branching and reviews

- Branches: `main` (protected, when remote exists), `feature/<issue-id>` short-lived.
- Every nontrivial PR states: affected flow, `RHI-*`/`ARCH-RH-*`, authority owner,
  stable identity, timeout/UNKNOWN behavior, tests/evidence, second reviewer.
- Critical changes (reservation, Trip FSM, Matching attempts, Outbox/ACK, PIN,
  Rescue, recovery) require a second reviewer from the owning boundary.

## Shared-file ownership (do not casual-edit)

| File | Owner |
|---|---|
| `android/gradle/libs.versions.toml`, `settings.gradle.kts` | D |
| `backend/Directory.Packages.props`, `compose.yaml`, `infra/` | C |
| Message/API contracts | A+B+C joint |

## Secrets

Never commit `.env`, `local.properties`, keystores, `google-services.json`,
tokens, or DB superuser credentials. `.env.example` holds placeholders only.
Backend CI runs `scripts/security/scan-secrets.sh` for high-confidence key/token
patterns and forbidden local secret/config files. This is a baseline check, not
a substitute for reviewing newly added secret sources.

## Evidence

High-value runs go under `evidence/` with run metadata (commit, fixture,
config, result). Screenshots supplement but never prove concurrency or
recovery. Never commit clear Pickup PINs, tokens, or raw precise-location
streams.
