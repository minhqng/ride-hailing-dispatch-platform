> Historical record corrected during Phase 2 repair. See the superseding [correction ledger](../phase2-review-repair/historical-evidence-corrections.md). Original bytes remain in the repair snapshot.

# Phase 2 task matrix

Source candidate: Phase 2 worktree at the tested source checkpoint recorded in
`validation/validation-summary.json`. Authority fixtures are labeled per row;
no row claims authenticated backend proof.

## W12

| Task | Phase 2 classification | Implementation / proof | Remaining external prerequisite |
|---|---|---|---|
| D-W12-01 | TEAM_DEPENDENCY | No Rider challenge fetch/PIN display exists on the Rider side. D owns only the platform/accessibility pattern. | A-W12-M07 + A challenge read. |
| D-W12-02 | DONE_AND_PROVEN | `PickupPinEntry`: numeric policy, masking, clear, accessible labels, IME-safe; tests. Duplicate-submit latch added. | Production wiring needs A-W12-M03. |
| D-W12-03 | TEAM_DEPENDENCY | No VerifyPickupPin route/schema; no Android transport. Start still 412. | A-W12-M03/M06. |
| D-W12-04 | DONE_AND_PROVEN (typed presentation) | Canonical states mapped and rendered: Editing, Submitting, Verified, Wrong, Expired, Revoked, Refreshing. Failure states are reachable only from typed test outcomes; no HTTP mapping. | Real outcome feed from A. |
| D-W12-05 | TEAM_DEPENDENCY | Duplicate canonical success requires the real verification response. The component now blocks duplicate dispatch for the same PIN. | A-W12-M04. |
| D-W12-06 | DONE_AND_PROVEN (client guard) | `TripStartGuard` + ViewModel test seam require Verified; every other state disables Start. | Server-side positive Start (A-W12-M06). |
| D-W12-07 | DONE_AND_PROVEN | Existing invalidation tests: different Driver, reservation, round, Rescue, session. | Server-side revoked challenge proof. |
| D-W12-08 | DONE_AND_PROVEN (process-death) | `DRIVER_READY_TO_START` real force-stop: clear PIN reset to 0/6, local Verified lost, Start disabled after relaunch; no implicit verify/start. | Authenticated READY_TO_START with a real challenge. |
| D-W12-09 | DONE_AND_PROVEN (local paths) | Static audit + runtime logcat/storage/UI leak checks with a synthetic PIN; no PIN in logs, storage or artifacts. | C server/notification privacy review. |
| D-W12-10 | DONE_AND_PROVEN | Real IME test asserts submit above the IME and form restoration on back. | Landscape IME limitation tracked separately (`platform/landscape-ime.md`). |
| D-W12-11 | TEAM_DEPENDENCY | Wrong/expired/replayed/revoked E2E needs the challenge service. Presentation fixtures exist but are not E2E. | A-W12-M05/M06. |
| D-W12-12 | DONE_AND_PROVEN | Compose semantics/accessibility tests, including strict a11y surfaces. | Manual TalkBack remains `platform/talkback-status.md`. |
| D-W12-13 | DONE_AND_PROVEN | This evidence pack and the dependency packet. | Canonical integration evidence requires A/C. |

## W13

| Task | Phase 2 classification | Proof |
|---|---|---|
| D-W13-01 | DONE_AND_PROVEN | Extended harness: serial selection, transport-confirmed PID absence, bounded polls, exact emulator, cleanup, nonzero exit; 45 wrapper contracts pass. |
| D-W13-02 | DONE_AND_PROVEN (fixture, historical) | Rider MATCHING receipt retained; rerun receipt under `w13/harness/`. |
| D-W13-03 | DONE_AND_PROVEN (fixture, historical) | Rider RECOVERING receipt retained; no rescue signature fabricated. |
| D-W13-04 | DONE_AND_PROVEN (fixture) | Driver AVAILABLE and ACTIVE_FGS receipts retained; no ghost FGS after force-stop. |
| D-W13-05A | DONE_AND_PROVEN (fixture, query-only) | `DRIVER_OFFER` force-stop: new PID, plan has no assignment, offer refetched, no cached offer treated as assignment; Accept/Reject `NOT_INSTRUMENTED` (no wire). Expiry `NOT_IN_PORT`. |
| D-W13-05B | DONE_AND_PROVEN (fixture) | `DRIVER_ACCEPTED`: same trip/reservation/round/assignment after new PID; zero Accept/Start/Complete replay; superseded control fails closed. |
| D-W13-06 | DONE_AND_PROVEN (fixture) | `DRIVER_READY_TO_START`: clear PIN not restored, Verified not restored, Start disabled without current server verification. |
| D-W13-07 | DONE_AND_PROVEN (fixture) | `DRIVER_IN_PROGRESS`: Driver role, ON_TRIP, same trip/round, zero Start/Complete/online/offline replay, truthful Stopped tracking, FGS absent. This is not the Rider IN_PROGRESS case. |
| D-W13-08 | DONE_AND_PROVEN (API 36) | Final connected runs: predictive back/gesture/dialog/back tests with command counters. |
| D-W13-09 | DONE_AND_PROVEN (component/window) | Insets/edge-to-edge tests inside the final connected runs; full device-wide matrix remains `platform/api36-platform-matrix.md`. |
| D-W13-10 | DONE_AND_PROVEN (instrumented) | In-place resize and recreation tests; no duplicate commands; app FGS resize tests. |
| D-W13-11 | PARTIAL | Local RecoveryRequired/foreground-only tests, real FGS start/stop and ghost-FGS absence; OS background-start rejection `NOT_RUN` (never observed). |
| D-W13-12 | DONE_AND_PROVEN | Harness receipts, summaries, logs and manifest. |

## W14 residual

| Item | Status |
|---|---|
| Automated a11y/insets/gesture/resize | PASS in final connected runs |
| Manual TalkBack Rider/Driver | NOT_RUN (requires human observer) |
| API 36 predictive back/edge-to-edge/resizable | PASS within instrumented scope; see matrix |
| Landscape IME | see `platform/landscape-ime.md` |
| Permission/FGS OS matrix | see `platform/permission-matrix.md`, `platform/fgs-lifecycle.md` |
| R8 runtime | see `platform/r8-runtime-status.md` |
