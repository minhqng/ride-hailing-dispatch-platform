# Integrated delivery evidence addendum — 2026-11-26

Status: evidence alignment for the integrated baseline recorded in
`docs/INTEGRATION-2026-11-26.md`.

- Integrated `main`: `ba89548` (code tree `bd01832`), tagged `v1.0.0`.
- Scope: documentation and evidence annotations only. No code change, no
  historical checksum/manifest regeneration, no tag move and no release action.
  The current D repair manifest was regenerated for its appended note (see D).
- This addendum does not change the evidence rules in
  `docs/03-verification-demo.md` §21; it records how the member evidence
  documents map to the integrated tree.

## Corrections applied

### B — status

The B status text is in `evidence/member-b/w16-final/README.md`; there is no
`evidence/member-b/README.md` in the integrated tree.

- The status now names `main` `ba89548` (`bd01832` code tree) as the integrated
  baseline.
- PR #101 (B W12-W13) and PR #105 (B W14-W16) are merged; the integrated
  delivery commits are `e4cd079` and `a9c4a2c`; no PR is open; no B tag exists.
- The four release-specific reruns were not re-executed at `ba89548`. Their
  status is `NOT_RERUN_AT_ba89548` with the preliminary local PASS retained as
  checkpoint evidence, not an integrated-baseline PASS.
- No result, rehearsal, performance or claim boundary in the B package was
  changed beyond this status.

### C — tag/checksum boundary

`evidence/member-c/final/review-checklist.md` now states the documented
boundary rather than an unqualified tag/checksum PASS:

- `member-c-w16-release` marks the audited baseline `073513d`.
- Review-loop head is `ba6464a`; the review-loop work is post-release-tag. The
  `member-c-w16-review-loop` tag currently resolves to `ae764c8`, one
  documentation commit after `ba6464a`.
- The 76-file `checksums.sha256` set is evidence-only and archival to
  `073513d`; it is not an integrated-tree checksum. The two documented post-tag
  changes remain `release-verification.md` and `grafana-dashboard.json`.
- The leader review accepted this boundary. The row for A/B/D human review is
  marked waived by the leader decision; historical W13 and cross-team checklist
  rows keep their original status.
- `checksums.sha256` and the C release manifest were not rewritten.

### A — source-commit discrepancy

`evidence/member-a/final/source-commit-clarification.md` records the
clarification; the historical manifest and verification remain unchanged.

- `release-manifest.json` cites `9836288` (manifest generated at the A W16 tree
  after the C W16 branch merge).
- `release-verification.md` cites `1b160a7` (the earlier A W15-to-W16 merge
  where the rehearsal ran; the rehearsal summary records the same clean-tree
  SHA).
- `1b160a7` is an ancestor of `9836288`, which is an ancestor of the A tag
  `member-a-w16-release` (`8dc82bb`).
- Both are member-branch baselines, not integrated `main`; the integrated
  baseline remains `ba89548`.

### D — integrated re-run

`evidence/member-d/phase2-regression-repair/review-findings.md` keeps its D
verdict and checkpoint figures, with an appended integrated note:

- D checkpoint `5265525`: 740/740 JVM, 196/196 presentation connected, 6/6 app.
- Integrated `ba89548` (`bd01832`): 763/763 JVM (domain 62, data 220,
  presentation 453, app 28), 197/197 presentation connected, 6/6 app connected.
- The delta is the integrated tree's combined A/B/C/D suites, not a
  reclassification of D. The D server-authoritative operation query is merged in
  `bd01832`.
- `D_PHASE2_LOCAL_REPAIR_GREEN` and the open human/live gates are unchanged.

## Leader review decision

- The delivery leader is the primary reviewer for this integration.
- External A/B/D sign-off is waived by the leader's decision.
- The leader's review is the review of record for this delivery.
- This is a review-scope decision, not a Core Gate, M2, M3, production-release or
  performance claim. The open gates listed in `docs/INTEGRATION-2026-11-26.md`
  remain open.

## Historical checksum/manifest impact

The edits above intentionally annotate three files that were snapshotted by
member manifests. The B and C historical manifests were not regenerated; their
entries below no longer match the annotated working tree. The D repair manifest
was regenerated and its validator passes with the current file:

| Historical record | Entry | Recorded SHA-256 | Consequence |
| --- | --- | --- | --- |
| `evidence/member-b/w16-final/evidence-manifest.json` | `README.md` | `1a9df65adb5d52655eb51a8214686c85f2f88af641558a4c82d7dc1a3e63b9a5` | status edit only |
| `evidence/member-c/final/checksums.sha256` | `evidence/member-c/final/review-checklist.md` | `92840580e8ac6fbdcc4c5cdce2767761fa578ff2544727e812400f3e097d26a1` | boundary row edit only |

These records remain valid as snapshots of the pre-annotation artifacts. A
consumer verifying byte hashes must treat the two historical records (B README,
C checklist) as post-manifest edits against their member baselines. The D repair
manifest was regenerated after the annotation: the validator passes with 15
files, and `review-findings.md` is recorded at its current hash. The C 76-file
checksum set remains archival to `073513d`; the B historical manifest was not
regenerated.

`evidence/member-a/final/release-manifest.json` is unchanged: it still describes
41 files at `9836288`. The new A clarification note is intentionally not in that
manifest.

## Remaining provenance limits

- No member evidence was re-executed for this alignment. Tags continue to point
  at member baselines: A `member-a-w16-release` (`8dc82bb`), C
  `member-c-w16-release` (`073513d`), C review-loop tag (`ae764c8`). The
  integrated baseline tag `v1.0.0` is at `ba89548`; this addendum neither moves
  nor reinterprets it.
- B checkpoint documents other than the README (`task-matrix.md`,
  `release-regression.md`, `rehearsal-results.md`, `final-evidence-index.md`)
  still describe PR #101 as open, no tag and preliminary status. Those are
  historical checkpoint statements.
- `evidence/member-d/phase2-regression-repair/project-review.md` still records
  the review-time state (`main` at `f32aa6b`, PRs #101–#105 open). It was not
  rewritten.
- The C checklist keeps its historical W13 rows and the C<->A/B/D cross-team
  checklist rows as originally recorded; only the W16 tag/checksum and A/B/D
  human-review rows were updated for the leader decision.
- Verification remains local. CI checks are billing-blocked; the receipts named
  in `docs/INTEGRATION-2026-11-26.md` are local Gradle output and are not
  committed to the repository.
- Open gates are unchanged: live authenticated two-device journey, production
  Driver Offer query/Reject/expiry on Android, identity/credential issuance,
  Android FCM/deep-link client, full R8 runtime acceptance, manual TalkBack and
  landscape IME, Docker/Testcontainers suites, W15 performance, and CI billing.
