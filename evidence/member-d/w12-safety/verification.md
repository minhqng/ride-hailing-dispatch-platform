# W12 Local Hardening — Verification Record

Baseline: `a4eef668f17b6b87e2c5219a3b423f6e9b67a731` (PR #102 remote head, re-verified
via `git ls-remote` at run start; main still `f32aa6b14c441650242d603b039bf1f096861bd8`).
Local branch: `feature/D-W12-pin-safety-local` in an isolated worktree; the PR branch
checkout and all other worktrees untouched. **No commit, push, PR update or merge in
this run.** The candidate is uncommitted working-tree content only.

## Hot-file receipt

```
FILE: android/presentation/src/main/java/dev/ridehailing/mobile/presentation/driver/trip/DriverTripViewModel.kt
OWNER: Member D — Android Driver Experience (shared driver-trip UI state)
CONFIRMED DEFECT: Verified pickup state survives same-driver assignment-context
  changes (reservationId / matchingRound); a superseded-round challenge still
  enables canStartTrip and emits StartTrip (artifacts/repro-results.xml, 2 FAILED).
MINIMUM CHANGE: +23 lines — capture reservationId+matchingRound when Verified is
  set; invalidate verification at the top of mapSnapshotToUiState when the
  canonical snapshot context differs. No signature, navigation or domain change.
ALTERNATIVE: Add matchingRound to domain TripStartGuard — rejected: domain hot
  file, shared contract change, and stale UI verification would still render.
REGRESSION RISK: Over-invalidation on benign refresh — covered by the
  same-context control test; full existing suite re-run GREEN.
PROOF: Reproduction tests flip GREEN; control stays GREEN; 675 JVM + 85
  instrumented tests pass.
```

The debug-only `AndroidManifest.xml` addition (+3 lines, `exported=false` test host)
follows the existing RiderHome lifecycle-test pattern; it ships only in the debug
variant and is not a production surface.

## Executable proof

Two-direction defect proof (tests fail without the fix, pass with it):

1. Pre-fix, unmodified source at `a4eef66`:
   `:presentation:testDebugUnitTest --tests "...DriverTripViewModelTest"` →
   **exit 1, 38 tests, 2 failed** — exactly the two new reproduction tests;
   same-context control passed. Failure signatures:
   - reservation test: `expected:<Unverified> but was:<Verified(challengeId=ch-round1, ...)>`
   - round test: `AssertionError` at `assertFalse(canStartTrip)` — Start was enabled
     with a superseded-round challenge.
   Evidence: `artifacts/repro-prefix.txt`, `artifacts/repro-results.xml`.
   Disclosure: the fourth new test (different-driver takeover) was added **after**
   this pre-fix reproduction run; it guards pre-existing Superseded behavior and
   passes without the fix, so it is a regression guard, not a defect reproduction.
2. Post-fix: same command → **exit 0, 39 tests, 0 failures**
   (`artifacts/fix-vm-run.txt`, `artifacts/fix-vm-results.xml`).

## Gate commands and results (final working-tree content)

| Command | Exit | Result |
|---|---|---|
| `:domain:test` | 0 | 61 tests, 0 failures |
| `:app:testDebugUnitTest` | 0 | 28 tests, 0 failures |
| `:data:testDebugUnitTest` | 0 | 190 tests, 0 failures |
| `:presentation:testDebugUnitTest` | 0 | 396 tests, 0 failures (392 prior + 4 new) |
| `lint` | 0 | all modules clean |
| `:app:assembleDebug` | 0 | APK built |
| `:app:assembleRelease` | 0 | APK built |
| `:presentation:assembleDebugAndroidTest` | 0 | test APK built |
| `:presentation:connectedDebugAndroidTest` | 0 | **85 tests, 0 failures, 0 skipped** (84 prior + 1 new recreation test) |

JVM aggregate log: `artifacts/jvm-gates.txt` (BUILD SUCCESSFUL, 291 actionable tasks).
Per-class test totals derived from the module result XMLs: `artifacts/test-totals.txt`
(61 + 28 + 190 + 396 = 675, 0 failures).
Connected log: `artifacts/connected-run.txt`; results: `artifacts/connected-results.xml`.

Device: Pixel_8 AVD (`emulator-5554`), Android 16 / API 36, density 420.
`show_ime_with_hard_keyboard` set to 1 for the keyboard-safety tests, reverted to 0
after the run (verified).

## Regression scenarios (Gate D)

| Scenario | Test | Result |
|---|---|---|
| Same Driver, different reservation | `verified pickup state is invalidated when the same Driver receives a different reservation (D-W12-07, RHI-029)` | GREEN (was FAILED pre-fix) |
| Same Driver, newer matching round | `verified pickup state is invalidated when a newer matching round supersedes the challenge (D-W12-06, D-W12-07, RHI-030)` | GREEN (was FAILED pre-fix) |
| Different Driver assignment | `verified pickup state is cleared when another Driver takes over the assignment (D-W12-07, RHI-029)` | GREEN |
| Rescue invalidation | `ConfirmUnableToPickup immediately invalidates local pickup verification (D-W11-06)` | GREEN (existing) |
| Session invalidation | 3 existing session-invalidation tests | GREEN (existing) |
| Stale verification cannot enable Start | both reproduction tests assert `canStartTrip == false` | GREEN |
| No duplicate Start after invalidation | round test calls `startRide()` twice → `startCalls == 0` | GREEN |
| Same-context refresh retains verification (control) | `refresh with unchanged assignment context retains verified pickup state (D-W12-06)` | GREEN |
| PIN not persisted across recreation | `PickupPinEntryRecreationTest.enteredPinIsDiscardedOnActivityRecreation` | GREEN on device |
| No plaintext PIN in Logcat | `artifacts/privacy-scan.txt` | 0 occurrences in 30,470 lines |
| Existing PIN component tests | 18 `PickupPinEntryTest` cases within the 85-test suite | GREEN; component SHA-256 unchanged (`79c7a5db...`) |

## D-W12-08 limitation (exact)

The recreation test proves configuration recreation: a replacement Activity
instance (`activityCreations == 2`) and a fresh composition start with empty input,
disabled actions, and no implicit resubmission. It is **not** OS process-death proof.
The component holds the PIN in `remember`-only state — no `rememberSaveable`,
SavedStateHandle, bundle, disk or ViewModel persistence path exists — so no plaintext
can survive process destruction by construction. An executable process-death proof
of the production Driver trip flow is NOT_RUN: it requires an authenticated backend
session and the W12 server challenge integration (TEAM_DEPENDENCY).

## Source hygiene

Changed/new files scanned: no AI/agent names, no generated-by attribution, no
co-author trailers, no prompt/session history, no local personal paths, no
PIN/token/secrets (deterministic test fixtures only). Requirement IDs (RHI-029/030,
D-W12-xx) used in comments/tests per convention. Kotlin compiler session artifacts
(`android/.kotlin/sessions/*.salive`) may appear during builds; they are not
gitignored and must never be staged (the directory is empty at final revalidation).
Machine hostname in `repro-results.xml` and `fix-vm-results.xml` sanitized to
`REDACTED` (XML-safe; see evidence-integrity repair below).

## Independent review (fresh read-only reviewer context)

Verdict: **GREEN** — no BLOCKER/HIGH/MEDIUM findings. Dispositions:
- LOW (residual `verifiedAssignmentContext` on Unverified paths): reviewer traced
  and rejected as inert — context is consulted only when `isVerified`, and every
  Verified assignment recomputes it. No code change (no speculative cleanup after GREEN).
- LOW (post-fix/JVM counts not retained): repaired — `artifacts/fix-vm-results.xml`
  (39/0) and `artifacts/test-totals.txt` (per-class derivation) added.
- LOW (fourth-test timing undisclosed): repaired — disclosure added above.
- TEAM_DEPENDENCY: server VerifyPickupPin / production process-death proof — standing.
Repairs were evidence-only; no source file changed after the gate runs, so the
GREEN verdict stands without a code re-review.

## Git normalization proposal (AUDIT ONLY — not executed)

Inherited offending commit (tip of PR #102):

```
a4eef668f17b6b87e2c5219a3b423f6e9b67a731
docs(android): record W12 PIN presentation verification evidence
```

Verified facts:
- All three commits (`7151234`, `a212f46`, `a4eef66`) have subject-only messages —
  no bodies, no trailers, no AI attribution. Author/committer on all three:
  `giaback <dlbach2005@gmail.com>` (matches current git config).
- Ancestry: `f32aa6b (main) → 7151234 → a212f46 → a4eef66`.
- Only two branches contain `a4eef66`: `feature/D-W12-pin-entry-presentation`
  (remote PR branch) and the local `feature/D-W12-pin-safety-local`. No upper
  branch depends on these SHAs.
- `a4eef66` is the tip: rewording it changes **only its own SHA**; the source tree
  is byte-identical; `7151234` and `a212f46` are preserved.

Proposed corrected subject:

```
docs(android): record pickup PIN presentation verification evidence
```

Minimal later delivery sequence (requires separate explicit authorization):

```
# in the PR worktree (feature/D-W12-pin-entry-presentation checked out at a4eef66)
git commit --amend -m "docs(android): record pickup PIN presentation verification evidence"
# amend preserves the original author; committer = current config (same identity)
git push --force-with-lease=feature/D-W12-pin-entry-presentation:a4eef668f17b6b87e2c5219a3b423f6e9b67a731 \
    origin feature/D-W12-pin-entry-presentation
```

Effects: PR #102 head updates automatically; CI must rerun on the rewritten head
(tree unchanged, so results are expected to match, but prior check runs attach to
the old SHA). The local hardening branch is based on the old `a4eef66`; at delivery
time its diff must be replayed onto the rewritten tip (rebase or re-apply), which
is a separate authorized step. No other history operation is needed.

## Final local revalidation (Gate I)

Final working tree: 3 modified files (+136 insertions, 0 deletions), 2 new source
files, 11 evidence files. `git diff --check` clean. No source file changed after
the gate runs (only evidence additions/repairs). Remote re-verified unchanged at
final check: main `f32aa6b...`, PR branch `a4eef66...`; PR worktree clean.

SHA-256 of the final source candidate:

```
b374f0e091de04564bc40bd814c6e760a21cbda1007aa3d4ce842fac79da128b  DriverTripViewModel.kt
f9ed140d0aa9c5eee6d5593890c07096b9a996c39d266482b8d494fb0f08d360  DriverTripViewModelTest.kt
d2dd7f4b23c6486e73144715399da5d10fb45e64d27fd15de5204ebbc0bd90d9  debug/AndroidManifest.xml
4f0451c10cbe7c87b4f6fa575409a64dac4ac4d71108a3d2f7f05da9799a98a4  PickupPinRecreationTestActivity.kt
a6d86d1511e9e54034970b5c23f7d582b1f564ab16c0cf80946fc26637e3e950  PickupPinEntryRecreationTest.kt
79c7a5dbf8d4cf980fa870bf176a25f21ce981175c9a663e6ba1c79f7c12fb9c  PickupPinEntry.kt (unchanged from PR #102)
```

## Evidence-integrity repair (2026-11-18, external review MEDIUM-01/02)

External review verdict on the handoff package: REPAIR REQUIRED — EVIDENCE ONLY.
Implementation and tests untouched (all six source SHA-256 above re-verified
unchanged after the repair).

MEDIUM-01 — invalid XML (`hostname="<HOST>"`):
- Root cause: the Phase-5 sanitization `sed -i 's/<machine-hostname>/<HOST>/g'`
  was applied in place to the worktree evidence copies; angle brackets are
  invalid inside XML attribute values. Corruption was therefore present in BOTH
  the worktree evidence and the exported ZIP (byte-identical copies).
- Repair: `hostname="REDACTED"` in `artifacts/repro-results.xml` and
  `artifacts/fix-vm-results.xml` (worktree evidence only). No testcase element,
  attribute or outcome changed: both files are byte-identical to their
  pre-redaction originals (session-tmp repro copy; Gradle
  `TEST-...DriverTripViewModelTest.xml`) apart from the hostname token and
  line endings (verified with CR-normalized diff).
- Validation: real XML parser (Python 3.14 `xml.etree.ElementTree`):
  repro 38 tests / 2 failures / 0 errors; fix-vm 39 / 0 / 0;
  connected 85 / 0 / 0 (hostname `localhost`, untouched). All 162 testcase
  identities and outcomes compared equal to the original result XMLs.

MEDIUM-02 — corrupted class identifier in `artifacts/test-totals.txt`:
- Root cause: Gradle itself wrote one result file with a corrupted filename
  (`TEST-dev.rideha-VT79NN9Q46DOC.mobile.presentation.platform.notification.NotificationProposedPayloadCompatibilityTest.xml`);
  the file's internal `testsuite name` and `testcase classname` attributes are
  the correct `dev.ridehailing...NotificationProposedPayloadCompatibilityTest`,
  and the source class exists. The previous totals derivation took class names
  from filenames (`basename "$f" .xml`), propagating the corrupted token.
- Repair: `artifacts/test-totals.txt` regenerated from parsed `<testsuite name>`
  attributes of all 80 original Gradle result XMLs (domain 12, app 3, data 28,
  presentation 37 files). All 80 per-class counts identical to the previous
  derivation except the corrected class name; aggregate confirmed
  61 + 28 + 190 + 396 = 675 tests, 0 failures, 0 errors.
- Full evidence scan for similar corruption: no other corrupted tokens found
  (the only remaining mention of the token is the provenance disclosure in the
  regenerated totals header).

Privacy scan improved: exact plain-substring search (no word boundaries) on the
original 30,470-line Logcat buffer — `123456`: 0, `987654`: 0, `9876`: 2 hits,
both inside the ImeTracker session hash `86987613` (not PIN text). Details in
`artifacts/privacy-scan.txt`.

Fresh independent evidence review (read-only subagent): GREEN-WITH-NOTES — all
seven verification claims PASS. One INFO (literal machine hostname inside the
documented root-cause sed command): repaired by replacing the literal with
`<machine-hostname>` in this prose; no XML or testcase content affected.

## Delivery lock

```
COMMIT_CREATED_THIS_RUN: FALSE
PUSHED_THIS_RUN: FALSE
PR_UPDATED_THIS_RUN: FALSE
GITHUB_WRITE_THIS_RUN: FALSE
MERGED: FALSE
AWAITING_USER_APPROVAL: TRUE
```