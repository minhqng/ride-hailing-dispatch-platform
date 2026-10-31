# Member B W12/W13 independent-review repair evidence

This revision supplements the immutable W12/W13 evidence at `f6372c4` and `1bf8516`. Historical source, tables, measurements and manifests are retained; their hashes establish lineage, not the correctness of their conclusions.

The repair branch starts at exact W13 HEAD. Local `main` was `c4cd1275f010a267891947d10bdca5190a95e491` (tree `fb6aaa64e88f22b2b909954b38d372da954a3e41`); `origin/main` was `f32aa6b14c441650242d603b039bf1f096861bd8` (tree `9f22c1a44f93c88e1dfc4bd755be74ee2a53188d`). Neither is a repair target.

The retained review was discovered at `C:/Users/admin/AppData/Local/Temp/rh-w12-w13-review-yiudjtr1/independent-review.md`. Its probes and review-results remain untouched. New discriminating tests, raw logs and corrected analysis belong to this revision.

## Execution boundaries

Backend commands use the repository-prescribed .NET SDK container, pinned to `mcr.microsoft.com/dotnet/sdk:10.0.402`. Tests use actual disposable PostgreSQL/RabbitMQ/Redis where required. Synchronous throwing observers are test fault injection; they do not demonstrate an asynchronous production exporter outage.

No remote writes, production activation, new retry authority, database schema change or Android feature work is authorized by this evidence. Team G1/M2 remain NOT_PROVEN; A/C pickup, D diagnostics UI and C consumer topology remain team dependencies; A/C interpretation remains PENDING. Production relay remains NOT_AUTHORIZED and physical device E2E remains NOT_RUN.

## Correction ledger

- R1: classify the complete Driver reply before recording health; preserve uncertainty and original reservation identity.
- R2: generation-bound admission leases fence stale completions and own the single recovery probe.
- R3: isolate instrumentation callbacks from business outcomes and durable finalization.
- R4-R8: completed in the [versioned W13 revision](w13/README.md): measured broker counters, truthful drain accounting, unconditional simulation assertions, executable failure gates and regenerated statistics. Historical artifacts remain archived evidence.

Accepted final source is `5a10d8f04207ddb6dcc0d3d9e417220b8cf87df7`. Final local validation passes 1,530 backend tests and 251 Android JVM tests with zero failures/skips; final-source real campaigns and deliberate failure controls are retained separately. A late timeout-provenance follow-up was appended without rewriting earlier checkpoints.

Read the [mandatory final report](final-report.md), [per-finding audit](findings-r1-r8.md), [original byte lineage](lineage/README.md), and `evidence-manifest.json`. This revision is ready for a fresh independent review, with cross-team/production acceptance boundaries unchanged. It is an execution record, not a substitute for canonical contracts.
