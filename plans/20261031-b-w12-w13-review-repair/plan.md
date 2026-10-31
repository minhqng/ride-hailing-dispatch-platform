# Targeted Member B review repair

Status: W12 gate passed; W13 repair in progress. Base: `1bf85164c19ea93419a030ab119572786069d217`.

Outcome: repair R1–R8, prove discriminating negative controls and real infrastructure behavior, and commit a clean local candidate ready for fresh independent review.

Constraints: preserve original twelve commits, both original evidence manifests and every historical raw artifact. Local Git only. Preserve Driver/Trip/Matching ownership, exact reservation identity, durable intake, Rescue fences and existing retry authority. Do not enable the production relay.

Non-goals: A/C pickup, D diagnostics UI, C consumers, W14 node loss, deployment or production SLO claims.

## Execution

1. Verify original SHA/trees/ancestry, locate and read independent review and probes. Completed: exact checkpoints match; retained review is in the host temporary `rh-w12-w13-review-yiudjtr1` export. Local main is c4cd1275; origin/main is f32aa6b. Neither will change.
2. R1: classify complete protocol response once; malformed/empty/unsupported replies are dependency failures, valid business denials reset as before.
3. R2: bind every completion to an admission generation and exclusive half-open lease; deterministic overlapping HTTP tests.
4. R3: isolate all W12 telemetry callbacks, including Activity start/disposal and logs; real PostgreSQL throwing-observer proofs. Correct bounded ancillary gaps.
5. W12 gate: completed. Driver 380, Matching 378, integration 173; zero failures/skips. Source 4bf78a8, owning docs 297b5cb. See checkpoint-validation.json and raw final logs. Integrated evidence checkpoint precedes all W13 edits.
6. R4–R8: versioned corrected runners/analysis, real redelivery controls, unconditional simulation invariants, enforced runner exits and reproducible statistics. Preserve original evidence.
7. Fresh isolated campaigns, backend Release/all tests, Android JVM tests, security/review, hashes/manifest, ancestry and clean state.

Acceptance: each finding has a cause-aligned fix, regression oracle and negative control; required real infrastructure proof executes; no invariant or identity drift; truthful measurement labels; original artifacts remain byte-identical; final report records actual totals and limitations.

Reports and new raw evidence: `evidence/member-b/w12-w13-review-repair/`. Do not label any unexecuted check PASS. Phase B depends on the W12 gate. Rollback: use the unchanged original W13 checkpoint; no schema changes planned.
