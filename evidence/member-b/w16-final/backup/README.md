# W16 backup package

Archive: `backup.zip` (1.77 MB, 265 entries). Created and validated
2026-11-21 on the W16 local checkpoint. This is a portable, content-auditable
backup, not a deployment artifact.

## Contents

- `w16/` — W16 task matrix, release regression, rehearsals, demo runbook,
  defense Q&A, mobile walkthrough, performance bundle, contribution ledger,
  evidence index, and raw rehearsal/CON-01/stale/progressive outputs.
- `w14/` — W14 HA/mobile package including raw run results and the Android JVM
  test archive.
- `w15/` — freeze reports, clean-clone logs/TRX/exit codes, Android JVM archive,
  and the W15 evidence manifest.
- `historical/` — W12/W13/repair manifest pointers only (full 90 MB historical
  raw evidence is intentionally not duplicated; it is referenced by these
  manifests and remains in the repository history).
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
