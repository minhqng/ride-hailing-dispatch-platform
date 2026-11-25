> Historical record corrected during Phase 2 repair. See the superseding [correction ledger](../../phase2-review-repair/historical-evidence-corrections.md). Original bytes remain in the repair snapshot.

# D-W12-04 / D-W12-06 verification presentation proof

## Canonical state mapping

| Canonical state | Domain state | UI status | Chip | PIN entry | Start |
|---|---|---|---|---|---|
| Editing | `Unverified` | `EDITING` | Unverified | accepted | disabled |
| Submitting | `Verifying` | `SUBMITTING` | Unverified | blocked | disabled |
| Verified | `Verified(challengeId, verifiedAt)` | `VERIFIED` | Verified | blocked | enabled only when assignment/payment/version also hold |
| Wrong | `Failed(reason)` | `WRONG` | Unverified | accepted | disabled |
| Expired | `Expired` | `EXPIRED` | Unverified | blocked | disabled |
| Revoked / superseded | `Revoked` | `REVOKED` | Unverified | blocked | disabled |
| Refreshing | `Refreshing` | `REFRESHING` | Unverified | blocked | disabled |

Implementation:

- `android/domain/src/main/kotlin/dev/ridehailing/mobile/domain/trip/PickupVerificationState.kt`
  (adds `Expired`, `Revoked`, `Refreshing`; documents that only typed outcomes
  may produce them — no HTTP status mapping).
- `android/presentation/src/main/java/dev/ridehailing/mobile/presentation/driver/trip/PickupVerificationPresentation.kt`
  (pure mapper).
- `DriverTripScreen.kt` verification card renders the mapped chip style and
  message through `pickup_verification_status` / `pickup_verification_message`.
- `PickupPinEntry.kt` now refuses a second dispatch for the same completed PIN
  until the PIN is edited or `resetKey`/`enabled` changes.
- Production exposes no Verify action: the screen has no button that could
  pretend verification is available.

## Unknown outcome

There is no verification transport and no method on the ViewModel that sets
`Verified`. The only writer is `setPickupVerificationForTesting`
(`@VisibleForTesting`), used by instrumentation and the debug probe. An
UNKNOWN network outcome therefore cannot become Verified by this client in
production; the canonical read path remains `Unverified`/fail-closed.

## Executable proof

| Test | Layer | Claim |
|---|---|---|
| `TripStartGuardTest.canStart_returnsFalseForExpiredRevokedOrRefreshingChallenge` | JVM | every non-verified state fails the client guard |
| `TripStartGuardTest.canStart_returnsFalseWhenPickupVerificationVerifying/Failed` | JVM | submitting and wrong fail closed |
| `PickupVerificationPresentationTest` (4 cases) | JVM | editing/submitting distinct; only Verified is start-eligible; four failure states have distinct messages; only editing/wrong accept retry |
| `PickupVerificationStatusTest.eachCanonicalStateHasItsOwnMessageAndOnlyVerifiedEnablesStart` | Instrumented Compose | all seven states render; Start enabled only for Verified |
| `PickupPinEntryTest.repeatedTap_emitsSingleSubmissionForSamePin` | Instrumented Compose | duplicate taps cannot emit concurrent submissions |
| `PickupPinEntryTest.completeInput_enablesSubmit_emitsPinOnce_noVerifiedStateRendered` | Instrumented Compose | submitting a PIN cannot fabricate verification or Start |
| `PickupPinEntryRecreationTest.enteredPinIsDiscardedOnActivityRecreation` | Instrumented Activity | configuration recreation discards the PIN |
| `DriverTripViewModelTest` invalidation cases | JVM | different Driver / reservation / round / Ride Rescue / session invalidate Verified |
| `DRIVER_READY_TO_START` harness scenario | Real force-stop | no local Verified survives process destruction; Start disabled after relaunch |

Measured totals are in `validation/validation-summary.json` and
`validation/validation-summary.json`.

## Not proven (TEAM_DEPENDENCY)

- A real VerifyPickupPin response, duplicate canonical success, wrong/expired/
  revoked server outcomes, and a positive Start transition require the A/C
  PickupChallenge service (see `contract-feasibility.md`). No local substitute
  is claimed.
- The server Start guard still returns `412 PICKUP_VERIFICATION_REQUIRED` for
  every Start, so an authenticated positive Start is impossible today.
