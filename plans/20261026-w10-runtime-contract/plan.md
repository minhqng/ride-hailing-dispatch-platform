# W10 runtime contract repair

Status: BUILD complete for the approved safe runtime source scope. Local gates pass; immutable candidate awaits a fresh independent review. Production pickup remains blocked pending W12.

Outcome: close the four W10 runtime seams on the exact quality candidate, retaining member history and canonical authority, then produce an immutable candidate for a fresh independent review.

Constraints: local Git only; new leader worktree; preserve the quality checkpoint, main, member originals, W11 and later refs; no fabricated identity, pickup verification or settlement; no cross-service database writes; no W11 business implementation or production relay activation.

Non-goals: reconstruct W10, deploy, publish a PR, merge, rewrite member commits, or implement Ride Rescue.

Acceptance: authenticated and assignment-scoped runtime interfaces; durable acceptance producer and lifecycle recovery; real Android repository calls; all 18 requested scenarios mapped to actual proof layers; required backend and Android gates on final source; independent review in the next session.

| Phase | Status | Dependency / evidence |
|---|---|---|
| Verify refs, worktrees, candidate and authors | Complete | [Preflight](reports/preflight-snapshot.json), [worktrees](reports/worktree-status.json), [ledger](reports/inherited-commit-ledger.txt) |
| Inspect canonical W10 and source boundaries | Complete for architecture gate | [ADR](reports/architecture-decision.md) |
| Resolve production Start precondition scope | Approved | Append-only ADR decision: hybrid; production Start blocked until W12 |
| Implement transport, producer, scoped APIs and Android | Complete; build-session self-review done | Guarded HTTP, committed acceptance fact, durable Driver operations, scoped projections, Android real calls |
| Behavioral/infrastructure and full validation | Complete | Backend 1269/0/0; Android 623/0/0; lint 0 errors; Debug/Release and instrumentation assembly pass; device execution NOT_RUN |
| Immutable candidate and fresh independent review | Candidate ready; independent review pending next session | [Safe runtime build report](reports/safe-runtime-build-report.md), [proof map](reports/behavioral-proof-map.md), [ledger](reports/runtime-commit-ledger.json) |

Do not weaken RHI-022 or claim successful production Start before W12. Source completion and local integration are separate from full G1 physical closure, credential provisioning, live relay authorization and device evidence. Continue without replaying the ten original member commits or six existing leader corrections.
