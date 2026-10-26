# W10 runtime contract repair

Status: stopped at the requested architecture decision barrier; no runtime implementation started.

Outcome: close the four W10 runtime seams on the exact quality candidate, retaining member history and canonical authority, then produce an immutable candidate for a fresh independent review.

Constraints: local Git only; new leader worktree; preserve the quality checkpoint, main, member originals, W11 and later refs; no fabricated identity, pickup verification or settlement; no cross-service database writes; no W11 business implementation or production relay activation.

Non-goals: reconstruct W10, deploy, publish a PR, merge, rewrite member commits, or implement Ride Rescue.

Acceptance: authenticated and assignment-scoped runtime interfaces; durable acceptance producer and lifecycle recovery; real Android repository calls; all 18 requested scenarios mapped to actual proof layers; required backend and Android gates on final source; independent review in the next session.

| Phase | Status | Dependency / evidence |
|---|---|---|
| Verify refs, worktrees, candidate and authors | Complete | [Preflight](reports/preflight-snapshot.json), [worktrees](reports/worktree-status.json), [ledger](reports/inherited-commit-ledger.txt) |
| Inspect canonical W10 and source boundaries | Complete for architecture gate | [ADR](reports/architecture-decision.md) |
| Resolve production Start precondition scope | Awaiting leader decision | Canonical verified pickup versus W10 placeholder; ADR decision request |
| Implement transport, producer, scoped APIs and Android | Not started | Requires resolution of preceding scope decision |
| Behavioral/infrastructure and full validation | Not run | Requires implementation; inherited results are not fresh evidence |
| Immutable candidate and fresh independent review | Not ready | [Session report](reports/build-report.md) |

Do not weaken RHI-022 or claim successful production Start while this decision is pending. Resume from this branch without replaying the ten original member commits or six existing leader corrections.
