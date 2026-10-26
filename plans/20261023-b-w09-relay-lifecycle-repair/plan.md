# B isolated relay lifecycle repair

Outcome: retain one transport owner through Unknown, cancellation and shutdown;
successful worker stop means execution and transport disposal actually completed.
Default-disabled isolation, original envelopes, claims and settlement CAS remain unchanged.

Baseline: HEAD `dffe4f30f9be7cd53ab7bca32471c3b841900a1f`, staged tree
`37406d3951a48ac6d640beea11e522e98ad927f8`. External evidence:
`D:/w9-relay-lifecycle-repair-20261023/`; previous evidence is read-only.

1. Completed: preserve 683 raw source blobs/modes, reconstruct original tree;
   reproduce unchanged independent shutdown assertion: 3.004 seconds, worker incomplete.
2. Completed: inspect client blocking operations and establish owned retirement,
   explicit drain budget and truthful insufficient-deadline handling in both hosts.
3. Completed: permanent real broker ACK proxy lifecycle/recovery tests; both actual
   host stops pass. Disposable mutation removing single-disposal ownership fails.
4. Completed: frozen tree `c8c28d7f2ee8aab102a319408e693b3c446956c2`, 688 raw files;
   61 focused cases pass. Ten projects twice: 1,137 passes per run, no failures/skips;
   all 1,126 previous identities plus 11 lifecycle cases retained. Old ABI consumer
   passes twice; all 3,848 assembly hashes rechecked. Final tree/provenance and the
   documentation-only final delta are recorded in external final-provenance.json.

Verdict: B_W09_RELAY_LIFECYCLE_REPAIR_READY_FOR_REREVIEW.
Next action: START_FRESH_INDEPENDENT_B_W09_RELAY_REREVIEW.

Constraints/non-goals: B-owned only; no BuildingBlocks, stores, eligibility, migrations,
business authority, production routing/activation, commit, push or PR changes.
Acceptance: original RED preserved; sufficient graceful stop includes disposal; short
external stop reports failure while execution retains cleanup ownership; no false SENT;
same-ID recovery and stale-token rejection; all required checks green for tested tree.

Risk: RabbitMQ 7.2.1 has uncancellable internals. A budget is a monitored drain
contract, not proof of a universal runtime upper bound. An overrun must remain
owned, block reuse and fail graceful completion; never detach cleanup to fake a bound.
Rollback: restore only repair deltas from the preserved reviewed blobs, retaining the
original staged candidate and all external evidence. No destructive Git operation.
