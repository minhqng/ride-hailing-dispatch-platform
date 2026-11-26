# Docs index

Read in this order. Higher documents own meaning; lower documents own execution.
If they conflict, the higher document wins and the conflict needs a Decision Log
entry — do not silently reconcile.

Decision Log: `DECISION-LOG.md`. Each entry records a technical-leader-approved
amendment, its exact scope and the canonical text it qualifies. An entry governs
only inside its stated scope; it never rewrites the original requirement and
never records unexecuted evidence as PASS.

1. `00-product-scope-flows.md` — WHAT/WHY: thesis, scope (P0/P1/P2), flows,
   Progressive Matching, Ride Rescue, Pickup PIN, failure UX.
2. `01-trip-matching-safety-contract.md` — CORRECTNESS: identities, state
   machines, invariants `RHI-*`, liveness `RHL-*`, race/stale/duplicate/unknown rules.
3. `02-architecture-engineering.md` — HOW: Android modules, UDF, location/FGS,
   backend services, persistence, messaging, observability, environments.
4. `03-verification-demo.md` — PROVE IT: test layers V0–V7, traceability,
   fault catalog, performance method, CI/release gates, demo runbook.
5. `04-team-execution-plan.md` — EXECUTE: ownership, 16-week plan, issue/PR
   governance, capacity, risk register.
6. `05A/05B/05C/05D-member-*.md` — individual playbooks (subordinate to 00–04).

Supporting: `../README.md` (foundation status), `../CONTRIBUTING.md` (workflow),
`identity-demo.md` (Development-only local identity/session slice; not production).
