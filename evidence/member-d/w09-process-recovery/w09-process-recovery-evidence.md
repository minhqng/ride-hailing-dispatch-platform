# Member D Week 9 — Process Recovery & Activity/Receipt Shell Evidence

> **Scope:** Member D Week 9 (Android Platform, Lifecycle, Process Recovery, Activity/Receipt Shells)  
> **Branch:** `feature/D-W09-process-recovery`  
> **Base:** `origin/main` at `5db76474d0b757b4e4484c47e6f5e809bca9cad1`  
> **Pull Request:** [#68 (minhqng/ride-hailing-dispatch-platform)](https://github.com/minhqng/ride-hailing-dispatch-platform/pull/68)  
> **Status:** Independent Scope Verified / Externally Blocked on Integration

---

## 1. Commit Lineage & Delivery Architecture

This branch delivers Week 9 in five sequential, non-destructive commits following the established Member D quality baseline:

1. `d2f7d14` — `fix(android): fence Rider Home recovery and stale marker cleanup (D-W09-S1)`  
   Fences Rider Home recovery, implements `RecoveryPreferencesRepository` with atomic CAS (`clearActiveTripIdIfMatches`), and prevents stale marker overwrites.
2. `ec11e06` — `test(android): fix Driver Home permission-denied fixture`  
   Reconciles Driver Home permission fixture unblocking presentation test suites.
3. `cf14d4a` — `test(android): prove Rider Home Activity recreation (D-W09-S2)`  
   Focuses on component-level Activity recreation via `RiderHomeLifecycleTestActivity` on API 36 (Activity replaced, ViewModel retained, canonical active trip displayed).
4. `7a877ae` — `test(android): harden recovery and Driver authority coverage (D-W09-S3)`  
   JVM test hardening across Driver authority and recovery lifecycles; verified green in CI run [40158485885](https://github.com/minhqng/ride-hailing-dispatch-platform/actions/runs/40158485885).
5. `dfe2544` — `fix(android): converge Rider recovery after marker replacement (D-W09-S4)`  
   Handles race where a recovery marker is replaced while a canonical GET is in flight. Refused CAS triggers bounded automatic reconciliation (budget = 2) under a fresh generation; resets on user refresh.
6. `3241019` — `feat(android): add fail-closed startup and Driver recovery core (D-W09-S5)`  
   Pure `StartupRecoveryCoordinator` implementing `session → role → recovery pointer → refetch → route`. Session/role authoritative; unauthenticated sessions fail closed to `RequireAuthentication`. Driver state refetched without state mutation, grant rotation, or FGS tracking claims.
7. `8d1953a` — `feat(android): add read-only trip history and receipt shell (D-W09-S6)`  
   Read-only Rider trip activity and history shell. Sources only from confirmed canonical reads (`/rides/{tripId}` and `/rides/active`). Honest receipt presentation (`Pending` for non-terminal, `ReceiptUnavailable` for terminal). Zero payment completion claims or fabricated history listings.
8. `3a06818` — `test(android): add window resize and process-kill recovery harness (D-W09-S7)`  
   In-place and recreation window resize tests on API 36 emulator (`RiderHomeWindowResizeTest`). Process-kill recovery harness (`w09-process-kill-proof.ps1` and `ProcessKillRecoveryProbeActivity`) demonstrating DataStore recovery marker survival across `am force-stop` with new PID relaunch and canonical refetch.

---

## 2. Requirement Closure Matrix (D-W09-01 Through D-W09-11)

| Requirement | Description | Delivered Implementation | Proof & Verification | Dependency Owner | Status |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **D-W09-01** | `RecoveryPreferencesRepository` | DataStore preferences with `activeTripId`, `lastRole`, and atomic serialized CAS `clearActiveTripIdIfMatches` | S1 Unit Tests PASS | Member D | `COMPLETE_WITH_PROOF` |
| **D-W09-02** | Startup recovery coordinator | `StartupRecoveryCoordinator` pure pipeline (`session → role → recovery ID → refetch → route`) | 15 JVM Unit Tests PASS (`StartupRecoveryCoordinatorTest`) | Member D (core) / Member C (Identity) | `PARTIAL_WITH_PROOF` |
| **D-W09-03** | Driver recovery query flow | `resolveDriver()` reads `driverRepository.getDriverState()` without mutation or tracking claims | Unit Tests PASS (`StartupRecoveryCoordinatorTest`) | Member D / Member B (Offer Wire) | `PARTIAL_WITH_PROOF` |
| **D-W09-04** | Stale marker handling | Atomic compare-and-clear; bounded reconciliation (max 2) on CAS refusal | 6 JVM Race Tests PASS (`RiderHomeRecoveryConvergenceTest`) | Member D | `COMPLETE_WITH_PROOF` |
| **D-W09-05** | Account-switch boundary | Session state is only role authority; `lastRole`/pointer never authorize. Fail-closed to `RequireAuthentication` | 15 JVM Unit Tests PASS; production wiring stays fail-closed | Member D (fencing) / Member C (Identity) | `PARTIAL_WITH_PROOF` |
| **D-W09-06** | Activity / history shell | `RiderTripHistoryViewModel` + `RiderTripHistoryScreen` + Navigation wiring; read-only | 15 JVM Tests + 7 Compose Tests on API 36 PASS | Member D / Member A (Trip Backend) | `PARTIAL_WITH_PROOF` |
| **D-W09-07** | Receipt / payment shell | Truthful receipt presentation: `Pending` (non-terminal) and `ReceiptUnavailable` (terminal); neutral auth flag | 5 Mapper Tests + 7 Compose Tests PASS | Member D / Members C & A (Payment) | `PARTIAL_WITH_PROOF` |
| **D-W09-08** | Activity recreation / resize tests | S2 recreation test + S7 in-place & recreation window-resize via `wm size` | 3 S2 Tests + 2 S7 Tests on API 36 PASS (`RiderHomeWindowResizeTest`) | Member D | `COMPLETE_WITH_PROOF` |
| **D-W09-09** | Process-kill harness | `ProcessKillRecoveryProbeActivity` + `w09-process-kill-proof.ps1` | Empirical logs on API 36 (PIDs 6587 -> 6656 -> 6734) | Member D | `COMPLETE_WITH_PROOF` |
| **D-W09-10** | Recovery JVM tests | Comprehensive unit test suite across all recovery modules | 474 JVM Tests PASS (0 failures, 0 errors) | Member D | `COMPLETE_WITH_PROOF` |
| **D-W09-11** | Evidence & documentation | S1/S2/S3 reports in PR #68; S7 probe artifacts; this consolidated evidence record | Markdown and XML artifacts committed | Member D | `COMPLETE_WITH_PROOF` |

*Note on D-W09-05 status:* Local role/session fencing is fully verified. However, trusted same-role account switching cannot be claimed as production-complete without live Identity provider integration; status is therefore strictly recorded as `PARTIAL_WITH_PROOF`.

---

## 3. Test Evidence & Environment Receipts

### 3.1 Device & Environment Fingerprint
- **Device**: Android Emulator (`emulator-5554`, `Pixel_8(AVD) - 16`)
- **API Level**: Android 16 / API 36 (`ro.build.version.sdk=36`)
- **Toolchain**: Gradle 9.6.0, JDK 17, Android Gradle Plugin 8.9.1, Kotlin 2.2.10, Compose BOM 2026.09.00
- **Host OS**: Windows 11, PowerShell

### 3.2 Executed Test Suites & Fresh XML Receipts
1. **Full JVM Unit Test Suite**:
   - Command: `.\gradlew.bat :domain:test :data:testDebugUnitTest :presentation:testDebugUnitTest :app:testDebugUnitTest`
   - Total Tests: **474**
   - Failures: **0**
   - Errors: **0**
   - Skipped: **0**
   - Result: **ALL PASS**
2. **S6 Compose Screen Instrumentation**:
   - Class: `dev.ridehailing.mobile.presentation.rider.history.RiderTripHistoryScreenTest`
   - Target Device: `emulator-5554` (API 36)
   - Total Tests: **7**
   - Failures: **0**, Errors: **0**
   - Result: **PASS**
3. **S7 Window Resize Instrumentation**:
   - Class: `dev.ridehailing.mobile.presentation.rider.home.RiderHomeWindowResizeTest`
   - Target Device: `emulator-5554` (API 36)
   - Methods:
     - `defaultResizeRecreatesActivityAndKeepsCanonicalRecoveryState`: PASS (12.313s)
     - `inPlaceResizeKeepsActivityViewModelAndCanonicalState`: PASS (7.528s)
   - Total Tests: **2**
   - Failures: **0**, Errors: **0**
   - Result: **PASS**
4. **S7 Process-Kill Recovery Proof**:
   - Script: `android/scripts/w09-process-kill-proof.ps1`
   - Method: `adb shell am force-stop dev.ridehailing.mobile`
   - Observations:
     - Seed launch PID: `6587` (fixture session, marker `00000000-0000-0000-0000-00000000c0de`)
     - Relaunch PID: `6656` (new process, marker preserved, canonical refetch resolved same trip, 0 CreateRide, 0 CancelRide)
     - Production launch PID: `6734` (unauthenticated fail-closed to `RequireAuthentication`)
   - Non-Claims: Force-stop durability demonstrates DataStore persistence and clean relaunch; it does NOT claim Linux Low-Memory Killer (LMK) simulation. Debug fixture auth does NOT claim live Identity integration.

---

## 4. Release Separation & Artifact Hygiene

- **Release Build Manifest & Dex**:
  - `ProcessKillRecoveryProbeActivity` is located strictly in `android/app/src/debug/` and registered only in debug manifests.
  - `RiderHomeLifecycleTestActivity` and `RiderHomeInPlaceResizeTestActivity` are in `android/presentation/src/debug/`.
  - Release APK (`:app:assembleRelease`) excludes all debug activities from both manifest and compiled DEX.
- **Secrets Audit**:
  - All committed artifacts, probe logs, and test fixtures were scanned for bearer tokens, passwords, PINs, auth headers, and PII.
  - No credentials or sensitive data are contained in the repository.

---

## 5. External Blockers & Upstream Contracts

| Upstream Dependency | Owner | Current Status | Impact on Mobile Client |
| :--- | :--- | :--- | :--- |
| **Trusted Identity & Auth Provider** | Member C | Unmerged / In Development | Production composition root remains fail-closed to `RequireAuthentication`. Live authenticated startup cannot be wired without external auth wire. |
| **Trip History Listing Service** | Member A | Unimplemented | Rider history shell queries only confirmed individual Trips (`/rides/{tripId}` and `/rides/active`), honestly presenting the limitation notice. |
| **Driver Offer Realtime Ingress** | Member B | Wire unmapped | Driver startup recovery queries core `DriverState` only; offer recovery is safely deferred to existing polling. |
| **Payment & Receipt Authority** | Members C & A | Unmerged / In Development | History shell truthfully displays `ReceiptUnavailable` for completed rides and `Pending` for active rides; no payment capture is claimed. |

---

## 6. Verification Summary

Member D's independent Week 9 scope is fully implemented, verified with passing deterministic tests across JVM and API 36 instrumentation, and documented with complete boundary honesty.
