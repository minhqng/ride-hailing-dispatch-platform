# B W14–W16 post-review evidence correction

Status: `B_W14_W16_EVIDENCE_REPAIRED_READY_FOR_FRESH_VERIFICATION` candidate.
Scope: F-01, F-02, F-03, F-04, F-05 from the independent B W14–W16 review.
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
bytes. The correction manifest in this directory is canonical for the corrected
checkpoint and records both the original and corrected hashes.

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
| `sensitivity-precision-audit.md` | F-04 exact-vs-rounded comparison |
| `backup-scope-correction.md` | F-05 measured backup scope and archive policy |
| `supplement-README.md` | Overlay-supplement README included in `backup-corrected.zip` |
| `evidence-manifest.json` | Canonical manifest for the corrected checkpoint |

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
difference as LF-vs-CRLF canonicalization, not a driver-data change. F-04 records
8 exact primary comparison rows and 4 uncapped rows within historical rounded
precision. F-05 replaces the unsupported 90 MB claim with measured worktree and
archive sizes.

## 6. Verification

```bash
python evidence/member-b/w14-w16-review-correction/recalculate_consumer_absence.py
python - <<'PY'
import json, hashlib, pathlib
root = pathlib.Path('evidence/member-b')
m = json.loads((root/'w14-w16-review-correction/evidence-manifest.json').read_text())
for a in m['artifacts']:
    b = (root/a['path']).read_bytes()
    assert len(b) == a['bytes'] and hashlib.sha256(b).hexdigest() == a['sha256'], a['path']
print('correction manifest OK', len(m['artifacts']))
PY
```

The original W14/W15/W16 manifests still verify the original checkpoint only.
The corrected archive `../w16-final/backup/backup-corrected.zip` is separate from
the preserved original `backup.zip`; its hash is recorded in the correction
manifest. It is portable, not a full offline historical archive.

## 7. Bounded conclusions

- Business correctness was never affected: final inputs/rounds/receipts remain
  1000/1000/1000, duplicate business effects 0, invariant violations 0.
- No independent service-capacity or recovery-prediction claim is made.
- No three-node quorum, physical-device, human or team-release claim is made.
- C 3-node quorum, A/D reviews, team release commit/tag, human drill and
  physical E2E remain external and pending.
