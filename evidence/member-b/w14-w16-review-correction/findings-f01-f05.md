# Independent review findings F-01 to F-05 — correction ledger

Date: 2026-11-21 (post-review repair). Parent checkpoint: W16 `3ffc4f7`.
Scope: documentation/evidence only.

## Summary

| ID | Severity | Correction | Status |
|---|---|---|---|
| F-01 | MEDIUM | Consumer-absence accounting and interpretation | Corrected |
| F-02 | LOW | Broker-restart measurement labels | Corrected |
| F-03 | LOW / EVIDENCE_GAP | W13/W16 fixture hash provenance | Corrected |
| F-04 | LOW | Uncapped sensitivity precision wording | Corrected |
| F-05 | INFO | Backup size/scope estimate | Corrected |

The raw JSON/TRX/log files and the historical W12/W13 evidence are unchanged.

## F-01 — Consumer-absence accounting

| Field | Record |
|---|---|
| Previous claim | “Publisher finished before consumer attach”; “arrivals during drain = 0”; “backlog at attach = 820”. |
| Why incorrect | At the attach snapshot only 660 messages had been published; 340 were published afterwards. 820 is remaining total work including future arrivals, not queue depth. The 15.183 s window included ongoing publishing. |
| Raw evidence | `w14-ha-mobile/raw-results/run1/consumer-absence.json`: `backlogAtAttach.publish=660`, `ready=587`, `unacked=4`, `observedBacklog=820`, `published.routed=1000`, `drainSeconds=15.183`, `drain.drain_seconds=7.607`, final counts 1000/1000/1000, duplicates 0, violations none. |
| Correct interpretation | 660 published at attach; 180 inputs completed at attach; sampled queue depth 591; 340 published after attach; 820 remaining total work including future arrivals; observed throughput 54.00609 msg/s raw (54.00777 from rounded seconds) over a mixed window; independent service capacity and recovery prediction NOT_MEASURED. |
| Impact on business correctness | None. Final identity, round/receipt counts, duplicates and invariant status are unchanged. |
| Impact on performance conclusion | Withdraws the zero-arrival/820-queue-depth basis. Keeps the retrospective identity as arithmetic only and rejects the fixed-λ 205 s counterfactual. |
| Impact on canonical task acceptance | B-W14-03 accepted only with the corrected accounting; B-W15-08 corrected; B-W15-10 records the supersession. External gates unchanged. |

## F-02 — Broker-restart measurement labels

| Field | Record |
|---|---|
| Previous claim | “14.429 s broker outage”; “0.737 s drain after reconnect”; raw `redeliverGetDelta=0`; implicit `timeline.publishStarted` meaning. |
| Why incorrect | 14.429 s is post-stop-to-API-ready and excludes the 1.707 s stop command; 0.737 s is the first zero-ready poll after reattachment, not an independently bounded drain; reset `redeliverGetDelta=0` is not a measured no-redelivery result; `timeline.publishStarted` is record-build time. |
| Raw evidence | `broker-restart.json`: `outageSecondsRequested=8`, `outageWallSeconds=14.429`, `timeline.brokerStopIssued≈1.707`, `timeline.brokerRestarted≈14.429`, drain sample at `t=0.737` already zero, `startedAtUtc=13:53:09.894`, `finishedAtUtc=13:54:03.301`, `timeline.publishStarted=13:54:02.029`. |
| Correct interpretation | Stop-issue-to-ready ≈16.137 s; post-stop-to-ready 14.429 s; first-zero-poll 0.737 s with observation uncertainty; cross-restart redelivery NOT_MEASURED; `timeline.publishStarted` is not the experiment start. |
| Impact on business correctness | None. The durable 400/400/400, zero duplicates and deterministic `Redelivered=true` proof are unchanged. |
| Impact on performance conclusion | No drain-capacity or recovery-time estimate is derived from these labels. |
| Impact on canonical task acceptance | W14 evidence wording corrected; no harness change; no effect on quorum status. |

## F-03 — Fixture hash provenance

| Field | Record |
|---|---|
| Previous claim | “Fixture hashes match W13”; driver arrays “byte-identical”; cause of the embedded Hash difference unidentified. |
| Why incorrect | Historical W13 fixtures are LF; current W16 fixtures are CRLF. The embedded SHA-256 of the canonical `{seed,size,drivers}` JSON differs exactly by newline convention. |
| Raw evidence | 50: W13 file `9a8e449c62b822fcbc2eda3c84c2b462dec170e21b6b3a9e002038e501bb8aed`, embedded `79b39caffd180d8294d39865867532b3a38850767a07e31b96df77952cc8240b`; W16 file `4fa5ab7309a9a1eb042a58303fc3869040b94d801a1c33fe7335295eb1cf6657`, embedded `25e2c4488600b5115d4fb282b558d908a584022701aee2a921b771c536c53adf`. Equivalent results for 100/300/500 are in `fixture-hash-provenance.md`. |
| Correct interpretation | Parsed driver content is identical; raw bytes differ by LF/CRLF; the canonical hash differs exactly for that reason; the original W13 frozen file SHA remains valid; no raw byte-for-byte reproduction is claimed. |
| Impact on business correctness | None. |
| Impact on performance conclusion | None; the deterministic simulation remains reproducible on the current tree. |
| Impact on canonical task acceptance | B-W16-04 wording corrected; no seed/data/algorithm change. |

## F-04 — Uncapped sensitivity precision

| Field | Record |
|---|---|
| Previous claim | “All non-timing metrics match the W13 corrected table exactly (0 mismatches, 12 dataset/policy rows)”. |
| Why incorrect | The 8 primary nearest/progressive rows are equal at published 4-decimal display precision; the 4 uncapped rows match the rounded historical table within its reporting precision, not exactly (e.g. 37.2217 vs 37.22 attempts; 2194.3555 vs 2194.3333 m). |
| Raw evidence | `w16-final/raw/progressive/progressive-vs-nearest/comparison-summary.csv` vs `w12-w13-review-repair/w13/corrected-progressive-statistics.csv` and `corrected-uncapped-statistics.csv` (the uncapped source states it is rounded). |
| Correct interpretation | 8 primary rows exact at published precision; 4 uncapped rows within historical rounded precision/tolerance; not all 12 numerically exact. |
| Impact on business correctness | None. |
| Impact on performance conclusion | Equal-attempt null result preserved; no Progressive superiority claim. |
| Impact on canonical task acceptance | B-W16-04/B-W16-09 wording corrected. |

## F-05 — Backup size/scope

| Field | Record |
|---|---|
| Previous claim | “Full 90 MB historical raw evidence is intentionally not duplicated.” |
| Why incorrect | The committed evidence tree is ~33 MB on this worktree; the excluded historical W12/W13/repair evidence is ~18.5 MB; the portable archive is 1.77 MB compressed / 13,164,273 bytes uncompressed. The 90 MB figure is not reproducible from the repository. |
| Raw evidence | Measured worktree/archive sizes in `backup-scope-correction.md`; original `backup.zip` SHA-256 `b83e7ad1c8f6e859d18136c841ce2ed594c0611bedb0788165221065f2532a88`. |
| Correct interpretation | The portable backup does not duplicate the historical raw corpus and retains three manifest pointers; it is not a full offline historical archive. |
| Impact on business correctness | None. |
| Impact on performance conclusion | None. |
| Impact on canonical task acceptance | B-W16-11 wording corrected; `PORTABLE_W16_PACKAGE=PASS`, `FULL_OFFLINE_HISTORICAL_EVIDENCE_ARCHIVE=NO` retained. |
