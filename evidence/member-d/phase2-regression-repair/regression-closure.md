# Member D — Phase 2 regression closure (R-01 … R-07)

Candidate lineage: published WIP checkpoint `fcef976` (30 commits ahead of `main`
`f32aa6b`), repaired on `leader/repair-d-phase2-regression`.

## Scope and result summary

| Item | Result | Evidence |
|---|---|---|
| R-01 contrast | 5/5 previously failing identities PASS; palette proof added | [contrast-regression.md](contrast-regression.md), `platform/a11y-focused-1080x1920-420/` |
| R-02 resize | both positive cases + no-op negative control PASS on both profiles | [resize-regression.md](resize-regression.md), `platform/resize-*.xml`, `platform/resize-root-cause-observation.txt` |
| R-03 historical restoration | 10 documents restored byte-identically; addendum added | [historical-restoration.md](historical-restoration.md) |
| R-04 dual-hash reconciliation | 372/373/320/53/231/10/241 all match | `historical-restoration-ledger.json` |
| R-05 Accept liveness | bounded explicit same-operation retry; 16 required scenarios pass | [accept-liveness.md](accept-liveness.md) |
| R-06 result retention | run-specific directories; XML preserved before reruns | [evidence-and-validator.md](evidence-and-validator.md) |
| R-07 validator controls | duplicate path + missing repository reference tests added; 10/10 | [evidence-and-validator.md](evidence-and-validator.md) |

## Environment

- Device: API 36 (`sdk_gphone64_x86_64`), physical 1080x1920, density 420, font scale 1.0,
  software renderer (`swiftshader_indirect`, AVD `D_PHASE2_REPAIR`).
- Second resize profile: `wm size 1920x720` + `wm density 320` override, restored to
  physical afterwards (dumps in a separate run directory).
- Raw run directories (outside Git): `D:/d-phase2-regression-repair-runs/`.

## Complete regression totals

| Gate | Command / source | Result |
|---|---|---|
| Presentation connected (full) | `:presentation:connectedDebugAndroidTest` on 1080x1920@420 swiftshader, 6m50s | **196/196 tests, 0 failures, 0 errors, 0 skipped, exit 0** (`platform/presentation-connected-full.xml`, `platform/presentation-connected-summary.json`) |
| Core accessibility class | included above | 40/40 PASS (five previously failing identities included) |
| Strict a11y negative control | included above | PASS (planted 24dp unlabeled clickable detected) |
| JVM unit suites | `:domain:test :data:test :presentation:test :app:test --rerun-tasks --no-build-cache` | **745/745 tests, 0 failures, 0 errors, 0 skipped** — domain 62, data 218, presentation 437, app 28 (`platform/jvm-summary.json`) |
| App connected | `:app:connectedDebugAndroidTest` on 1080x1920@420 | **6/6 PASS** (`platform/app-connected-final.xml`) |
| Recovery oracle | `android/scripts/test/test-driver-recovery-oracle.py` | **19/19 PASS** (`platform/recovery-oracle.txt`) |
| Wrapper contracts | `android/scripts/test/w09-harness-contract/run-wrapper-contract-tests.ps1` | **45/45 PASS** (`platform/wrapper-contracts.txt`) |
| Evidence validator tests | `android/scripts/test/test-member-d-evidence-validator.py` | **10/10 PASS** (8 existing + duplicate path + missing repository reference) |
| Lint | `:app:lintDebug` | PASS (0 errors, 34 warnings; `platform/lint-results-debug.txt`) |
| Debug build | `:app:assembleDebug` | PASS |
| R8 release build | `:app:assembleRelease` with injected disposable test signing | PASS, APK `da3731be…` SHA-256, cert `eedb308f…`, mapping/configuration/seeds/usage present (`platform/release-apksigner.txt`) |
| R8 startup smoke | cold install + launch on API 36 | PASS, COLD 801 ms, Auth Shell texts verified via uiautomator and screenshot, 0 crash lines (`platform/build-and-lint.json`, `platform/release-startup.png`) |
| R8 full runtime | — | **PARTIAL** (startup Auth Shell only) |

Production recovery scenarios (real `am force-stop`, new PID, fixture canonical
repositories, no authenticated backend): `DRIVER_OFFER` PASS, `DRIVER_ACCEPTED` PASS,
`DRIVER_CHANGED_IDENTITY` and `DRIVER_REFETCH_SKIPPED` REJECTED_AS_EXPECTED with the exact
oracle reasons (`platform/recovery-scenarios.json`). Location permission was intentionally
not granted for those probes so recovery cannot auto-start capture; FGS absence and zero
business mutations are asserted by the oracle.

## Historical restoration

All recomputed counts match the review baseline and are recorded in
`historical-restoration-ledger.json`:

- 372 manifest entries, 373 original worktree files, 320 Git files, 53 ignored receipts;
- 231 line-ending-only rows verified by the actual byte transformation;
- 10 restored documents byte-identical to historical blobs;
- 241 pre-restoration differences (231 + 10);
- historical manifest and original-byte archive preserved unchanged.

## Honest limitations (unchanged)

```text
PickupChallenge / VerifyPickupPin: A/C dependency
Current Offer / Reject / expiry: B dependency
Identity / authenticated credentials: C dependency
Manual TalkBack: D manual acceptance pending
Authenticated two-device E2E: NOT_RUN
Landscape IME: NOT_PROVEN
R8 full runtime: PARTIAL
Issue #98: OPEN
Team G1/M2: NOT_PROVEN
W15 entry: BLOCKED
Production Accept/relay: NOT_AUTHORIZED until B/C prerequisites exist
```

## Security

No credentials, JWTs, clear PINs or private signing keys are committed. The disposable
release test keystore and its password live outside Git under the run directory; the
committed APK is test-signed only. The new evidence directory contains no Git-ignored
receipts.
