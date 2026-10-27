# W10 quality restack

Status: local BUILD/repair/validation finished; production contract decision blocks fresh-review readiness. No remote publication or merge authorized.

Outcome: faithful A/D W10-only local reconstruction on delivered W09, separate leader repairs, integrated validation, and readiness evidence for a fresh independent review.

Constraints: preserve member authors/dates, W09 and integrated B/C history, original A/D and W11 branches/PRs; preserve aggregate authority, disabled production relays, startup recovery and real Android wiring. No W11/W12 business expansion, generic Saga engine, production transport fabrication or cross-service DB writes.

Acceptance: exact source mapping; canonical task and cross-member matrices; F8 semantics and fences; atomic Trip/Saga/outbox/receipt; meaningful real PostgreSQL/RabbitMQ/Redis proofs; Release backend and Android JVM/lint/assembly evidence on immutable final code. A missing production contract remains TEAM_DEPENDENCY and prevents readiness claims.

Phases:
1. Verify checkpoint/protected refs and inspect canonical W10 contracts. Observed main 7042c6d04e2da56bcc7b7c39654eefc917a0a6bf, tree 363983f007988e3da75bfac49b92cb93d84c38ac; PR 80/81/84-87 MERGED.
2. Replay only four A and six D W10 commits preserving authors/dates. Replayed through 97c0bb4; no merge conflicts.
3. Repair confirmed W10 defects as separate leader commits. Initial real PostgreSQL Saga run: 8 passed, 5 failed, 0 skipped; failures reject obsolete DriverReleased.
4. Audit tests and validate focused suites then final combined gates.
5. Record provenance, dependencies, W11 cascade, hygiene and final verdict. Independent review belongs to a fresh session.

Evidence: local-test-results (untracked raw runner output), reports in this plan, external GitHub snapshot D:/rh-w10-quality-evidence/github-initial.txt.

Closeout: [Build report](reports/build-report.md), [task matrix](reports/acceptance-matrix.md), [cross-member matrix](reports/cross-member-matrix.md), [provenance](reports/provenance.md), [test audit](reports/test-quality-and-scenarios.md). Backend 1262/0/0; Android 614/0/0; lint zero errors; Debug/Release and instrumentation compilation PASS. No instrumentation execution or production ride claim.
