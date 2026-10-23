# B W9 bounded relay

Status: complete; staged and uncommitted for fresh independent review.
Base: dffe4f30f9be7cd53ab7bca32471c3b841900a1f.

Outcome: Driver/Matching original intents can traverse an explicitly isolated
RabbitMQ sink using the existing durable lease and shared confirmed publisher.
Production activation, Trip consumers, shared topology, migrations, W10 and Git
publication are excluded. Existing W9 fixes and all historical artifacts stay intact.

1. Verify frozen baseline and create isolated worktree (complete).
2. Add bounded, locked eligibility paging without changing existing claim/settle
   contracts. Validate original metadata and preserve JsonElement payload names.
3. Add service-local relay/worker plus B-owned linked test transport/options.
   Default off; explicit environment, disposable vhost/exchange/key and credentials
   required. One in-flight publish, finite deadlines, conservative recreation.
4. Exercise real PostgreSQL/RabbitMQ and the R-01–R-15 fault matrix; retain W9
   authority, migration concurrency, Redis and request ABI tests unchanged.
5. Review staged scope; freeze/export exact index; Release build and all discovered
   backend projects twice; retain TRX identities, source/blob/assembly provenance
   externally. Leave staged, uncommitted and report in Vietnamese.

Completion evidence: 50 focused relay cases passed; original focused Driver
Outbox/ABI 39 and Matching Outbox 17 passed. Both final unfiltered backend runs
passed 1126 cases, zero failed/skipped, retaining all 1076 historical identities
and all 50 relay identities. The old compiled ABI consumer passed twice.
Tested tree: af0893afc7215c3af0f6101295b0f1d219b89ed1. All 683 source files and
3848 assembly hashes are unchanged after testing. Only the evidence summary and
this plan change after the tested export; exact delta/final tree are external.
See ../../evidence/member-b/w09-bounded-relay/README.md and
D:/w9-relay-artifacts/final-complete/final-provenance.json.

Acceptance: no incompatible-row attempts; no false SENT; current-token CAS only;
same identity on uncertain replay; positive broker confirm distinct from sink ACK;
bounded cancellation/recovery; no production route; both unfiltered runs pass
with zero failures/skips. Missing runtime evidence is VALIDATION_BLOCKED.

Risks: bounded paging gives eventual progress, not a production backlog SLA;
application clocks require synchronized hosts. Production hold/redrive, A consumer
acceptance and C routing/recovery convention remain separate dependencies.
Rollback: disable relay; preserve all durable intent/delivery evidence and schema.
