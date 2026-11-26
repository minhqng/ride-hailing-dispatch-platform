# B-W14 task matrix

Baseline: PR #101 reviewed head `8d4f596e8882d30ab74872b694b61b79e4b31803`
(tree `2a7c3eb9ef873200e43d1c0984d5c33a2b81d741`), unmerged; `main`/`origin/main`
`f32aa6b14c441650242d603b039bf1f096861bd8`. W14 is stacked on the unmerged
reviewed dependency (Case A). Status vocabulary follows the session directive;
PASS means executed in this checkpoint with the stated evidence layer.

| Task | Deliverable | Status | Evidence |
|---|---|---|---|
| B-W14-01 | Support real RabbitMQ 3-node quorum validation | **BLOCKED_BY_C_TOPOLOGY** (B-side harness/support complete) | `cluster-topology.md`, `scripts/test/w14-broker-failure.py`, single-node restart run; no C cluster/credentials/authorization |
| B-W14-02 | Re-run Driver/Matching invariant audit after node loss | **BLOCKED_BY_C_TOPOLOGY** (canonical node loss); B-local post-outage audit PASS as supplementary | `node-loss-experiment.md` (400/400/400, zero violations), `reservation-identity-audit.md` |
| B-W14-03 | Backlog recovery interpretation | **PASS** | `backlog-recovery.md`; consumer-absence run 1,000 messages, 15.183 s attach-to-final settlement (publishing in progress; corrected accounting); broker restart distinguished; retrospective vs prediction corrected |
| B-W14-04 | No fresh reservation identity after broker failure | **PASS** (single-node/transport failure; quorum variant still blocked) | `reservation-identity-audit.md`; 6/6 real-infra tests (`raw-results/run1/`), deterministic `Redelivered=true` and full-path replay |
| B-W14-M01 | Rider Matching copy/diagnostics review with A | **PASS** (B review) / A review **PENDING** | `mobile-contract-review.md` §M01; five states mapped; assignment requires Trip snapshot |
| B-W14-M02 | Live map semantics review | **PASS** (contract) / visual **TEAM_DEPENDENCY** | `mobile-contract-review.md` §M02; no marker-based identity assertion exists |
| B-W14-M03 | Driver online/location review with D | **PASS** (B review) / D review **PENDING** | `mobile-contract-review.md` §M03; backend authority not FGS |
| B-W14-M04 | API36/adaptive data semantics | **PASS** (data semantics) / device **TEAM_DEPENDENCY, NOT_RUN** | `mobile-contract-review.md` §M04; device unavailable |
| B-W14-M05 | Mobile Matching regression | **PASS (JVM)** / device **NOT_RUN** | `regression-summary.md`: 643 JVM tests, 0 failures; instrumented NOT_RUN |
| B-W14-M06 | Optional bounded P1 | **NOT_APPLICABLE** | Core/M2 gate not GREEN; no justified P1; nothing added |

## Acceptance matrix

```text
B_W14_01_QUORUM_SUPPORT: BLOCKED (B-side support harness PASS)
B_W14_02_NODELOSS_INVARIANTS: BLOCKED (B-local post-outage audit PASS)
B_W14_03_BACKLOG_INTERPRETATION: PASS
B_W14_04_RESERVATION_IDENTITY: PASS (single-node/transport scope)

B_W14_M01_RIDER_MATCHING_REVIEW: PASS/TEAM_DEPENDENCY
B_W14_M02_LIVE_MAP_SEMANTICS: PASS
B_W14_M03_DRIVER_LOCATION_REVIEW: PASS/TEAM_DEPENDENCY
B_W14_M04_API36_SUPPORT: PASS/TEAM_DEPENDENCY
B_W14_M05_MOBILE_REGRESSION: PASS (JVM) / NOT_RUN (device)
B_W14_M06_OPTIONAL_P1: NOT_APPLICABLE

B_W14_CODE_READY: YES
B_W14_REAL_HA_GATE: BLOCKED
```

## Cross-team dependencies (unchanged, no fabricated approvals)

- C: real 3-node RabbitMQ quorum topology and approved fault campaign.
- A: Rider screen copy/state review and cross-team interpretation.
- D: physical/API 36 device and Driver platform review.
- Team: final release commit/tag and two-device demonstration.

## What is not claimed

Three-node quorum tolerance, system-wide HA, Payment/Notification consumer
topology, device execution, physical demo, remote CI green, or merge readiness
of PR #101. W14 commits are local only.
