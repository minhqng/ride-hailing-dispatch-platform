# B W14–W16 post-review evidence correction

Status: `B_W14_W16_EVIDENCE_REPAIRED_READY_FOR_FRESH_VERIFICATION` candidate.
Scope: F-01, F-02, F-03, F-04, F-05 and F-04-R1 from the independent B
W14–W16 reviews.
Mode: local documentation/evidence correction only.

## 1. What this package is

This directory is the canonical correction overlay for the original B W14/W15/W16
evidence package. It corrects the consumer-absence accounting (F-01), the
broker-restart measurement labels (F-02), the W13-vs-W16 fixture-hash wording
(F-03), the uncapped-sensitivity precision wording (F-04), and the unsupported
backup-size estimate (F-05).

It does not change production source, tests, the Android tree, infrastructure,
database schema, configuration, or the W14 broker-failure harness. It does not
modify any original raw JSON, TRX, log, or historical W12/W13 measurement.

## 2. Immutable provenance

```text
Original reviewed W12/W13 head:
8d4f596e8882d30ab74872b694b61b79e4b31803
tree 2a7c3eb9ef873200e43d1c0984d5c33a2b81d741

Original W14 checkpoint:
caced235e9195a84e9baa5ab3fdd00a49bdd4e18
tree a040c360f24397d8cb96bb0fb892c8f810175152

Original W15 checkpoint:
2dd0cf07f5dc5078c6e22d264d07d8e211f2d1df
tree cfc2b297020dff70c3bb558202fd0a14bba773a9

W15 frozen executable source:
e97dbaac539dc58e902f7ca77d8b5e308788b348
tree 5271ebfacf9c37c0af49745c1b44bf36f18d708b

Original W16 checkpoint (parent of this correction):
3ffc4f786f8205dd4dac6482002cf12f19593c3d
tree b36bb3aed06dbd766a09502709e04cc31b6fe468
```

The correction branch is placed directly on `3ffc4f7`; the original seven
W14–W16 commits and the 26 reviewed W12/W13 commits are unchanged.

## 3. Manifest policy

The original W14, W15 and W16 manifests remain bound to their original
checkpoints. They are historical records and do not verify the corrected report
bytes. The correction manifest in this directory is canonical for the `bc80c8c`
correction checkpoint and records both the original and corrected hashes for
that checkpoint.

F-04-R1 changes two documents that the `bc80c8c` manifest indexed. That
manifest remains historical evidence of the `bc80c8c` checkpoint; it is not
claimed to verify the corrected bytes. `f04-r1-addendum.json` records the
original Git blob/SHA-256, the corrected SHA-256, the source hashes and the
comparison bounds for the corrected checkpoint. The other 27 artifacts remain
unchanged and still verify against `bc80c8c`. Copies of the two corrected
documents inside `backup-corrected.zip` are superseded for those paths; the
repository bytes and the addendum are authoritative.

Do not silently update an original manifest to match a corrected report. Do not
claim that an original manifest verifies revised bytes.

## 4. Files

| File | Purpose |
|---|---|
| `findings-f01-f05.md` | Correction ledger for all five findings |
| `corrected-consumer-absence-accounting.md` | F-01 canonical accounting and interpretation |
| `consumer-absence-recalculation.json` | Raw fields, formulas and derived values |
| `recalculate_consumer_absence.py` | Small read-only checker for the F-01 values |
| `broker-restart-measurement-errata.md` | F-02 measurement-boundary errata |
| `fixture-hash-provenance.md` | F-03 LF/CRLF fixture-hash explanation |
| `sensitivity-precision-audit.md` | F-04/F-04-R1 precision and source audit |
| `backup-scope-correction.md` | F-05 measured backup scope and archive policy |
| `supplement-README.md` | Overlay-supplement README included in `backup-corrected.zip` |
| `f04-r1-addendum.json` | F-04-R1 original/corrected hashes, source hashes, comparison bounds and manifest scope |
| `evidence-manifest.json` | Manifest for the `bc80c8c` correction checkpoint; historical for the F-04-R1 paths |

Corrected authored reports:

```text
../w14-ha-mobile/backlog-recovery.md
../w14-ha-mobile/node-loss-experiment.md
../w14-ha-mobile/reconnect-redelivery.md
../w14-ha-mobile/regression-summary.md
../w14-ha-mobile/README.md
../w15-freeze-report/performance-results.md
../w15-freeze-report/performance-methodology.md
../w15-freeze-report/threats-to-validity.md
../w15-freeze-report/evidence-index.md
../w16-final/README.md
../w16-final/task-matrix.md
../w16-final/rehearsal-results.md
../w16-final/release-regression.md
../w16-final/final-evidence-index.md
../w16-final/backup/README.md
```

## 5. What changed, in one paragraph

F-01 replaces the false “publishing had finished / arrivals = 0 / backlog = 820”
reading with exact labels: 660 published at the attach snapshot, 180 completed
inputs at attach, 591 sampled queue depth, 340 messages published after the
snapshot, 820 remaining total work including future arrivals, 15.183 s
attach-to-final settlement, 7.607 s publisher-join-to-final sub-window, and a
54.00609 msg/s raw observed completion throughput over a mixed window
(54.00777 from the rounded 15.183 s). Independent
service capacity and recovery prediction are `NOT_MEASURED`. F-02 labels the
0.737 s broker-restart drain as a first-zero poll, the 14.429 s outage as
post-stop-to-API-ready excluding the 1.707 s stop command, and the raw
`redeliverGetDelta=0` as reset-invalid. F-03 identifies the W13/W16 embedded-hash
difference as LF-vs-CRLF canonicalization, not a driver-data change. F-04
records that the 8 primary rows are equal at the published 4-decimal
precision, that the 4 uncapped non-timing rows reproduce the original W13
summary at that same published precision, and that the rounded-derived W13
reconstruction has small quantified differences consistent with the actual
per-run precision (attempts 2 decimals, distance 1 decimal, success
4 decimals). F-05 replaces the unsupported 90 MB claim with measured worktree
and archive sizes.

## 6. Verification

```bash
python evidence/member-b/w14-w16-review-correction/recalculate_consumer_absence.py
python - <<'PY'
import json, hashlib, pathlib
root = pathlib.Path('evidence/member-b')
ledger = json.loads((root/'w14-w16-review-correction/f04-r1-addendum.json').read_text())
for item in ledger['corrected_files']:
    b = (root/item['path']).read_bytes()
    assert len(b) == item['corrected_bytes'], item['path']
    assert hashlib.sha256(b).hexdigest() == item['corrected_sha256'], item['path']
    print('F-04-R1 OK', item['path'], hashlib.sha256(b).hexdigest())
PY
```

The `bc80c8c` correction manifest remains historical evidence for that
checkpoint; it does not verify the two F-04-R1 corrected files. All other 27
artifacts from that manifest remain unchanged and still verify. The original
W14/W15/W16 manifests still verify the original checkpoint only. The corrected
archive `../w16-final/backup/backup-corrected.zip` is separate from the
preserved original `backup.zip`; its hash is recorded in the `bc80c8c`
correction manifest. Its copies of the two F-04-R1 documents are superseded for
those paths. It is portable, not a full offline historical archive.

## 7. Bounded conclusions

- Business correctness was never affected: final inputs/rounds/receipts remain
  1000/1000/1000, duplicate business effects 0, invariant violations 0.
- No independent service-capacity or recovery-prediction claim is made.
- No three-node quorum, physical-device, human or team-release claim is made.
- C 3-node quorum, A/D reviews, team release commit/tag, human drill and
  physical E2E remain external and pending.

## 8. F-04-R1 precision/source addendum

F-04-R1 corrects [sensitivity-precision-audit.md](sensitivity-precision-audit.md)
and this README; the changes are documentation only.

- Historical per-run precision: success 4 decimals; attempts 2 decimals;
  mean final distance 1 decimal (0.1 m; mean rounding bound 0.05 m).
- The original W13 `comparison-summary.csv` uncapped non-timing means are
  reproduced by W16 at the published 4-decimal precision for all four sizes.
- The rounded-derived `corrected-uncapped-statistics.csv` differs by at most
  0.0033 attempts, 0.0353 m mean distance and 0.0000333 success, within the
  actual per-run bounds.
- `f04-r1-addendum.json` records the original/corrected hashes and source
  hashes. The `bc80c8c` correction manifest remains bound to `bc80c8c`; the
  original W14/W15/W16 manifests remain bound to their original checkpoints.
- The copies of these two files inside `backup-corrected.zip` are superseded;
  the archive itself and its SHA-256 are preserved.
