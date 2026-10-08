# B-W01-04 — Tracking View (DRAFT)

> **Status:** DRAFT snapshot. Live tracking lives in GitHub issues/projects.
> **Schema:** `.github/ISSUE_TEMPLATE/implementation.yml` (mode/week/owner/RHI/tests/blocked-by).
> **Total W1:** 8h.

| Issue | Mode | RHI | Test / proof | Experiment | Est. | Actual | Reviewer | Blocked by |
|---|---|---|---|---|---|---|---|---|
| B-W01-01 Driver authority matrix | SHARED-CORE | RHI-001/002/005 | theory review | — | 1.5h | — | A | — |
| B-W01-02 Stale-read matrix | SHARED-CORE | RHI-007/011/012 | theory review | — | 1.5h | — | A | B-W01-01 |
| B-W01-03 Reservation identity sheet | SHARED-CORE | RHI-005/008 | theory review | — | 1h | — | A, C | B-W01-01 |
| B-W01-04 Tracking view (this file) | SHARED-CORE | — | — | — | 1h | — | leader | — |
| B-W01-05 Authority walkthrough | SHARED-CORE | RHI-003/010 | notes | — | 1.5h | — | A/C/D | B-W01-01..03 |
| B-W01-M01 Matching/Search state draft | MOBILE preparation | RHI-013/014 | UX contract review | — | 1.5h | — | A, D | B-W01-02 |

## WIP rule

Max 2 engineering issues In Progress (`05B §3.2`). One experiment issue may coexist with one coding issue (no experiment in W1).

## Course impact

All SHARED-CORE rows: `course-impact: ds03,mobile` — one physical artifact, counted once (`04 §3.1`).
