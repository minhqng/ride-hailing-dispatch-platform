# F-05 — Backup size and coverage correction

Status: documentation correction. The original `backup.zip` is preserved
unchanged. A separate corrected archive is added for a coherent handoff.

## 1. Withdrawn claim

The previous backup README stated that approximately **90 MB** of historical
raw measurements were excluded. That amount is not reproducible from the
repository and is withdrawn.

## 2. Measured values at the original W16 checkpoint

These are worktree/archive measurements, not Git blob sizes:

| Scope | Measured value |
|---|---:|
| Committed `evidence/` worktree total | ≈33 MB |
| W12 historical evidence | ≈167 KB |
| W13 historical evidence | ≈1.3 MB |
| W12/W13 review-repair evidence | ≈17 MB |
| Excluded historical W12/W13/repair total | ≈18.5 MB |
| Original `backup.zip`, compressed | 1,770,419 bytes |
| Original `backup.zip`, extracted | 13,164,273 bytes |
| Original ZIP entries / indexed payload | 265 / 264 |

`du -sh` reports worktree bytes; ZIP sizes are compressed/extracted archive
bytes. They are not interchangeable and no Git blob-size claim is made.

## 3. Coverage

The portable archive contains W14, W15 and W16 reports/raw rehearsal evidence,
the two scripts, the four fixture definitions, the environment and
source-manifest, and three historical manifest pointers. It intentionally does
not duplicate the historical W12/W13/repair raw corpus.

The correction supplement `../w16-final/backup/backup-corrected.zip` is separate
from the preserved original. It contains only the corrected reports and this
correction package under `evidence/member-b/...`; it does not duplicate the
original archive payload. Overlay it on the original for a corrected handoff.
Its compressed size and SHA-256 are recorded in the correction manifest (outside
the supplement, avoiding circular hashes). Its internal checksum index is
generated over its own files.

## 4. Retained status

```text
PORTABLE_W16_PACKAGE: PASS
FULL_OFFLINE_HISTORICAL_EVIDENCE_ARCHIVE: NO
```

The portable archive is not fully self-contained with respect to historical raw
evidence. The historical manifests remain the references for that corpus.
