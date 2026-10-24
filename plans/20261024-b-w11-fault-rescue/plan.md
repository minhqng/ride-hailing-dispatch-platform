# Member B W11 fault and Rescue build

Status: in progress. Base: `5ef8424c5895776b854c6d649541ac7155059440`.

Outcome: stage a B-owned deterministic fault harness and exact Rescue safety
primitives for review. Preserve PostgreSQL authority, UNKNOWN uncertainty,
immutable attempt/reservation/input lineage and existing W9/W10 behavior.

Constraints: Driver, Matching and B integration tests only; documentation of
their contracts is included. No Trip, Android or shared messaging changes, no
production activation, no commit/push/PR/history mutation. Existing worktrees
and business infrastructure are preserved.

Non-goals: implementing Trip Rescue policy/state machine/PickupChallenge,
production trusted Trip authorization transport, or connected Saga acceptance.

## Phases

1. Scout canonical documents and actual W10 source; record gaps and exact
   external contracts. Done; source map is in the external evidence directory.
2. Record state invariants before edits; implement test-only deterministic
   Driver boundaries, Matching fences, exact cleanup and replacement admission.
3. Exercise actual PostgreSQL/Redis with bounded barriers, response suppression,
   fixed seeds, stable replay and old/new context separation.
4. Run focused and repeatability tests, review/security probes, then two complete
   unfiltered backend passes against one frozen source/binary set.
5. Audit identities and preservation; stage only reviewed B-owned changes and
   record final tree/source/index manifests without committing.

Acceptance: all six precise boundaries; no replacement reserve before exact old
cleanup and simulated Trip permission; fresh durable new-round identities and
immutable replay; stale Driver/round fences; truthful unknown diagnostics;
all 1,193 historical test identities retained across all ten projects and two
complete passes with zero failure/skip/inconclusive; exact tested/staged drift
audit. Connected A-owned acceptance remains explicitly external.

Evidence and execution reports: `D:/b-w11-fault-rescue-build-20261024/`.
The directory records RED controls, agent participation, issue matrix, test logs,
TRX identities, source/binary hashes, review and preservation. It contains
machine-specific execution records and is not product authority.

Risk: a cross-service permission read is not an atomic fence against Trip
revocation. Production replacement admission remains disabled until an approved
A-owned durable authorization contract exists. Rollback: leave publication
disabled and use the unchanged W10 checkpoint; preserve durable evidence if a
forward Matching migration has been applied.
