# Ride-Hailing Mobile / Ride-Hailing & Dispatch Platform

> **Status: repository foundation / architecture scaffold.** It does not yet
> provide an end-to-end product flow. Member C W2–W4 Payment and messaging
> groundwork is partial, Development-only, and not integrated with a Trip
> Saga. There is no completed Rider/Driver lifecycle, matching, Ride Rescue,
> Pickup PIN, Saga/Outbox, FCM, or production Payment path. See `docs/` and
> `evidence/member-c/` for implementation and proof boundaries.

## Thesis

A two-sided Android ride-hailing application (one APK, Rider + Driver) in which
a complete ride lifecycle stays coherent when drivers move, requests race,
matching expands, outcomes become unknown, events duplicate, an assigned driver
fails before pickup, and the Android process dies. The project optimizes
**Mobile Depth × Two-sided Interaction × Explainable Allocation × Distributed
Correctness × Demonstrability** — not feature breadth.

Signature capabilities (planned, not yet implemented): Progressive Matching
(S0→S1→S2), Ride Rescue, Verified Pickup PIN, foreground Driver location,
process recovery, distributed failure proof.

## Architecture

```text
ANDROID APP (one APK)                    BACKEND (.NET 10, independent services)
Rider graph / Driver graph               Gateway ─┬─ Identity   Driver ─┐
Compose · UDF · StateFlow                Trip/Saga(+PIN)  Matching(+Redis GEO)
recovery IDs · no local authority        Payment(sim)     Notification worker
        │ HTTPS (later)                           PostgreSQL (per-service DBs)
        └─────────────► Gateway                   RabbitMQ · Redis · OTel
```

- Android modules: `:app → :presentation + :data + :domain` (`:domain` pure Kotlin).
- Backend deployables: Gateway, Identity, Driver, Trip, Matching, Payment, Notification.
- Authority rule: **Android sends commands and renders state; it never decides
  distributed business truth.** Signals (FCM, map, countdown, deeplink) are hints
  followed by authoritative refetch.

## Repository layout

```text
android/    Gradle project (open this dir in Android Studio)
backend/    .NET solution (Gateway, Services/*, Workers/*, tests)
infra/      versioned postgres/redis/rabbitmq/observability configs
compose.yaml  local runtime entrypoint (backend + infra)
docs/       canonical contracts 00–05D (read in order; do not rewrite)
evidence/   proof artifacts with manifest (no secrets, PINs, or raw locations)
scripts/    demo/reset helpers (later weeks)
```

## Prerequisites

- Android Studio 2026.1.4+ (or JDK 17 + Android SDK `platforms;android-36`)
- Docker Engine + Compose plugin (backend via official `dotnet/sdk:10.0` container;
  no host .NET or global installs required)
- Network access on first build (Gradle 9.6.0 distribution, Maven/Google, NuGet)

## Quick start

Backend platform:

```sh
cp .env.example .env   # fill local-only values; NEVER commit .env
docker compose config  # validate topology without booting
docker compose up -d postgres redis rabbitmq
# Optional: one local trace to the Collector debug exporter
OTEL_EXPORTER_OTLP_ENDPOINT=http://otel-collector:4317 docker compose --profile obs up --build -d otel-collector identity gateway
curl http://localhost:8080/dev/trace-sample
```

The W10 integration profile is a separate Compose project. Use
`-p ride-hailing-mobile-integration` exactly as documented in
`infra/integration/README.md`, and tear it down only through
`scripts/local-integration/teardown.sh`; never reuse the normal project
identity.

Android build/run:

```sh
cd android
./gradlew projects
./gradlew :domain:test test lint :app:assembleDebug
```

## Local endpoint strategy (future; no client exists yet)

- Emulator reaches the host via `10.0.2.2`.
- Physical devices use an explicitly configured LAN/tunnel endpoint.
- Base URLs will come from build config fed by `local.properties`, never from
  hardcoded IPs. Debug-only cleartext allowances, when needed, stay scoped to
  the debug manifest.

## Cancellation cleanup runtime boundary

Trip cancellation commits exact reservation/authorization cleanup obligations in
the same Trip transaction. The opt-in [cleanup executor](backend/src/Services/Trip/Infrastructure/Execution/TripCleanupExecutor.cs)
claims PostgreSQL rows with `FOR UPDATE SKIP LOCKED`, retains durable leases,
fences settlement by worker and attempt, and retries the same downstream identity.
Apply the Trip EF migration chain before enabling `Cleanup:Enabled`; configure
`ConnectionStrings:TripDatabase`. Executor settings and defaults live in
`TripCleanupExecutorOptions` in the linked source.

Legacy cleanup HTTP adapters are **Development-only**: `Cleanup:DriverBaseUrl` targets Driver's
Development-only `/internal/driver/release`, requiring an authenticated
`CleanupExecutor` role and `Cleanup:DriverBearerToken`; `Cleanup:PaymentBaseUrl`
targets the existing Development Payment simulator operation/reconcile routes.
The approved hybrid Driver adapter is registered when `DriverAuthority:BaseUrl` and
`DriverAuthority:BearerToken` are configured. It records an immutable versioned request before
calling the TripService-only Driver release route and reuses the same operation after uncertainty.
Its [configuration and recovery contract](backend/src/Services/Trip/README.md#guarded-runtime-integration)
is described in the linked service guide. No token issuer or credential is supplied.
Missing production configuration leaves obligations pending. Payment's legacy HTTP void adapter
remains Development-only; Saga Payment commands/results use the existing durable broker path.

Retryable and unknown outcomes wait `Cleanup:RetryDelaySeconds` between attempts.
`Cleanup:MaxAttempts` bounds automatic dispatch, including expired crash leases.
Retained `Exhausted` (5) and `PermanentFailure` (4) rows require operator review;
only `Completed` (2) confirms the remote effect and has `CompletedUtc`.
Inspect state, attempt count, lease and bounded error in `trip_cleanup_intents`;
reconcile the exact original identity with its owning authority before any manual
redrive. No redrive endpoint or automatic rekeying is provided. Keep the additive
execution columns and obligation rows on rollback; disable the worker rather
than dropping execution evidence. Cleanup and cross-service tests run through
`backend/tests/Trip.Tests/Trip.Tests.csproj` with filter `FullyQualifiedName~TripCleanup`.

## Docs reading order

`docs/README.md` → `00` product/scope → `01` safety contract (`RHI-*`) →
`02` architecture → `03` verification → `04` team plan → `05A–05D` playbooks.

## Team workflow

Short-lived `feature/<issue-id>` branches, reviewed PRs, required CI checks.
Shared files have single owners (`libs.versions.toml` → D,
`Directory.Packages.props` + `compose.yaml` → C). See `CONTRIBUTING.md`.

## Current implementation status

- [x] Foundation scaffold (Gradle modules, .NET solution, compose topology, CI)
- [x] Member C W2–W4 groundwork (partial): envelope/trace contracts, v1 Rabbit
  exchange declarations, Payment simulator/domain/schema, Notification owned
  delivery skeleton. See `evidence/member-c/` for proof scope and pending runs.
- [ ] Product flows and remaining reliability capabilities — tracked per
  `04-team-execution-plan.md` and `docs/05A–05D`.

## Member C platform foundation (W2)

- Versioned `MessageEnvelopeV1` and W3C trace-header helpers live in
  `backend/src/BuildingBlocks/Messaging`.
- Core v1 durable topic exchange names are defined in code; see
  `infra/rabbitmq/README.md` for scope and delivery guarantees deliberately not
  claimed at this stage.
- W2 scope/evidence: `evidence/member-c/w02-platform/validation.md`.
