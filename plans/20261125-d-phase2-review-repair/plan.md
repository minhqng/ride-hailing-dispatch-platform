# D Phase 2 targeted review repair

Status: IMPLEMENTATION AND DEVICE PROOFS COMPLETE; final regression/build/evidence freeze in progress.

## Outcome and acceptance

Close the supplied F-01–F-06 findings on a new branch directly from
`bb34a69dac1b6c037c531ddf3fd718b52df28aaa`. Preserve all 24 inherited
commits, original worktrees, and historical evidence. Ready means implemented
Accept transport and fencing, production-navigation recovery observations,
honest Pickup verification UX, verified evidence, and all feasible platform
proofs followed by final regression. Missing mandatory proof must stay pending.

## Constraints and non-goals

Local only. No push, PR mutation, merge, tag, rebase, squash, amend, or history
rewrite. Do not start W15, invent Offer/Pickup/session authority, or weaken
business invariants. Do not reopen verified W14 source without a regression.

## Execution record

- F-01: Accept domain port, DTOs, Retrofit endpoint, durable attempt store,
  bounded authority and Real adapter; ViewModel fencing; production fail-closed
  wiring; 12 data + 8 presentation new JVM tests pass.
- F-02: recovery probe rewritten to drive production NavHost/coordinator with
  labelled fixtures; Python oracle + 19 discriminating tests; 14 device
  scenarios (12 PASS, 2 REJECTED_AS_EXPECTED, 0 FAIL) with preserved attempts;
  historical defective missing-marker receipt and oracle unit control.
- F-03: production pickup-unavailable copy + Start guard preserved; button/IME
  single-dispatch, clear re-arm, PIN persistence (real process death) + scanner
  positive control pass on device.
- F-04/F-05: additive correction ledger, preserved original bytes, recomputed
  counts, append-only external drift recovered as a verified prefix, bounded
  manifest validator + 8 tests.
- F-06: permission permanent denial + Settings + grant recovery, session/logout
  FGS fencing, explicit rotation, true sw600, and a genuine OS background-FGS
  rejection; TalkBack/IME/two-device remain honestly pending.
- Regression so far: full JVM 721/721; wrapper contracts 45/45; connected suites
  re-run on the historical host-GPU AVD `W14_REVIEW` after a software-renderer
  accessibility artifact on `D_PHASE2_REPAIR` was isolated; app-module suite
  re-run on the portrait-baseline AVD.

## Pending in this session

- Final lint, debug/release build, R8 startup smoke.
- Final evidence manifest generation and validation on the frozen tree.
- Local commits with truthful identity and the mandatory final report.

Rollback: no executable rollback is required; original branches and worktrees
remain untouched and the repair branch is additive.
