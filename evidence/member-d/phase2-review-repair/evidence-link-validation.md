# Evidence link validation and manifest counts (F-05 §21)

## Recalculated counts (historical Phase 2 manifest)

| Metric | Value | Method |
|---|---|---|
| Manifest entries excluding itself | 372 | `evidence-manifest.json.files.length` |
| Git files under the evidence directory including the manifest | 320 | `git ls-tree -r` on `bb34a69` |
| Original worktree files including the manifest | 373 | filesystem enumeration of the protected worktree |
| Manifest entries not tracked by Git | 53 | ignored `.log` receipts present only in the original worktree |
| Manifest entries with CRLF/LF-only Git diffs | 231 of 231 mismatches | recompute SHA-256 of normalized original bytes |

The previous “371 committed files” statement and the reviewer’s “373 committed files including the manifest” both conflate Git content with the original worktree; `final-report.md` now states the three distinct numbers.

## References corrected

- `validation/connected-summary.json` and `validation/jvm-summary.json` (nonexistent) → `validation/validation-summary.json` (retained).
- `validation/platformproof-run1.txt` (nonexistent) → the real `validation/platformproof/ledger-A.txt`, `ledger-B.txt`, `ledger-C.txt`.
- Missing `failed-superseded.xml` → labelled missing; the genuine retained Gradle failure log is referenced instead; no XML or stack was reconstructed.

No replacement artifact was fabricated to make a link resolve.

## Validator (new, bounded)

`android/scripts/validate-member-d-evidence.py` validates a frozen manifest:

- every listed local file exists, size and SHA-256 match;
- duplicate paths, path escapes and unlisted files fail;
- per-file count must equal `files.length`;
- every relative Markdown link must resolve (absolute workstation paths are explicit external references);
- external entries are hashed, not skipped;
- repository references (plan and source paths) must exist.

Unit tests: `android/scripts/test/test-member-d-evidence-validator.py` — 8 tests covering missing file, hash mismatch, wrong count, broken link, unlisted file, duplicate path, external drift and repository reference failure (`platform/evidence-validator-tests.log`, `OK (8 tests)`).

The historical manifest is preserved unchanged and is not retro-fitted; it fails the new strict rules by design because it hashed pre-commit working-tree bytes. This repair publishes its own manifest and validates it in the final checkpoint (see [validation summary](validation-summary.md)).
