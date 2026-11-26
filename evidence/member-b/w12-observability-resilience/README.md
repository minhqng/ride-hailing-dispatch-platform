# B-W12 Observability, Resilience and Core Gate — Evidence Bundle

Baseline: `origin/main` = `f32aa6b14c441650242d603b039bf1f096861bd8`,
tree `9f22c1a44f93c88e1dfc4bd755be74ee2a53188d`.

Branch: `feature/B-W12-observability-resilience`
Worktree: `D:/ride-hailing-b-w12-observability`

## Source commits

```text
618711f feat(driver): add safe reservation telemetry and diagnostics
95a3a59 feat(matching): instrument stage metrics and reconciliation traces
8656d7d fix(matching): fail fast on driver authority without minting identity
```

Evidence commit and checkpoint tree are recorded in the delivery report and
`evidence-manifest.json`.

## Result

```text
B_W12_CORE: GREEN
TEAM_G1: NOT_PROVEN
W12_PICKUP: TEAM_DEPENDENCY
W12_MOBILE_DIAGNOSTICS: TEAM_DEPENDENCY (backend contract delivered; D owns screen)
```

Driver.Tests 375/375, Matching.Tests 358/358, DriverMatching.Integration 170/170
against real PostgreSQL/Redis/RabbitMQ (Testcontainers). Remote CI is
`WAIVED_DUE_TO_BILLING` and is never claimed green. No Android production source
changed; no device execution is claimed.

## Documents

- `task-matrix.md` — B-W12-01…08/M01/M02 status and acceptance matrix.
- `metrics-and-traces.md` — metric families, units, bounded labels, spans,
  cardinality/privacy audit.
- `resilience-config-and-measurements.md` — timeouts, retry ownership, circuit
  breaker, retained settings and test evidence.
- `reservation-identity-proof.md` — W12-05 fault/identity proof.
- `core-gate-audit.md` — B-owned RHI assessment and explicit non-claims.
- `regression-summary.md` — exact commands, totals, scenario matrix.
- `mobile-diagnostics-handoff.md` — B-owned contract and D handoff.
- `pickup-challenge-review.md` — B_W12_PICKUP_REVIEW blocked-by-A/C checklist.
- `raw/` — unfiltered vstest logs and test lists.
- `evidence-manifest.json` — artifact inventory with sizes and SHA-256.
