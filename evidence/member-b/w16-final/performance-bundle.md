# B-W16-09 — Final performance evidence bundle audit

Audited: 2026-11-21 at W15 checkpoint `2dd0cf0`. Paths are relative to
`evidence/member-b/`. The bundle references existing raw artifacts; nothing is
replaced by screenshots or summaries.

## 1. Required entries

| Entry | Artifact | Status |
|---|---|---|
| E01 contention results | `w13-performance/contention/raw-results/n*-run*.json` (15) + `contention/summary.md` | present |
| E02 k6 results | `w13-performance/k6/raw-results/**/summary-*.json` (16 incl. confirmation) + `k6/summary.md` + invalid runs retained | present |
| E03 consumer scaling | `w13-performance/consumer-scaling/raw-results/**` (9 records) + final-source campaign in `w12-w13-review-repair/w13/` | present |
| E04 backlog recovery | `w13-performance/backlog-recovery/raw-results/run1..3` + corrected interpretation | present |
| Nearest-only baseline | `w13-performance/progressive-vs-nearest/raw-results/dataset-*-nearest-run*.json` | present |
| Progressive comparison | same dir `*-progressive-run*.json`; corrected statistics CSV/MD | present |
| W13 statistical corrections | `w12-w13-review-repair/w13/corrected-*.md|csv`, checkers | present |
| W14 HA observations | `w14-ha-mobile/raw-results/run1/broker-restart.json`, `consumer-absence.json` | present |
| Hardware/runtime metadata | embedded in E01/E03/E04/W14 records; `w13-performance/environment-and-reproducibility.md` | present |
| Raw data | per-experiment raw dirs above | present |
| Evidence manifests | W12/W13/W14/W15 manifests audited; W13 has 66 documented EOL-only hash differences | present |
| Limitations | `w15-freeze-report/threats-to-validity.md`, `w14-ha-mobile/limitations.md` | present |

Fixture lineage: four dataset files with SHA-256
`9a8e449c…`, `9bba1f60…`, `c712fb47…`, `2a2b6f27…` (matching the corrected
W13 summary) remain unchanged.

## 2. Explicit missing-evidence entries (not substituted)

| Missing item | Why it is absent | Correct label |
|---|---|---|
| RabbitMQ 3-node quorum/node-loss campaign | no C topology/authorization | BLOCKED_BY_C_TOPOLOGY |
| Full CreateRide/end-to-end assignment latency, per-trip quantiles | not measured by the harnesses | NOT_MEASURED |
| Independent backlog recovery prediction | only retrospective accounting available | NOT_MEASURED |
| Physical/API 36 device and map visuals | no device/emulator | NOT_RUN |
| Production marketplace workload/SLO | out of scope | NOT_CLAIMED |
| Remote CI | billing-blocked runner startup | WAIVED_DUE_TO_BILLING |

## 3. Claim boundaries

- E01/E02/E03/E04 are real-infrastructure experiments on one host; they are not
  production capacity or HA proof.
- E02 latency is the internal authenticated Driver reserve call, not full ride
  matching latency.
- Progressive/nearest is deterministic simulation; equal-budget results are a
  null result (no universal winner); policy compute is not assignment latency.
- W14 broker evidence is single-node/transport scope, not quorum.
- Zero invariant violations were observed in the executed controlled runs; no
  universal correctness proof is claimed.

## 4. Bundle integrity

- W15 package manifest verifies 84/84 artifacts against staged blobs.
- W14 manifest verifies 16/16.
- Historical W12/W13/repair manifests audited (15/15, 245/245 with 66
  EOL-only, 606/606). Original files untouched.
