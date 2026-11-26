# External raw artifact integrity (F-05 §22)

Audit input: `historical-integrity-audit.json` (machine receipt over the historical manifest and the original worktree). Snapshots:

- `historical-phase2-original-bytes.zip` — 373 files, the protected original evidence worktree (byte-identical to manifest hashes where manifest-listed).
- `historical-external-current-bytes.zip` — 93 external raw files as they exist on this workstation.
- `external-recorded-prefix/` — recovered recorded bytes for the one drifted external file.

## Results

| Fact | Value |
|---|---|
| Manifest entries (excluding manifest itself) | 372 |
| Tracked Git files under the evidence directory (including manifest) | 320 |
| Original worktree files (including manifest) | 373 |
| Manifest entries absent from Git (ignored `.log` receipts) | 53 |
| Manifest entries whose Git blob differs | 231 |
| Of those, line-ending-only (CRLF↔LF) differences | 231 (all) |
| Original-worktree hashes matching the manifest | all manifest-listed files |
| External raw files | 93 |
| External hashes matching the manifest | 92 |

The historical manifest was computed over original working-tree bytes (CRLF) and included ignored files; converting original CRLF to LF reproduces the Git blob exactly for every mismatch. The manifest is therefore not a Git-blob manifest, and “373 committed files” cannot be reproduced from the commit. Both facts are now explicit.

## The one drifted external artifact

`D:/d-w12-w13-session-raw/emulator-5556-platform.log`

| | SHA-256 | Size |
|---|---|---|
| Recorded in historical manifest | `6f1dd7326b87cb95a615a50a8dcb09fe4f7f862df15aa9d7cd452d97c085681c` | 15 040 |
| Current file (and `historical-external-current-bytes.zip` entry `037`) | `2da71e92bc74815da0ace48cd85d0a4c3fe4ebabebc60c97b000da73bfb68b84` | 18 393 |

Investigation: the recorded hash equals the SHA-256 of the **first 15 040 bytes** of the current file exactly; the extra 3 353 bytes are later emulator stderr lines. The drift is append-only — logging continued into a receipt that had already been hashed.

Resolution: the recorded bytes were recovered byte-identically and preserved as `external-recorded-prefix/037-emulator-5556-platform.log` with `receipt.json` (size and SHA-256 verified). The historical manifest was not altered; the current file is preserved as a separately identified later state.

## Rules now applied to new evidence

- Files are closed/flushed before hashing; no logging occurs into finalized receipts.
- Raw artifacts are copied into a run-specific immutable snapshot (this repair directory); the snapshot is hashed, not a live file.
- Transformation from source to sanitized artifact is recorded (none used here; snapshots are byte copies).
- External artifacts are listed as external and validated, never silently skipped (the validator reports `MISSING` and `EXTERNAL` failures explicitly).
- Signing keys and sensitive material remain outside Git; no credentials were generated.
