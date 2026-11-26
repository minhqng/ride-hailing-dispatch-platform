# Original evidence byte lineage

The original worktrees remain untouched and clean. Their original manifests
still validate all 15 W12 records (136,146 bytes) and all 245 W13 records
(865,518 bytes). The archives here retain those exact authored artifact bytes
plus each original manifest; the original records have not been rewritten.

The provenance audit found a pre-existing distinction between authored bytes and
committed Git bytes: 66 W13 text files have CRLF in the original Windows
worktree/manifest and LF in the original `1bf8516` Git blobs. The exact-HEAD
review export also has the LF blobs. W12 has no such artifact difference.
Every difference is exclusively CRLF versus LF; no content or original commit
has changed. Git's original `.gitattributes` uses text normalization.

`original-eol-ledger.json` records both subjects' byte lengths and SHA-256s for
all 260 artifacts. `original-w12-evidence.zip` and `original-w13-evidence.zip`
preserve the manifest-matching authored bytes portably for a fresh reviewer.
Original Git blobs remain unchanged at their original paths. Do not conflate
their normalized byte hashes with the original authored-byte hashes.

`../validation/original-artifact-audit-initial-checkout.json` retains the first
checkout-byte mismatch result. The corrected audit verifies the byte-exact
archives, committed manifests, unchanged historical blobs, protected ref/trees
and original twelve-commit ancestry. It does not suppress unexplained drift:
any difference beyond the documented line-ending transformation fails.

Re-run from the repository root:

```text
python evidence/member-b/w12-w13-review-repair/validation/audit-original-artifacts.py
```

The new repair evidence disables text normalization locally, so its manifest
hashes the exact captured and committed bytes, including original encodings.
