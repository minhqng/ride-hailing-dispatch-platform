# W12 — Pickup Verification Local Hardening (D-W12-06 / D-W12-07 / D-W12-08 / D-W12-09)

Local-only hardening slice on top of PR #102 (`feature/D-W12-pin-entry-presentation`,
head `a4eef668f17b6b87e2c5219a3b423f6e9b67a731`). Branch `feature/D-W12-pin-safety-local`,
worktree isolated from the PR checkout. No Git delivery performed in this run.

## Confirmed defects (executable reproduction before fix)

| Defect | Reproduction | Consequence | Fix |
|---|---|---|---|
| Same Driver, different reservation: local `Verified` pickup state survives the assignment change | `verified pickup state is invalidated when the same Driver receives a different reservation (D-W12-07, RHI-029)` FAILED pre-fix: `expected:<Unverified> but was:<Verified(challengeId=ch-round1, ...)>` | Stale verified UI for a challenge bound to the old reservation (RHI-029); Start already blocked by the guard's reservation check, but the displayed verification state was wrong | Verification bound to the assignment context captured when `Verified` is set; invalidated in `mapSnapshotToUiState` when the canonical snapshot's `reservationId` differs |
| Same Driver, same reservation, newer matching round: stale challenge still enables Start | `verified pickup state is invalidated when a newer matching round supersedes the challenge (D-W12-06, D-W12-07, RHI-030)` FAILED pre-fix at `assertFalse(canStartTrip)` — Start was enabled and would emit StartTrip with the superseded challenge | RHI-030 violation locally: a superseded-round challenge could authorize an outgoing StartTrip (server remains final authority) | Same context binding includes `matchingRound`; invalidation clears verification before the guard is consulted |

Both reproductions ran against unmodified source at `a4eef66` (38 tests, 2 failed —
exactly the two new tests; same-context control passed). After the fix: 39/39 green.
This is the two-direction proof: tests fail without the fix, pass with it.

## Requirement → implementation → proof

| Requirement | Status | Proof |
|---|---|---|
| D-W12-06 Start enabled only from canonical verified snapshot | Newly proven + fixed | Round-change reproduction flips GREEN; `refresh with unchanged assignment context retains verified pickup state` control guards against over-invalidation; existing D-W10-02/D-W10-03 fail-closed tests remain GREEN |
| D-W12-07 old-PIN UI invalidation | Newly proven + fixed | Reservation-change, matching-round-change, different-driver regressions; rescue (`ConfirmUnableToPickup ... D-W11-06`) and session-invalidation tests remain GREEN |
| D-W12-08 PIN process-recreation behavior | Partially proven (see limitation) | `PickupPinEntryRecreationTest.enteredPinIsDiscardedOnActivityRecreation`: replacement Activity instance + fresh composition starts empty, no implicit resubmission. Component is `remember`-only — no saveable/persistence path exists, so nothing can survive process destruction. Executable OS process-death proof of the production Driver flow: NOT_RUN — requires authenticated backend session (W12 server integration) |
| D-W12-09 Logcat/privacy (Android side) | Newly proven (local scope) | Source scan: no logging/persistence/analytics APIs on the PIN surface; runtime Logcat captured during the full connected suite scanned for plaintext PIN values; no PIN in semantics (masked), navigation, exceptions or persistence. Backend/FCM paths: WAITING_TEAM_DEPENDENCY (Member C service code untouched) |
| D-W12-02/10/12 component behavior | Already satisfied (PR #102), regression-checked | `PickupPinEntry.kt` SHA-256 unchanged (`79c7a5db...`); all 18 component tests + full presentation connected suite re-run GREEN |
| D-W12-04 verification state model | Partial (review only) | Local machine covers Unverified/Verifying/Verified/Failed; Wrong/Expired/Revoked distinctions require server error codes from `VerifyPickupPin` — no guessed mappings implemented |
| D-W12-01 Rider PIN display | TEAM_DEPENDENCY | Member A rider surface + server challenge issuance |
| D-W12-03 VerifyPickupPin transport | TEAM_DEPENDENCY | Server endpoint absent (feasibility audit: Identity health-only stub; Trip Start unconditional 412 PICKUP_VERIFICATION_REQUIRED) |
| D-W12-05 duplicate verified response | TEAM_DEPENDENCY | Canonical success handling needs server verification outcomes |
| D-W12-11 wrong/expired/replay E2E | TEAM_DEPENDENCY | Requires live backend challenge lifecycle |
| D-W12-13 evidence | Newly produced (local) | This directory |

## Changed files (local candidate, uncommitted)

| File | Change |
|---|---|
| `android/presentation/src/main/java/.../driver/trip/DriverTripViewModel.kt` | +23 lines: `VerifiedAssignmentContext` capture + invalidation in `mapSnapshotToUiState` (hot-file receipt in verification.md) |
| `android/presentation/src/test/kotlin/.../driver/trip/DriverTripViewModelTest.kt` | +110 lines: 4 regression tests (reservation, round, same-context control, different driver) |
| `android/presentation/src/debug/kotlin/.../driver/trip/PickupPinRecreationTestActivity.kt` | New debug-only test host installing the unchanged component |
| `android/presentation/src/debug/AndroidManifest.xml` | +3 lines: register the debug-only host (`exported=false`) |
| `android/presentation/src/androidTest/kotlin/.../driver/trip/PickupPinEntryRecreationTest.kt` | New instrumented recreation test |

Domain contracts, navigation, app root, Gradle configuration and Member C service code
untouched. No new dependencies.

## Canonical boundary (unchanged)

- RHI-022/029/030: server remains final StartTrip authority; the client guard only
  prevents illegal outgoing requests. The fix invalidates stale local verification;
  it adds no server-side challenge policy to the client.
- ARCH-RH-016: PIN secrecy preserved; production pickup verification still fails
  closed (`Unverified`) until W12 server integration. The `@VisibleForTesting`
  seam remains the only path to a local `Verified` state.