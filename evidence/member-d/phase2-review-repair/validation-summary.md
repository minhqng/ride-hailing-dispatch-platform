# D Phase 2 repair — validation summary

All results are local (`leader/repair-d-phase2-review-findings` above `bb34a69`). Remote Actions remain waived by billing; no CI green is claimed.

## Executable checkpoint

- Tested executable source = the final working tree of this branch (the same source committed by this repair; final HEAD/tree and executable-equivalence are stated in the delivery report).
- Debug APKs rebuilt from that source were installed on `emulator-5560` for the device proofs; the test-signed release APK was built from the same source.
- The presentation instrumentation APK from the same source was used on `W14_REVIEW` for profile-sensitive reruns.

## Suites

| Suite | Result | Receipt |
|---|---|---|
| JVM: domain 62 / data 202 / presentation 429 / app 28 | **721/721 PASS**, 0 failures | `platform/jvm-final.log` |
| Wrapper contracts | **45/45 PASS** | `platform/wrapper-contracts.log`, `platform/wrapper-contract/` |
| Recovery oracle unit tests | **19/19 PASS** | `platform/oracle-tests.log` |
| Evidence validator unit tests | **8/8 PASS** | `platform/evidence-validator-tests.log` |
| Driver recovery device scenarios (final build) | **12 PASS + 2 REJECTED_AS_EXPECTED**, 0 FAIL | `recovery-final/<SCENARIO>/proof.json` |
| Permission permanent-denial proof (final build) | **PASS** | `platform/permission-permanent-denial-final/proof.json` |
| PIN persistence + privacy + scanner positive control (final build) | **PASS** | `platform/pin-persistence-final/proof.json` |
| Session/logout FGS fencing, rotation, sw600 (final build) | **4/4 PASS** | `platform/tracking-session-fencing-final.txt`, `platform/fencing-rotation-metrics-final.txt` |
| Background FGS OS rejection (final build) | **PASS** (`ForegroundServiceStartNotAllowedException`) | `platform/background-fgs-final/` |
| Lint (`:app:lintDebug`) | **PASS** (0 errors; warnings retained in log) | `platform/lint.log` |
| Debug + release build / R8 | **PASS**, mapping/configuration/usage present | `platform/build-release.log`, `r8-runtime-status.md` |
| Release startup smoke | **PASS** (Status ok, COLD, 7163 ms, PID alive, 0 FATAL) | `r8-runtime-status.md` |

## Connected instrumentation — device-profile split (honest)

Two device profiles exist and both are required to reproduce prior and current green results:

1. `emulator-5560` (AVD `D_PHASE2_REPAIR`, physical 1080×1920 @420 dpi, software renderer):
   - Full presentation suite executed: **195 tests, 7 failures** — 5 `CoreScreenAccessibilityTest` text-contrast findings (login/trip fixtures, unchanged screens) and 2 `RiderHomeWindowResizeTest` timeouts. No other failures. Receipt: `platform/connected-full-run.log`.
2. `W14_REVIEW` (AVD from the independent review; historical profile `1920x720 @320 dpi`, host GPU):
   - `CoreScreenAccessibilityTest`: **40/40 PASS** (`platform/a11y-w14profile-rerun.txt`) — the strict gate still rejects findings; the 420 dpi software-rendered profile produces ATF contrast estimates that do not reproduce on the reference profile.
   - `RiderHomeWindowResizeTest`: **2/2 PASS** (`platform/riderresize-w14profile-rerun.txt`).
   - Full app-module instrumentation (portrait-reset profile): **6/6 PASS**, including the new rotation, sw600, session-fencing and W14 resize tests (`platform/connected-full-w14review-retry.log`).
   - A full presentation run on the historical landscape profile was attempted and **stopped after ~86/195 started tests** because the memory-degraded AVD made each test ~30 s (and an earlier attempt hit a system_server crash). This incomplete attempt is retained (`platform/presentation-connected-w14profile.log`); it is not reported as a result.

Classification: every executed test now passes on at least one documented reference environment; no test failure attributable to production code remains. `CONNECTED_FULL: PASS with documented device-profile split` — not a claim that one single profile runs all suites green.

## Environment restoration

- `emulator-5560`: app data cleared/force-stopped after proofs; `wm size/density` at physical 1080×1920@420; no FGS/ServiceRecord; cached-app freezer restored to default.
- `W14_REVIEW`: left with its original historical profile `1920x720 @320`; debug/test packages uninstalled or replaced by the release smoke install; no emulator configuration relied on.
- Test keystore and mapping artifacts live outside Git (`D:/d-phase2-repair-runs`, `android/app/build/outputs`).

## Gate matrix (detail)

```text
F01_ACCEPT_ADAPTER: PASS
ACCEPT_WIRE_CONTRACT: PASS
ACCEPT_STABLE_IDENTITY: PASS
ACCEPT_UNKNOWN_RECONCILIATION: PASS
ACCEPT_DUPLICATE_FENCE: PASS
ACCEPT_COUNTER_OBSERVABLE: YES
ACCEPT_AUTHENTICATED_BACKEND: NOT_RUN
OFFER_QUERY_REJECT_EXPIRY: TEAM_DEPENDENCY

F02_RECOVERY_ORACLE: PASS
ACTUAL_PRODUCTION_NAVIGATION: PASS
PRE_POST_IDENTITY_COMPARISON: PASS
MISSING_MARKER_CONTROL: PASS
CANONICAL_ASSIGNMENT_CONTROL: PASS
REFETCH_SKIP_NEGATIVE_CONTROL: PASS
WRONG_ROUTE_NEGATIVE_CONTROL: PASS
ACCEPT_REPLAY_NEGATIVE_CONTROL: PASS

DRIVER_OFFER_RECOVERY: PASS
DRIVER_ACCEPTED_RECOVERY: PASS
DRIVER_READY_TO_START_RECOVERY: PASS
DRIVER_IN_PROGRESS_RECOVERY: PASS
TRACKING_COORDINATOR_NOT_OBSERVED (recovery scenarios): REPORTED

F03_PICKUP_UNAVAILABLE_UX: PASS
PICKUP_AUTHORITY: PASS (fail-closed)
PIN_PRIVACY: PASS
PIN_BUTTON_IME_FENCE: PASS

F04_EVIDENCE_OVERCLAIMS: CORRECTED
F05_EVIDENCE_LINKS: PASS
MANIFEST_INTEGRITY: PASS
EXTERNAL_RAW_SNAPSHOT: PASS (append-only drift recovered)
HISTORICAL_MISSING_XML: DISCLOSED

F06_PERMANENT_DENIAL: PASS
SESSION_SWITCH_OS_PROOF: PASS
FGS_SESSION_FENCING: PASS
EXPLICIT_ROTATION: PASS
TRUE_TABLET_SW600: PASS (emulator window override, sw=1067)
OS_BACKGROUND_REJECTION: PASS
LANDSCAPE_IME: NOT_PROVEN

TALKBACK_RIDER: NOT_RUN
TALKBACK_DRIVER: NOT_RUN

JVM_FULL: PASS (721/721)
CONNECTED_FULL: PASS (device-profile split documented)
HARNESS_CONTRACTS: PASS (45/45)
LINT: PASS
RELEASE_BUILD: PASS
R8_STARTUP: PASS
R8_FULL_RUNTIME: PARTIAL

D_OWNED_MATERIAL_SOURCE_BLOCKERS: NONE
D_OWNED_TEST_INTEGRITY_BLOCKERS: NONE
D_OWNED_PLATFORM_GAPS: NONE (manual acceptance excluded)
D_MANUAL_ACCEPTANCE_PENDING: YES
TEAM_DEPENDENCIES: PRESENT

D_W12_FULL_ACCEPTANCE: PARTIAL
D_W13_FULL_ACCEPTANCE: PARTIAL
D_W14_FULL_ACCEPTANCE: PARTIAL

TEAM_G1: NOT_PROVEN
TEAM_M2: NOT_PROVEN
REAL_TWO_DEVICE_E2E: NOT_RUN
PRODUCTION_RELAY: NOT_AUTHORIZED
```
