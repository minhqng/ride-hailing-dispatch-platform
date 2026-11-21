# W12 — Driver Pickup PIN Presentation Foundation (D-W12-02 / D-W12-10 / D-W12-12)

Slice: isolated, reusable `PickupPinEntry` Compose component + instrumented Compose tests.
No production screen wiring: the server `VerifyPickupPin` contract is not implemented
(TEAM_DEPENDENCY), so the component is delivered isolated and testable rather than as a
misleading production flow.

## Requirement → implementation → proof

| Requirement | Implementation | Proof |
|---|---|---|
| D-W12-02 numeric input | `onValueChange` filters `'0'..'9'`, caps at `expectedLength`; `KeyboardType.NumberPassword` | `input_filtersNonDigitCharacters`, `input_cappedAtExpectedLength`, `expectedLength_isParameterized_notHardcoded` (raw values proven through the submit event) |
| D-W12-02 no invented PIN length | `expectedLength` is a required parameter (`require > 0`); no default, no local policy | `expectedLength_isParameterized_notHardcoded` (length 4) |
| D-W12-02 masking | `PasswordVisualTransformation`; Compose 1.12 exposes only masked text even in field semantics | `displayedText_isMasked_doesNotExposePin` (device-observed) |
| D-W12-02 accessible label/instructions | `label` "Pickup PIN", `supportingText` instructions or error, progress text | `accessibility_labelAndInstructionsPresent`, `errorMessage_isPresentedWithoutLocalVerdict` |
| D-W12-02 never log/persist PIN | Plain `remember(resetKey)` only; no `rememberSaveable`/SavedStateHandle/DataStore/SharedPreferences/navigation args/ViewModel/logs | Source scan (no logging or persistence APIs); `resetKeyChange_discardsPin` |
| D-W12-10 keyboard-safe action | `Modifier.imePadding()` on component root; host scaffold owns system insets (no double padding) | `keyboardVisible_submitCanBeScrolledAboveIme` — mutation-verified: fails without `imePadding` (submit stuck at screen bottom under IME), passes with it |
| D-W12-10 edge-to-edge compatibility | No system-bar padding in component; `AppScaffold` (`WindowInsets.safeDrawing`) host test | `keyboardVisible_submitStaysReachableInShortScrollableHost` |
| D-W12-10 ≥48dp touch targets | `PrimaryButton` (48dp min height), Clear `TextButton` `defaultMinSize(48dp, 48dp)` | `touchTargets_clearAndSubmit_atLeast48dp` (pixel bounds on device) |
| D-W12-12 semantics tests | 18 instrumented tests, `createComposeRule` + `RideHailingTheme` | Full class green on Pixel_8 AVD API 36 |
| Fail-closed submission | `onSubmit(String)` presentation event only; enabled solely by `enabled && pin.length == expectedLength`; IME Done no-ops when incomplete | `incompleteInput_submitDisabled`, `imeActionDone_submitsOnlyWhenComplete`, `submitEvent_cannotFabricateVerificationOrEnableStartTrip` |
| No fabricated authority | Component never constructs `PickupVerificationState.Verified`, never enables StartTrip, never calls an endpoint | `submitEvent_cannotFabricateVerificationOrEnableStartTrip` (`TripStartGuard.canStart(..., Unverified) == false` after submit event); no "Verified"/"Start Ride" rendered |
| Recomposition stability | No side effects during composition; transient state survives unrelated recomposition | `unrelatedRecomposition_preservesEnteredPin` |
| Context invalidation | `remember(resetKey)` discards PIN on assignment/session change; Clear button; composition end | `resetKeyChange_discardsPin`, `clear_resetsInputAndDisablesActions` |

## Canonical boundary (unchanged)

- RHI-022 / RHI-030: StartTrip requires a server-verified current PickupChallenge; this
  slice adds no path around `TripStartGuard` or the backend guard.
- RHI-029 / ARCH-RH-016: PIN is a one-time assignment-bound secret; verification is
  server-authoritative; PIN excluded from logs/telemetry/persistence.
- Domain contracts (`PickupVerificationState`, `TripStartGuard`, `TripSnapshot`) untouched.

## Deferred (prerequisites documented, not implemented)

| Item | Blocker |
|---|---|
| D-W12-01 Rider PIN display | Member A rider surface + server challenge issuance |
| D-W12-03 VerifyPickupPin transport | Server endpoint absent (Identity health-only stub; Trip Start returns 412 PICKUP_VERIFICATION_REQUIRED unconditionally) |
| D-W12-04/05/06 server-dependent state semantics, duplicate verified, canonical Start enablement | Server verification outcomes |
| D-W12-07 Rescue/PIN lifecycle, D-W12-08 process-recreation restore | Server-backed challenge lifecycle |
| D-W12-11 wrong/expired/replay E2E | Live backend verification |

## Test environment note

Pixel_8 AVD has `hw.keyboard=yes`; the soft IME does not appear on focus by default.
Connected keyboard tests ran with `settings put secure show_ime_with_hard_keyboard 1`
(test-only device setting, reverted after the run). Both keyboard tests assert the IME
inset is actually visible before proving reachability.