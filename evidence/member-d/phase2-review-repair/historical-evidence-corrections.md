# Historical evidence corrections (F-04)

Original Phase 2 evidence under `evidence/member-d/w12-w13-acceptance-closure/` is immutable history. Corrections are additive pointers; original bytes of all 373 original-worktree evidence files are preserved in `historical-phase2-original-bytes.zip` (see [external integrity](external-artifact-integrity.md)). No measurement was overwritten with a new value.

| # | Historical claim | Correction | Where corrected |
|---|---|---|---|
| 1 | “Accept/Start/Complete replay 0/0/0” | Accept was `NOT_INSTRUMENTED` in the historical probe (no Accept adapter existed); Start/Complete were 0 | `w12/verification-state-proof.md` |
| 2 | “fresh coordinator” tracking state in recovery | The probe reported the ViewModel default `Stopped`; no coordinator was supplied or observed | `w13/driver-accepted-process-proof.md`, `w13/driver-in-progress-process-proof.md` |
| 3 | Kotlin serialization/Retrofit/ViewModel factory “PASS at startup” | Scope corrected to `NOT_RUN`: a non-crashing Auth Shell does not exercise serialization or authenticated ViewModel construction | `platform/r8-runtime-status.md` |
| 4 | “Cold start 545 ms” | Unverified: no retained timing receipt; classified as unverified rather than reconstructed. The separate fresh 678 ms smoke observation, if its receipt exists, stands only as an unrelated smoke observation — no Macrobenchmark comparison is claimed | `platform/r8-runtime-status.md` |
| 5 | “failed-superseded XML” with quoted stack | The original failed full-run XML is missing; `failed-superseded.xml` is a passing isolated rerun; no stack was quoted. The genuine retained Gradle failure log stands | `navigation-stabilization.md`, `phase2-task-matrix.md` |
| 6 | “371 committed files” / “373 committed files” | Recomputed: manifest lists 372 entries excluding itself; Git contains 320 files under the evidence directory including the manifest (319 artifacts); the protected original worktree contained 373 files including 53 ignored `.log` receipts | `final-report.md` |
| 7 | Broken links `validation/connected-summary.json`, `validation/jvm-summary.json` | Replaced with the real retained `validation/validation-summary.json`; `validation/platformproof-run1.txt` references resolve to the real `validation/platformproof/ledger-A..C.txt` set | `w12/verification-state-proof.md`, related docs |
| 8 | External raw `emulator-5556-platform.log` hash | Append-only drift after the manifest hash; recorded bytes recovered byte-identically (see external integrity) | this repair |
| 9 | Evidence manifest immutability | The historical manifest was written over original working-tree bytes (CRLF differences from Git blobs) and includes ignored files. It is preserved unchanged and superseded for *validation* purposes by the new bounded validator and manifest of this repair only | this repair |

New Accept replay counters are only reported from the newly executed device evidence with the instrumented production adapter (`mutation-observability.md`).
