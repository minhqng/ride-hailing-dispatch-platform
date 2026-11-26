# Recovery oracle: before and after (F-02)

## Reproduced defect (old candidate `bb34a69`, before repair)

Retained historical receipt:
`evidence/member-d/w12-w13-acceptance-closure/w13/harness/process-kill-summary-DRIVER_MISSING_MARKER-20261125-102401.md`

Observed in that receipt after a real `am force-stop` and relaunch:

```text
plan=DriverDefault(driverStateValidated=true, assignedTripId=null) assigned=none
driverStatus=AVAILABLE ... ui=Accepted
trip=00000000-0000-0000-0000-00000000d013 (scenario constant) ... canUnable=true
destination=DriverHome
LOCAL_RECOVERY_PROOF: PASS
```

Source causes in the old debug probe:
- `DriverRecoveryProbeActivity` constructed `DriverTripViewModel` with constant scenario trip/driver/reservation identities even when no assignment existed;
- identity/version reporting echoed those constants, so expected and actual observations shared one source;
- "destination" was a computed string, not an observed `NavController` destination;
- the PowerShell harness accepted `assigned=none` together with a rendered Accepted screen as PASS.

Classification: the defect is in the recovery **oracle** (fixture reporting + harness assertions). No independent production-coordinator defect was established.

## Repaired oracle (this branch)

Device probe (`android/app/src/debug/.../DriverRecoveryProbeActivity.kt`, rewritten):

- hosts the real `RideHailingNavHost` + `StartupRecoveryCoordinator` with explicitly labelled fixture repositories (`fixtureAuthority=true`, `authenticatedBackend=false`);
- emits events at independent observation points: `startup` (plan, role, session, driver reads), `driverRead` (identity fields returned by the repository), `tripRead` (returned identity/state/version), `offerRead`, `navigation` (actual `NavDestination`, route argument, accept dispatch count, mutation counts, coordinator state), `mutation`;
- observes the actual DriverHome UI and taps the real active-trip affordance when present;
- generates all resource identities per seed (`UUID.randomUUID()`), never constants.

Validation (`android/scripts/driver-recovery-navigation-proof.py`, `validate_observations`) rejects:

- `INCOMPLETE_PROOF`, `ADB_OBSERVATION_FAILED`, `FGS_OBSERVATION_FAILED`, `PID_OBSERVATION_FAILED`;
- stale trip UI on a missing/absent assignment (`STALE_TRIP_UI`);
- any measured Accept dispatch during recovery (`ACCEPT_REPLAY`), including a `null`/uninstrumented counter;
- business mutation replay (`BUSINESS_MUTATION_REPLAY`);
- role/session/identity drift (`WRONG_ROLE`, `WRONG_SESSION`, `WRONG_DRIVER_IDENTITY`);
- skipped canonical refetch (`CANONICAL_REFETCH_SKIPPED`), wrong actual route (`WRONG_ACTUAL_ROUTE`);
- wrong trip/reservation/round (`WRONG_TRIP_IDENTITY`, `WRONG_RESERVATION`, `UNEXPECTED_MATCHING_ROUND`);
- stale/incorrect trip presentation (`WRONG_TRIP_UI`) and an enabled Start while unverified (`UNVERIFIED_START_ENABLED`);
- canonical-evolution checks: continuity by default, convergence only for `SUPERSEDED/TERMINAL/CANONICAL_CHANGE`.

Discriminating unit tests: `android/scripts/test/test-driver-recovery-oracle.py` — 19 tests, including the historical defective missing-assignment Accepted screen (`test_original_defective_missing_assignment_accepted_screen` → rejected) and `test_counter_not_instrumented_is_not_zero`.

The old PowerShell driver-recovery assertions are no longer the authority; the harness now routes Driver recovery scenarios through the Python proof. Historical wrapper contracts (45) still pass.
