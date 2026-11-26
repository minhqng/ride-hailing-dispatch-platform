# R-03/R-04 — Historical Phase 2 evidence restoration and reconciliation

## Restoration

A path-scoped restoration in the new repair worktree reverts exactly ten documents under
`evidence/member-d/w12-w13-acceptance-closure/` to their historical Git blobs at
`bb34a69dac1b6c037c531ddf3fd718b52df28aaa`. The previous correction commit `fb18e5c` is
not amended; the restoration is a new commit.

| File | Historical blob | Restored working blob |
|---|---|---|
| final-report.md | `b588de6…` | `b588de6…` |
| navigation-stabilization.md | `2bd675e…` | `2bd675e…` |
| phase2-task-matrix.md | `ff30f98…` | `ff30f98…` |
| platform/api36-platform-matrix.md | `f3203eb…` | `f3203eb…` |
| platform/driver-regression.md | `f56d543…` | `f56d543…` |
| platform/pin-ime-stabilization.md | `a21d06e…` | `a21d06e…` |
| platform/r8-runtime-status.md | `88305c4…` | `88305c4…` |
| w12/verification-state-proof.md | `d86374e…` | `d86374e…` |
| w13/driver-accepted-process-proof.md | `fd9cf54…` | `fd9cf54…` |
| w13/driver-in-progress-process-proof.md | `86b8845…` | `86b8845…` |

No banner or correction is added to the restored files. The complete corrected
interpretations live in the separate superseding
[`historical-correction-addendum.md`](historical-correction-addendum.md), which retains
Accept `NOT_INSTRUMENTED`, the unobserved tracking coordinator, the invalid
`DRIVER_MISSING_MARKER` control, R8 runtime overclaims, the unsupported 545 ms timing, the
missing failed XML, the corrected repository references, the corrected file counts, the
external hash drift and the manifest-immutability scope.

## Dual-hash reconciliation (recomputed from Git objects and the retained archive)

Script: `android/scripts/reconcile-member-d-historical-evidence.py`
Ledger: [`historical-restoration-ledger.json`](historical-restoration-ledger.json) — one row
for every one of the 373 original worktree files with:

- original manifest SHA-256,
- original worktree SHA-256 (archive bytes),
- original Git blob SHA-256 (`bb34a69`),
- pre-restoration Git blob SHA-256 (`fcef976`),
- restored working-tree Git blob hash,
- tracked/ignored status,
- mismatch classification,
- correction-addendum reference.

| Recomputed count | Value |
|---|---|
| Manifest entries (excluding the manifest itself) | 372 |
| Original worktree files (including the manifest) | 373 |
| Git files at the historical revision (including the manifest) | 320 |
| Ignored receipts (untracked `.log`) | 53 |
| Line-ending-only mismatches (manifest-listed) | **231** |
| Content-edited historical documents (restored) | **10** |
| Pre-restoration differences (manifest hash vs pre-restoration blob) | **241** |

All expected counts match (`countsMatchExpected: true`). Verification results recorded in
the ledger:

- `lineEndingTransformVerified: true` — for all 231 listed files the actual byte
  transformation `original_worktree.replace(b"\r\n", b"\n") == historical_blob` holds
  exactly.
- `restoredDocumentCount: 10` — each restored working file is byte-identical to its
  historical blob.
- `manifestPreserved: true` — the historical manifest is unchanged at `bb34a69` and
  `fcef976`, and the archive's manifest bytes normalize exactly to the historical blob.
- `archiveHashesMatchHistoricalManifest: true` — every archive member matches the
  manifest hash.
- The manifest itself is the 232nd CRLF-only file; it is recorded as a self row and not
  counted among the 231 manifest-listed rows.

Older manifests remain scoped to their own revisions and are not rewritten:

- the historical Phase 2 manifest stays at
  `w12-w13-acceptance-closure/evidence-manifest.json` (unchanged);
- the previous repair manifest stays at `phase2-review-repair/evidence-manifest.json`
  (unchanged) and keeps describing that repair's working tree, including the 64 ignored
  receipts that were never committed. This repair's validation uses the new manifest in
  this directory.

The missing historical failed XML is not invented, and no artifact was fabricated to make
a broken link resolve.
