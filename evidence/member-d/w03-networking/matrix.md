# Member D — Week 3 Traceability & Contract Matrix

## 1. Issue Implementation Traceability

| Issue Pack | Responsibilities & Invariants | Implementation File(s) | Test File(s) | Status |
| :--- | :--- | :--- | :--- | :--- |
| **D-W03-01** | Configure HTTP client, base URL, bounded timeouts (10s), correlation ID seam, credential seam, logging redaction (`Authorization`, `Cookie`) | `HttpClientFactory.kt`<br>`CorrelationInterceptor.kt`<br>`CredentialInterceptor.kt`<br>`TransportConfig.kt` | `HttpConfigurationTest.kt`<br>`CorrelationInterceptorTest.kt`<br>`CredentialInterceptorTest.kt` | **DONE** |
| **D-W03-02** | Canonical `AppError` and `RetryDirective` domain taxonomy; operation-aware error mapping (safe GET vs mutating POST) | `AppError.kt`<br>`RetryDirective.kt`<br>`ErrorEnvelopeMapper.kt`<br>`ErrorEnvelopeDto.kt` | `AppErrorTest.kt`<br>`ErrorEnvelopeMapperTest.kt` | **DONE** |
| **D-W03-03** | Auth repository and session storage boundary; fail-closed; zero credential fabrication; session clear on logout | `AuthRepository.kt`<br>`DefaultAuthRepository.kt`<br>`SessionStorage.kt` | `DefaultAuthRepositoryTest.kt` | **DONE** |
| **D-W03-04** | Profile/role fetch boundary; preserves server-authoritative role concept; zero local role fabrication | `UserRole.kt`<br>`SessionState.kt`<br>`DefaultAuthRepository.kt` | `DefaultAuthRepositoryTest.kt`<br>`SessionStateTest.kt` | **DONE** |
| **D-W03-05** | Contract-shaped repository interfaces & fixtures using Member A's 5 snapshot fixtures | `TripRepository.kt`<br>`TripSnapshot.kt`<br>`RealTripRepository.kt`<br>`FixtureTripRepository.kt`<br>`TripSnapshotMapper.kt` | `CrossTeamContractSmokeTest.kt` | **DONE** |
| **D-W03-06** | Real vs fixture build wiring in `AppContainer`; release builds strictly prohibit fixtures | `AppContainer.kt`<br>`DataModule.kt` | `AppContainerWiringTest.kt` | **DONE** |
| **D-W03-07** | DataStore recovery preferences baseline; `activeTripId`, `lastRole`, `safeUiPreference`; non-authoritative pointers | `RecoveryPreferencesRepository.kt`<br>`DataStoreRecoveryPreferencesRepository.kt` | `DataStoreRecoveryPreferencesRepositoryTest.kt` | **DONE** |
| **D-W03-08** | Auth/session ViewModel tests | `AuthViewModel.kt`<br>`LoginScreen.kt` | `AuthViewModelTest.kt`<br>`LoginScreenTest.kt` | **DONE** |
| **D-W03-09** | Network error / retry-directive tests | `ErrorEnvelopeMapper.kt` | `ErrorEnvelopeMapperTest.kt` | **DONE** |
| **D-W03-10** | Cross-team contract smoke tests (deserializing 5 checked-in JSON fixtures) | `android/data/src/test/resources/contracts/trip/...` | `CrossTeamContractSmokeTest.kt` | **DONE** |
| **D-W03-M01** | Rider Home and Driver Home real architectural shells | `RiderHomeScreen.kt`<br>`RiderHomeViewModel.kt`<br>`DriverHomeScreen.kt`<br>`DriverHomeViewModel.kt` | `RiderHomeViewModelTest.kt`<br>`DriverHomeViewModelTest.kt` | **DONE** |
| **Doc04 Map** | Pure domain `GeoPoint` with latitude/longitude bounds and narrow `MapPlaceRepository` seam | `GeoPoint.kt`<br>`MapPlaceRepository.kt` | `GeoPointTest.kt` | **DONE** |

---

## 2. Cross-Team Dependency Status Matrix

| Team Member | Domain / Surface | Remote Branch Inspected | Status | Week 3 Impact & Architecture |
| :--- | :--- | :--- | :--- | :--- |
| **Member A** | Trip Authority / Lifecycle | `origin/feature/A-W03-trip-foundation`<br>`origin/feature/A-W04-trip-authority` | **AVAILABLE** | Full wire contract alignment with `TripContracts.cs` (`TripSnapshotDto`, `ErrorEnvelopeDto`). 5 official snapshot fixtures embedded and smoke-tested. |
| **Member B** | Driver Dispatch / Telemetry | `origin/feature/B-...` (none exist) | **MISSING** | Driver Home shell created truthfully reporting dispatch service unavailable. Zero fabricated OFFLINE authority, zero premature GPS/FGS. |
| **Member C** | Identity / Auth / Session | `origin/feature/C-...` (none exist) | **MISSING** | Auth repository and session boundary created fail-closed. Truthful unavailable notice displayed to users without internal team jargon. |
