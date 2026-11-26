# W16 backup package

Archive: `backup.zip` (1,770,419 bytes compressed; 13,164,273 bytes extracted;
265 entries). Created and validated 2026-11-21 on the original W16 checkpoint.
This is a portable, content-auditable backup, not a deployment artifact.

The original archive is preserved as historical evidence. A separate
`backup-corrected.zip` is a correction supplement, not a standalone full backup:
it contains the corrected reports and correction package under
`evidence/member-b/...` for overlay on the original. Its compressed size and
SHA-256 are recorded in
`../../w14-w16-review-correction/evidence-manifest.json`. The original archive
is not silently replaced.

## Contents

- `w16/` — W16 task matrix, release regression, rehearsals, demo runbook,
  defense Q&A, mobile walkthrough, performance bundle, contribution ledger,
  evidence index, and raw rehearsal/CON-01/stale/progressive outputs.
- `w14/` — W14 HA/mobile package including raw run results and the Android JVM
  test archive.
- `w15/` — freeze reports, clean-clone logs/TRX/exit codes, Android JVM archive,
  and the W15 evidence manifest.
- `historical/` — W12/W13/repair manifest pointers only. The portable archive
  does not duplicate the historical raw evidence corpus; it is referenced by
  these manifests. At the original checkpoint the committed `evidence/` tree was
  ≈33 MB on the worktree and the excluded W12/W13/repair portion was ≈18.5 MB;
  these are worktree measurements, not Git blob sizes.
- `scripts/` — `w14-broker-failure.py`, `w16-rehearsals.sh`.
- `fixtures/` — the four frozen progressive dataset definitions.
- `source-manifest.json` — baseline/PR/SHA lineage.
- `environment.md` — versions and host constraints.
- `backup.sha256` — SHA-256 for every file except itself.

## Restore and verify

```bash
mkdir restore && cd restore
unzip /path/to/backup.zip
sha256sum -c backup.sha256    # or: shasum -a 256 -c backup.sha256
```

Independent validation performed during creation:

- extracted to a fresh directory;
- all 264 listed files present;
- 0 SHA-256 mismatches;
- no unlisted files;
- required key artifacts present.

## Post-review correction

F-05 removes the unsupported “90 MB” estimate and records measured scope.
F-01–F-04 corrected reports are in the separate `backup-corrected.zip`
supplement and in `../../w14-w16-review-correction/`. The original `backup.zip`
remains valid for its original checkpoint; its embedded W14/W15/W16 reports are
superseded by the corrected versions. See
`../../w14-w16-review-correction/backup-scope-correction.md`.

## Exclusions and safety

- No real service credentials, JWTs, private keys, production secrets or
  customer data are included. A secret-pattern scan flagged one script only
  because of a literal connection-string template (`Password={PG_PASSWORD}`);
  it is a local test-only placeholder, not a credential.
- Generated caches/build outputs are excluded; only evidence and fixture
  definitions are included.
- The archive is not proof of recoverability by itself; the extracted hash
  check above is the proof.
- Claims remain bounded by `w15/threats-to-validity.md` and
  `w16/final-evidence-index.md`.
