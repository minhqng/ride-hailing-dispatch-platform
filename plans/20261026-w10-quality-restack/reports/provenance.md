# Provenance and repair ledger

Baseline main: 7042c6d04e2da56bcc7b7c39654eefc917a0a6bf; tree 363983f007988e3da75bfac49b92cb93d84c38ac.

The primary checkout remains at ec562ea75ba964ae2306f03e85d981f583fd24db with its unrelated untracked path intact. Existing worktrees, including staged B-W10 and older delivery trees, were inspected and preserved. No old leader candidate was reset.

| Original | Replayed | Original author | AuthorDate | Patch |
|---|---|---|---|---|
| ef0ac3072d4c0639ff0af1f0c71707fd9584dafc | f802a18ced6cb77d9c2618c71e60d050fbc6dfa3 | vitquaybarking | 2026-10-25T11:08:04+07:00 | context differs; added/removed lines identical |
| 248f6234feb59605426ac51aafc1e506c3c55ed7 | 978ff8719dff5baa18448295494fd22075c9736f | vitquaybarking | 2026-10-25T11:21:29+07:00 | stable patch-id equal |
| f3c7fbbf215bec56f2a9afe8e72763d2eafa7a70 | 8b406621cc707bd2de55c5b5698c427ca4052c62 | vitquaybarking | 2026-10-25T11:28:08+07:00 | stable patch-id equal |
| f1a0052da333d98fbac0664cf62998ae50fc10c1 | 689a4d6ee966e3c7e12cbaee397de2751eae9d0c | vitquaybarking | 2026-10-25T11:33:18+07:00 | stable patch-id equal |
| 8160cafea3bb4f236eb583f77f0b6765c89ccb1f | 1af06059078fbd4e4416597d1a3bc582a7137c63 | giaback | 2026-10-25T17:05:08+07:00 | stable patch-id equal |
| 3efa3f76e9ed0b77794bf836571d514f58e07f1d | 4f395e945b633866f02032ef0e40838f3d6c35e9 | giaback | 2026-10-25T17:05:13+07:00 | stable patch-id equal |
| b37bab773a2e47c457d4b9e1b8967f5b33e513bc | 397d63d2c71db7bfcb7644d15828f68a742c51d2 | giaback | 2026-10-25T17:05:17+07:00 | stable patch-id equal |
| 7aa36e26f59f7511ab4c1b672ca35b627cd09de7 | 9d373901cd1c4bf40df0102c3566d1fdc14b3a6c | giaback | 2026-10-25T17:05:21+07:00 | stable patch-id equal |
| c4bd0bb5f7af9ec57eef4e32e3bc5d27942de703 | 506ccb64e809bcdf987b49f2e867a614d756c1b0 | giaback | 2026-10-25T17:24:59+07:00 | stable patch-id equal |
| 04238f799b04ce4dbc0e2d5979b35963658b998b | 97c0bb406b72460a29eb19d3a4926456b092a1f0 | giaback | 2026-10-25T18:40:24+07:00 | stable patch-id equal |

A first replay changes no member added/deleted code: range-diff shows only W09 cleanup comment context around the inserted ConfirmedAt field. The delivered executor columns, source fences and migration snapshot are retained. All nine other replay patch IDs match; all ten author/date comparisons match. Git patch equality is supplemented by review of the W09/W10 transaction and navigation seams. No lower-week commits were replayed.

Local anchors: leader/quality/A-W10-on-W09 = 689a4d6ee966e3c7e12cbaee397de2751eae9d0c; leader/quality/D-W10-on-W09 = 97c0bb406b72460a29eb19d3a4926456b092a1f0 (combined A+D replay anchor, not an independent D-only stack). Both are branch refs; only leader/integrate-w10-quality has a new worktree at D:/ride-hailing-w10-quality.

| Leader commit | Purpose | Proof |
|---|---|---|
| 17e769f | Canonical release confirmation and Driver version fence | Initial Saga 8 pass/5 fail; full Trip 295 pass; alias and missing/stale source regressions |
| e010dfc | One authorization-derived void identity across Saga/outbox/Development HTTP; remove key from reconciliation diagnostic | 48 focused Saga/cleanup tests; actual W09 HTTP identity compared with Saga command |
| f092060 | Only navigate away after confirmed OFFLINE | One-test RED; ViewModel suite GREEN |
| 90e52b0 | Legacy adoption, cleanup continuation and retained Payment receipt recovery; actual C/broker compatibility proof | 21 focused PostgreSQL/RabbitMQ cases GREEN |
| 0c9df82 | Reconcile GO_OFFLINE through Driver authority, preserving UNKNOWN on read failure | One-test RED; final Android gates GREEN |
| c37c516 | Capture/receipt unavailable without a server result | Four JVM assertions RED; Android gates GREEN on corrected source |

Leader commits use the existing configured Git identity Khahn_nh. GitHub authenticated login is Fried-toofuu; no member identity was assigned to leader edits and no Co-authored-by was introduced. Source member Author and AuthorDate are unchanged; committer identity/date naturally reflect local replay.

Protected W11 heads:

| PR | Source branch | SHA | Base |
|---|---|---|---|
| 74 | feature/A-W11-ride-rescue | d850ff16f60e767497b62f7d0150ec8f90f7f952 | feature/A-W10-persisted-saga |
| 71 | feature/B-W11-fault-rescue | 806de172d87062ca4f7c3cd07bb5bc3c3020986c | feature/B-W10-driver-lifecycle |
| 41 | feature/C-W11-notification-faults | 2c95cf279554dc865c71f6d2708fa46960df06f8 | feature/C-W10-payment-outbox |
| 76 | feature/D-W11-ride-rescue | f1d89debec33d43d84e11ae0d1ca15a8d2112370 | feature/D-W10-trip-lifecycle |

All remain OPEN. Original A73 and D75 remain OPEN at their supplied heads and original bases. Delivered PRs 80/81/84/85/86/87 are MERGED. B/C source trees are reused from main with zero changes in this candidate.

W11 cascade: restack later onto the accepted W10 candidate; carry canonical DriverReservationReleased semantics and source fences into A-W11, preserve stable void identity and durable receipt/cleanup recovery, then reconcile Rescue assignments with B lifecycle authority and D navigation. Do not replay old lower-week ancestry or enable B relay as part of that cascade. No W11 business code was copied or edited here.
