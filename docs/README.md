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

Supporting: `../README.md` (pilot overview), `../CONTRIBUTING.md` (workflow),
`11-TECH-DEBT-AND-PROD-READINESS.md` (debt register and production gates).

## Current delivery state (2026-11-27)

`main` contains the pilot implementation: production auth, pricing P1/P2, membership, trip chat, real GPS/OSM map UI, realtime/SSE, driver profile and the zero-cost deploy bundle. The contracts `00`-`05D` still own production semantics; the pilot does not rewrite them.



## Post-05D series (pilot)

- `06-architecture-and-technology.md` - system context, services, Android,
  data/messaging, realtime/security, deployment, tradeoffs.
- `07-product-features-and-flows.md` - rider/driver features, pricing,
  membership, matching/rescue, chat, receipt, demo script.
- `08-operations-testing-and-release.md` - environments, migrations/tokens,
  APK release, API/bot E2E, zero-cost deploy, troubleshooting.
- `09-status-roadmap-and-decisions.md` - verified status, P0/P1/P2, blockers,
  decision register, go/no-go.
- `10-HANDOFF.md` - **bắt đầu ở đây nếu bạn tiếp quản**: môi trường đang chạy,
  tài khoản/secret ở đâu, build/release APK, chạy E2E, dữ liệu còn dở, việc P0
  tiếp theo, định nghĩa "bàn giao xong".
- `11-TECH-DEBT-AND-PROD-READINESS.md` - sổ nợ kỹ thuật đầy đủ 132 mục
  (backend, bảo mật, Android, ops, pháp lý) + gate GO/NO-GO + lộ trình trả nợ.
- `12-DEMO-RUNBOOK.md` - kịch bản demo môn Mobile 6-8 phút, tài khoản, stack,
  tunnel, build/ký APK, fallback và giới hạn cần nói.
- `13-DEMO-SLIDES.md` - dàn ý slide thuyết trình, kịch bản demo live, Q&A.

Also kept: `DECISION-LOG.md` (decision history) and
`RELEASE-NOTES-v1.2.1-pilot.md` (current release notes). Older release notes,
phase handoffs and pre-consolidation docs were removed from the working tree;
their content lives in GitHub Releases and Git history.

