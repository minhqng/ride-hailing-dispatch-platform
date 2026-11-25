# W12 PIN privacy audit (D-W12-09)

Scope: Android paths that can observe the clear pickup PIN. Deterministic
synthetic PIN used by the device harness: `482915` (test-only; never a
production value).

## Static audit

| Surface | Finding | Evidence |
|---|---|---|
| PIN input state | Composition-local `remember(resetKey)`; no `rememberSaveable`, no ViewModel field, no saved-state key | `android/presentation/src/main/java/dev/ridehailing/mobile/presentation/driver/trip/PickupPinEntry.kt` (blob `17a31f53a7124cc8d0040d49066f3361fa681cbe` after Phase 2 edit) |
| Rendering | `PasswordVisualTransformation`, `KeyboardType.NumberPassword`; progress text carries only a digit count | same file |
| Submission | `onSubmit` is a presentation callback; the component never derives Verified or enables Start | same file; `PickupPinEntryTest.submitEvent_cannotFabricateVerificationOrEnableStartTrip` |
| ViewModel | Only `challengeId` from a `Verified` state is read; no PIN parameter exists | `DriverTripViewModel.kt` (blob `c25130664fa6953fa46b772732afaeb4ae127aea`), lines 204-236 |
| SavedStateHandle | Not used anywhere in `presentation`, `domain`, `data` or `app` main sources | repository search (empty) |
| DataStore | Recovery repository stores the active trip pointer; its own contract excludes clear PINs | `data/src/main/java/dev/ridehailing/mobile/data/local/datastore/DataStoreRecoveryPreferencesRepository.kt:20` |
| Navigation arguments | `DriverTrip(tripId)` only | `presentation/src/main/java/dev/ridehailing/mobile/presentation/navigation/NavRoutes.kt` |
| HTTP/Start | Domain port accepts `pickupChallengeId`; the real command does not transmit it because the canonical Start wire has no such field | `RealTripRepository.kt:192` and `driverCommand`; `DriverTripEndpoints.cs:14` |
| VerifyPickupPin transport | Absent; therefore no client code can log or serialize a PIN | contract-feasibility.md |
| Logging/telemetry | No `Log.*`, `println`, `printStackTrace`, crash or analytics calls in main Android sources | repository search (empty) |
| Notification | Foreground-service notification text contains no PIN/token/coordinates | `LocationForegroundService.kt:130-137` |
| Debug fixtures | The probe/harness use a fixed synthetic PIN and log only "submit observed (value not logged)" | `DriverRecoveryProbeActivity.kt` |
| Evidence artifacts | UI dumps are generated with the password field masked; the harness fails the run if `482915` appears in logcat, app-private storage, the UI text dump or raw XML | `android/scripts/w09-process-kill-proof.ps1`, `PRIVACY:` checks |

## Runtime checks (executed)

The `DRIVER_READY_TO_START` process-death scenario:

1. launches the production `PickupPinEntry` in the debug host,
2. taps the field and types `482915` (progress becomes `6 of 6 digits entered`),
3. asserts the submit callback was never dispatched,
4. reads `logcat -d` and fails on any `482915` occurrence,
5. greps `files`, `shared_prefs` and `databases` through `run-as` and fails on
   any occurrence,
6. fails if the UI text dump or raw UI XML contains the PIN,
7. force-stops the process, relaunches it, and asserts the field reset to
   `0 of 6 digits entered`.

Result: recorded in `w13/driver-ready-to-start-process-proof.md` (the harness
writes `privacy checks passed` into the run log; a failure aborts the proof).

## Limitations

- Server-side privacy (challenge storage, PIN comparison, rate limiting,
  notification payloads) is owned by A/C and was not testable: no
  PickupChallenge service exists. Member C review remains required for FCM
  notification payload privacy once C's notification path is wired.
- No production authenticated session exists, so Rider PIN display privacy
  cannot be exercised end-to-end.
- Base64/Keystore handling is out of scope: no PIN is persisted or
  transmitted by this client today.
