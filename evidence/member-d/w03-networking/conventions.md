# Member D — Week 3 Architectural Conventions & Contracts

## 1. Module Boundaries & Dependency Inversion

```
:app (Composition Root)
 ├──> :presentation (Jetpack Compose, ViewModels, UI State/Actions)
 ├──> :data (Retrofit, OkHttp, DataStore, DTOs, Mappers)
 └──> :domain (Pure Kotlin JVM, Entities, Repository Interfaces, Errors)
```

- **`:domain`**: Strictly pure Kotlin JVM. Zero Android, OkHttp, Retrofit, or DataStore dependencies. Contains `GeoPoint`, `TripSnapshot`, `AppError`, `RetryDirective`, and repository interfaces (`TripRepository`, `AuthRepository`, `RecoveryPreferencesRepository`, `MapPlaceRepository`).
- **`:data`**: Implements domain interfaces. Exposes only clean factory boundaries via `DataModule`. Internalizes Retrofit, OkHttp, Kotlinx Serialization, and DataStore.
- **`:presentation`**: Depends only on `:domain`. Never imports or references HTTP clients, DTOs, network mappers, or DataStore keys.
- **`:app`**: Composition root. Instantiates `DefaultAppContainer`, wiring `DataModule` implementations. Configures debug-only network security config allowing cleartext exclusively for `10.0.2.2` (Android emulator loopback) and `localhost`.

## 2. Operation-Aware Error Mapping Contract

To prevent duplicate mutations (e.g. duplicate trip creation, double billing) under transient network issues:
1. **Safe READ Operations (GET):**
   - Timeouts / network interruptions map to `AppError.Transient` with `RetryDirective.RETRY_SAME_COMMAND`.
   - Safe to retry immediately.
2. **Mutating Commands (POST/PUT/DELETE):**
   - Timeouts / network interruptions map to `AppError.UnknownOutcome` with `RetryDirective.RECONCILE_EXISTING`.
   - Client UI must NEVER automatically replay a mutating command upon timeout. It must reconcile existing state (e.g. `GET /rides/active`) before prompting the user.

## 3. DataStore Recovery Invariants

1. `activeTripId` is strictly a recovery pointer. It is used to query authoritative server state upon app cold start or network reconnect. It does not replace authoritative server state.
2. `lastRole` is strictly a non-authoritative presentation/tab hint. It is never used to grant authentication or bypass server-authoritative role verification.
3. Zero credentials (passwords, tokens, clear PINs) are persisted in DataStore.

## 4. Release Build Fixture Prohibition (ARCH-RH-004)

`DataModule.createTripRepository(config: TransportConfig)` enforces:
```kotlin
if (config.isDebug && config.useFixtures) {
    FixtureTripRepository()
} else {
    RealTripRepository(tripApi)
}
```
Release builds (`config.isDebug == false`) unconditionally bind `RealTripRepository`, completely eliminating the possibility of shipping with mock fixtures.
