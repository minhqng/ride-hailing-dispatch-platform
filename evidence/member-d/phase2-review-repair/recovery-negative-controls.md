# Recovery oracle — negative controls

## Oracle decision-logic controls (Python, 19 tests)

`android/scripts/test/test-driver-recovery-oracle.py` (receipt: `platform/oracle-tests.log`, result `OK (19 tests)`):

| Control | Expected rejection |
|---|---|
| `test_original_defective_missing_assignment_accepted_screen` | The historical missing-marker Accepted screen (`STALE_TRIP_UI`) is rejected |
| `test_refetch_skipped` | `CANONICAL_REFETCH_SKIPPED` |
| `test_wrong_actual_route` | `WRONG_ACTUAL_ROUTE` |
| `test_wrong_trip` | `WRONG_TRIP_IDENTITY` |
| `test_wrong_reservation` | `WRONG_RESERVATION` |
| `test_wrong_round` | `UNEXPECTED_MATCHING_ROUND` |
| `test_wrong_session` | `WRONG_SESSION` |
| `test_wrong_role` | `WRONG_ROLE` |
| `test_missing_required_state` | `MISSING_CURRENT_ASSIGNMENT` |
| `test_duplicate_measured_accept` | `ACCEPT_REPLAY` |
| `test_duplicate_start_and_complete` | `BUSINESS_MUTATION_REPLAY` |
| `test_incomplete_proof` | `INCOMPLETE_PROOF` |
| `test_adb_failure` | `ADB_OBSERVATION_FAILED` |
| `test_counter_not_instrumented_is_not_zero` | `ACCEPT_REPLAY` (a missing counter is not "zero calls") |
| `test_unknown_outcome_is_not_success` | `WRONG_TRIP_UI` |
| `test_legitimate_resource_change_follows_fresh_canonical_identity` | Positive evolution (new identity accepted only for canonical change) |
| `test_superseded_or_terminal_assignment_cannot_keep_trip_actions` | Positive evolution |
| `test_unavailable_read_cannot_keep_stale_trip` | Positive control (no stale trip) |

## Device-level controls

| Control | Receipt | Result |
|---|---|---|
| CHANGED_IDENTITY (canonical trip response disagrees with the route/driver resource) | `recovery/DRIVER_CHANGED_IDENTITY/proof.json` | `REJECTED_AS_EXPECTED: WRONG_TRIP_IDENTITY` |
| REFETCH_SKIPPED (recovery plan forged without running the coordinator) | `recovery/DRIVER_REFETCH_SKIPPED/proof.json` | `REJECTED_AS_EXPECTED: CANONICAL_REFETCH_SKIPPED` |
| Missing-marker stale Accepted UI (historical behavior) | oracle unit test above | Rejected (`STALE_TRIP_UI`) |
| Missing assignment must not construct a trip VM/action | `recovery/DRIVER_MISSING_MARKER/proof.json` | PASS with no active-trip affordance |

## Cross-cutting controls

| Requirement | Evidence |
|---|---|
| Wrong destination still fails the existing navigation assertion | historical fresh-navigation negative control (`evidence/member-d/w12-w13-acceptance-closure/f1-negative-control.md`) plus the new `WRONG_ACTUAL_ROUTE` oracle test |
| Strict accessibility findings still fail the ordinary gate | `W14AccessibilityNegativeControlTest` (presentation connected suite) |
| Missing/altered evidence fails manifest validation | `platform/evidence-validator-tests.log` — 8 tests including `MISSING`, `SHA256`, `WRONG_COUNT`, `BROKEN_LINK`, `UNLISTED_OR_MISSING_FILES` failure modes |
| Production Pickup verification remains fail-closed | `PickupVerificationStatusTest.productionUnavailableScreenDoesNotInviteNonfunctionalPinEntry` + `driver_trip_primary_button` disabled |

No deliberately defective production variant was committed; device negative controls are fixture-driven scenarios only.
