# Contributing

## Toolchain

- **Android:** use the Gradle wrapper (`android/gradlew`) with JDK 17 (the
  toolchain is provisioned automatically, or point `org.gradle.java.home` at
  Android Studio's JBR). Required SDK packages: `platforms;android-37.0`,
  `platforms;android-36`, `build-tools;36.0.0` (plus `build-tools;37.0.0` for
  signing the demo APK). Dependency versions
  live in `android/gradle/libs.versions.toml`.
- **Backend:** .NET 10 SDK (`backend/global.json`), or the
  `mcr.microsoft.com/dotnet/sdk:10.0` container. Package versions are central in
  `backend/Directory.Packages.props`.
- **Local stack:** Docker Engine with Compose v2; Python 3.9+ and PowerShell 7
  for the scripts.

Setup, local runs and release builds: [docs/operations.md](docs/operations.md).

## Before opening a PR

```bash
cd android && ./gradlew :domain:test test lint assembleDebug
cd backend && dotnet build -c Release && dotnet test -c Release
bash scripts/security/scan-secrets.sh
```

CI (`.github/workflows/`) runs the same checks plus an R8 release build,
Compose validation and an observability smoke test.

## Branches and pull requests

- `main` is the release branch; work on short-lived branches
  (`feature/<topic>`, `fix/<topic>`) and merge through a pull request.
- Keep a PR to one concern. Fill in the template: summary, affected area and
  how it was tested.
- Changes to the trip state machine, reservations, matching, outbox/messaging,
  pickup PIN, payment or Ride Rescue need a reviewer familiar with that service
  and tests for retries, replays and conflicts.
- Services own their data: never read or write another service's database;
  talk over HTTP or RabbitMQ contracts.
- Update the relevant README or `docs/` page when behaviour, configuration or
  commands change.

## Secrets

- Never commit `.env`, `.env.prod`, `local.properties`, `keystore.properties`,
  keystores (`*.jks`, `*.keystore`), `google-services.json`, service-account
  JSON, certificates or keys, tokens, or database superuser credentials.
  `.env.example` and `deploy/prod/.env.prod.example` contain placeholders only.
- Never log or paste tokens, passwords, pickup PINs, FCM tokens or precise
  location traces into issues, PRs or test output.
- If a secret leaks, rotate it; removing the file in a later commit is not
  enough.
