# D Phase 2 targeted review repair

Status: COMPLETE. Local repair candidate ready for a fresh independent review.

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

Repair commits (local, truthful lineage identity):

1. `feat(android): integrate driver accept command transport` — F-01.
2. `test(android): drive production driver recovery navigation` — F-02.
3. `fix(android): clarify unavailable pickup verification` — F-03.
4. `test(android): prove permission session and window platform behavior` — F-06.
5. `docs(android): correct phase 2 evidence and freeze repair receipts` — F-04/F-05 plus all receipts.

Results:

- Full JVM 721/721; wrapper contracts 45/45; oracle unit tests 19/19; evidence
  validator tests 8/8.
- Driver recovery: 14 device scenarios on the final build — 12 PASS,
  2 REJECTED_AS_EXPECTED (device negative controls), preserved earlier attempts.
- Permission permanent denial/Settings/grant recovery: PASS; PIN persistence +
  scanner positive control: PASS; session/logout FGS fencing, explicit
  rotation and sw600: 4/4 PASS; OS background-FGS rejection: PASS.
- Connected: app suite 6/6 PASS; presentation suite 195 executed with only
  device-profile artifacts (ATF contrast estimates and resize timeouts at
  1080×1920@420 + software rendering), each re-proven green on the historical
  `W14_REVIEW` profile; the full run on that profile was stopped for severe
  slowdown and is retained, not claimed.
- Lint PASS; debug+release build PASS; R8 packaging/debug-exclusion PASS;
  release startup smoke PASS (7 163 ms cold, one degraded-device observation).
- Evidence manifest: 544 files + 1 external, validator PASS.
- Manual TalkBack, landscape IME, two-device E2E, authenticated Accept runtime
  and production relay remain honestly pending/not authorized.

## Rollback

No executable rollback is required; original branches and worktrees remain
untouched and the repair branch is additive.
