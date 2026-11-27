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

## Current delivery state (2026-11-27)

`main` contains the pilot implementation: production auth, pricing P1/P2, membership, trip chat, real GPS/OSM map UI, realtime/SSE, driver profile and the zero-cost deploy bundle. The contracts `00`-`05D` still own production semantics; the pilot does not rewrite them.



Start here:

- `SYSTEM-OVERVIEW.md` - product, architecture, flows, features, limits.
- `ARCHITECTURE-TECHNICAL.md` - deep technical architecture and tradeoffs.
- `DEMO-PRESENTATION.md` - presentation script, Q&A, screenshot placeholders.
- `PILOT-BACKLOG.md` - remaining P0/P1/P2 work with acceptance criteria.
- `E2E-PILOT-CHECKLIST.md` - standalone no-adb demo/test checklist.

Service/operation references:

- `PRICING-ENGINE.md`, `MEMBERSHIP.md`, `TRIP-QUOTE.md`, `TRIP-CHAT.md`,
  `TRIP-REALTIME.md`, `TRIP-EARNINGS.md`, `MATCHING-REALTIME.md`.
- `DEPLOY-ZERO-COST.md`, `RELEASE-BUILD.md`.
- `TOI-BACKEND-MODE.md`, `local-docker-wsl.md`, `identity-demo.md`.
- `../infra/routing/valhalla/README.md` - self-hosted route/matrix/map-matching.

