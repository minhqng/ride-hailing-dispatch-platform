# B-W13 Performance and Progressive Matching Evidence

Branch: `feature/B-W13-performance-progressive`
Worktree: `D:/ride-hailing-b-w13-performance`
Parent checkpoint: W12 `f6372c4757a6a4e239e07e2cf6bc2f0f6d033337`
(tree `05bc03b4ef7990633f12a2ee69f5781c47f804d0`).
W13 source/harness: E01 `f751742…`, M `b607ea4…` + fairness fixes, harnesses
`7a11c80…`; the service images under test were built from `3f39fac…`.

This directory follows the canonical `evidence/member-b/w13-performance/`
shape and contains the raw outputs behind every performance claim.

## Results at a glance

| Experiment | Result | Evidence level |
|---|---|---|
| E01 contention (N=1…100) | one winner and N−1 typed conflicts at every level; p95 0.02→0.66 s; zero invariant violations | real PostgreSQL |
| E02 k6 open model (10/25/50/100 req/s) | 3 runs/rate: achieved offer exactly; zero errors/drops; p95 8.8–10.2 ms; all DB invariants hold; post-baseline 50 req/s p95<15 ms confirmation passed at 9.1 ms | real service + PostgreSQL/Redis |
| E03 consumer scaling (1/2/4) | 3 runs each: 79→126→125 msg/s total-start throughput; 2→4 plateaus on this shared host; duplicates 0, redelivery 0 | real Matching intake + RabbitMQ/PostgreSQL |
| E04 backlog recovery | 3 runs: 1000 messages at 50/s; B≈597; drain 14.8 s; formula matches with effective λ; duplicates 0 | real Matching intake + RabbitMQ/PostgreSQL |
| M01–M05 nearest vs Progressive | equal attempt budget → equivalent success/attempts; uncapped nearest buys success with ~3× attempts and worse distance; no universal winner | deterministic simulation |

## Status

```text
W13_CONTENTION: PASS
W13_K6_OPEN_MODEL: PASS
W13_CONSUMER_SCALING: TEAM_DEPENDENCY (B-owned intake supplementary PASS)
W13_BACKLOG_RECOVERY: PASS
W13_DATASETS: PASS
W13_NEAREST_BASELINE: PASS
W13_PROGRESSIVE_EXPERIMENT: PASS (simulation, not real-service)
W13_REPEATABILITY: PASS (3 measured runs for E01–E04 and M01–M05; E02 also has a post-baseline confirmation)
W13_INVARIANT_AUDIT: PASS for executed experiments
W13_RAW_EVIDENCE: PASS
A_C_INTERPRETATION_REVIEW: PENDING
```

## Documents

- `experiment-design.md` — question/hypothesis/environment/dataset/variables/
  metrics/assertions/run count/raw path/limitations for every experiment.
- `contention/summary.md`, `k6/summary.md`, `consumer-scaling/summary.md`,
  `backlog-recovery/summary.md`, `progressive-vs-nearest/summary.md`.
- `invariants.md` — post-load auditor and explicit non-claims.
- `environment-and-reproducibility.md` — versions, commits, commands.
- `limitations.md` — evidence levels, repetition coverage and team dependencies.
- `validation/` — full backend suite logs at W13 HEAD.
- `evidence-manifest.json` — inventory with sizes and SHA-256.
