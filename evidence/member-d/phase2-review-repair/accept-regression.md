# Accept adapter regression results (F-01)

All runs are local on the repair branch; no CI result is claimed (remote Actions remain waived).

## Focused suites (new code)

| Suite | Command | Result |
|---|---|---|
| `RealDriverAcceptCommandsTest` (data JVM, MockWebServer + real Retrofit/adapter) | `:data:testDebugUnitTest --tests *RealDriverAcceptCommandsTest` | 12/12 PASS |
| `DriverAcceptInteractionTest` (presentation JVM, real ViewModel) | `:presentation:testDebugUnitTest --tests *DriverAcceptInteractionTest` | 8/8 PASS |

## Full JVM regression at this checkpoint

`./gradlew :domain:test :data:testDebugUnitTest :presentation:testDebugUnitTest :app:testDebugUnitTest`

| Module | Tests | Failures | Errors |
|---|---|---|---|
| domain | 62 | 0 | 0 |
| data | 202 | 0 | 0 |
| presentation | 429 | 0 | 0 |
| app | 28 | 0 | 0 |
| **Total** | **721** | **0** | **0** |

Historical baseline was 701; the +20 are exactly the new Accept tests.

## Instrumentation

The Accept adapter is data/presentation-level; no device-level Accept UI is reachable in production (fail-closed), so its verification is the JVM wire/lifecycle suites plus the recovery proofs confirming `acceptDispatches = 0` (no unintended dispatch) on device. Authenticated backend execution is `NOT_RUN` (no credentials/backend).

Raw receipts: `platform/connected-full-w14review.log`, `platform/tracking-session-fencing-run2.txt`, JVM XMLs under each module's `build/test-results/` at the tested checkpoint.
