# W16 final evidence index

Date: 2026-11-21. Local checkpoint parent W15 `2dd0cf0`; source `e97dbaa`.
All paths are relative to this directory unless marked with `../`.

## 1. Direct W16 evidence

| Artifact | Claim | Layer |
|---|---|---|
| `raw/con01/contention/raw-results/n*.json` (15) | CON-01: one winner/N−1 conflicts, exact durable state, source commit recorded | real PostgreSQL |
| `raw/rehearsals/contention/run{1,2,3}/` | 3 independent contention rehearsals (45 trials) | real PostgreSQL |
| `raw/rehearsals/unknown/run{1,2,3}/` | 3 independent UNKNOWN timelines | real PostgreSQL + controlled HTTP fault |
| `raw/stale-release/` | late cleanup rejects stale identity, newer reservation untouched | real PostgreSQL |
| `raw/progressive/`, `raw/progressive-run2/` | deterministic fixture regeneration, two-run determinism, W13 metric parity | deterministic simulation |
| `defense-q-and-a.md` | 25 model answers tied to code | documentation |
| `demo-runbook.md` | reproducible operator demo (real + harness lanes) | documentation |
| `mobile-walkthrough.md` | five visible states and projection/authority rules | contract |
| `performance-bundle.md` | bundle completeness and missing-evidence labels | audit |
| `contribution-ledger.md` | ancestry, authors, PR/tag state | audit |
| `backup/` | portable verified evidence backup | audit |

## 2. Referenced prior evidence (not copied)

| Reference | Claim |
|---|---|
| `../w14-ha-mobile/` | single-node broker restart/consumer absence, identity/replay tests, mobile contract reviews, 643 JVM tests |
| `../w15-freeze-report/` | frozen reports, clean-clone campaign (1532 suite / 643 JVM), threats, manifests |
| `../w13-performance/` | E01–E04 raw data, progressive simulation, environment |
| `../w12-w13-review-repair/` | disclosed review repairs and corrected statistics |
| `../w12-observability-resilience/` | telemetry/resilience evidence |

## 3. Provenance rules

- Raw JSON/logs/TRX are kept as captured. The E01 rehearsal metadata commit is
  `"unknown"` (env var unset); the source SHA is established by the Git
  checkpoint and by the separate CON-01 run whose metadata records `e97dbaa`.
- The historical W13 fixture embedded `Hash` label differs from the current
  harness recomputation while driver bytes and all non-timing metrics match;
  this is disclosed, not hidden or rewritten.
- Release-specific checks are `PENDING_RELEASE_COMMIT`: there is no team
  release commit/tag; no tag was fabricated.
- The 3-node quorum campaign is `BLOCKED_BY_C_TOPOLOGY`.
- Device tests are `NOT_RUN`; human rehearsal/oral drill is `PENDING`.
- Remote CI is `WAIVED_DUE_TO_BILLING`; no green claim.

## 4. Verification

- Package manifest: `evidence-manifest.json` (sizes/SHA-256 over committed
  bytes; `.gitattributes` `* -text` preserves raw bytes).
- Backup: `backup/backup.sha256` + `backup/README.md` restore instructions;
  extraction and hash check were performed independently of archive creation.
- Git: W14 `caced235` → W15 `2dd0cf0` → W16 checkpoint; PR #101 unchanged;
  main `f32aa6b` unchanged; tags none.
