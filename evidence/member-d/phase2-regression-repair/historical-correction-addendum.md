# Historical evidence correction addendum (supersedes in-place edits)

This addendum is the single authoritative home for the Phase 2 evidence corrections that
were previously applied **in place** to ten historical documents. A path-scoped
restoration commit reverts those ten files to their exact historical Git blobs
(`bb34a69dac1b6c037c531ddf3fd718b52df28aaa`) without amending the correction commit.
The corrections themselves are retained here, additively. The restored documents are
**not** corrected again, and no banner or edit is added to them.

- Original manifest: `w12-w13-acceptance-closure/evidence-manifest.json` (unchanged).
- Original-byte archive: `historical-phase2-original-bytes.zip` (373 files, unchanged).
- Per-file dual-hash ledger: `historical-restoration-ledger.json`.
- Computation: `android/scripts/reconcile-member-d-historical-evidence.py`.

## Superseded corrections (all retained)

| # | Historical claim | Corrected interpretation | Restored document(s) |
|---|---|---|---|
| 1 | "Accept/Start/Complete replay 0/0/0" | Accept was `NOT_INSTRUMENTED` in the historical probe because no Accept adapter existed; only Start/Complete were 0. Never report Accept as zero evidence. | `w13/driver-accepted-process-proof.md`, `w13/driver-in-progress-process-proof.md` |
| 2 | "fresh coordinator" tracking state in the recovery probes | The probe reported the ViewModel default `Stopped`; no tracking coordinator was supplied or observed. | `w13/driver-accepted-process-proof.md`, `w13/driver-in-progress-process-proof.md` |
| 3 | "DRIVER_MISSING_MARKER" stale-screen negative control | The historical probe rendered an actionable stale Accepted screen, so that negative control is invalid as recorded. | `w13/driver-accepted-process-proof.md` |
| 4 | Kotlin serialization / Retrofit / ViewModel factory "PASS at startup" | Scope corrected to `NOT_RUN`: a non-crashing Auth Shell does not exercise serialization or authenticated ViewModel construction. | `platform/r8-runtime-status.md`, `final-report.md` |
| 5 | "Cold start 545 ms" | Unverified: no retained timing receipt exists. It is classified as unverified, not reconstructed. A separate 678 ms smoke observation is unrelated and no Macrobenchmark comparison is claimed. | `platform/r8-runtime-status.md`, `final-report.md` |
| 6 | "failed-superseded XML" with a quoted stack | The original failed full-run XML is missing; `failed-superseded.xml` is a passing isolated rerun and no stack was quoted. The genuine retained Gradle failure log stands. No XML or stack is reconstructed. | `navigation-stabilization.md`, `phase2-task-matrix.md`, `final-report.md` |
| 7 | "371 committed files" / "373 committed files" | Recomputed: the manifest lists 372 entries excluding itself; Git contains 320 files including the manifest (319 artifacts); the protected original worktree contained 373 files including 53 ignored `.log` receipts. | `final-report.md`, plus the manifest-scope note below |
| 8 | Broken links `validation/connected-summary.json`, `validation/jvm-summary.json`, `validation/platformproof-run1.txt` | The real retained files are `validation/validation-summary.json` and `validation/platformproof/ledger-A..C.txt`. No artifact was fabricated to make a link resolve. | `phase2-task-matrix.md`, `platform/api36-platform-matrix.md`, `platform/driver-regression.md`, `platform/pin-ime-stabilization.md`, `w12/verification-state-proof.md` |
| 9 | External raw `emulator-5556-platform.log` hash | Append-only drift after the manifest hash; the recorded bytes were recovered byte-identically (see `external-artifact-integrity.md`). | manifest-scope note |
| 10 | Evidence manifest immutability | The historical manifest was written over original working-tree bytes (CRLF) and includes ignored receipts. It is preserved unchanged and remains scoped to the historical revision; the mismatch classes are itemised in the restoration ledger. | `w12-w13-acceptance-closure/evidence-manifest.json` (unmodified) |

## Manifest scope (do not rewrite)

The historical manifest is a record of the **original worktree bytes** at the historical
revision. It is not regenerated, not re-hashed and not re-scoped by this repair:

- 372 manifest entries (excluding the manifest itself);
- 373 original worktree files (including the manifest and 53 ignored receipts);
- 320 Git files at `bb34a69` (including the manifest);
- 231 manifest-listed files whose original worktree bytes differ from the Git blob by
  CRLF→LF only, plus the manifest itself (232 CRLF worktree files in total);
- 10 documents whose pre-restoration Git blobs had been content-edited by the correction
  commit, now restored to the exact historical blobs;
- 241 manifest-versus-pre-restoration Git blob differences = 231 line-ending-only + 10
  content-edited documents.

After restoration the ten documents match their historical Git blobs and the manifest
hashes byte-exactly; the 231 line-ending-only rows remain by design and are verified by
the actual transformation `original.replace(b"\r\n", b"\n") == git_blob`.

## What this addendum does not do

- It does not change any historical measurement to a new value.
- It does not claim the missing failed XML or its stack was recovered.
- It does not convert `NOT_INSTRUMENTED`/`NOT_RUN` items into PASS.
- It does not reopen or rewrite the historical manifest.
