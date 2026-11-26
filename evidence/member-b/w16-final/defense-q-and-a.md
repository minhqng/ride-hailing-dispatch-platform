# Member B oral defense — 25 questions

Answers are tied to the actual W14/W15 code and executed evidence. The agent
prepared this pack; a human oral rehearsal is a separate, still-pending step.

## 1. Why is Redis not authoritative?

Redis holds a derived GEO/projection of Driver location and availability, built
from Driver authority outputs. Reservation correctness is decided by the
PostgreSQL Driver row (`status`, `version`, `reservation_id`,
`reserved_trip_id`), and Matching persists its own attempt ledger. Redis can be
stale, rebuilt, or unavailable without changing who owns a reservation.

## 2. Why can Redis be stale safely?

Because discovery is advisory and every candidate is revalidated against Driver
authority at reserve time. A stale marker can cause an extra attempt or a
missed nearby driver (efficiency), but the guarded PostgreSQL update with the
locked row/version decides the winner (safety).

## 3. What serializes Driver reservation?

A `READ COMMITTED` transaction with a row-level `SELECT ... FOR UPDATE` on the
Driver row (plus a reservation-identity advisory lock), flowing into a guarded
`UPDATE ... WHERE status='AVAILABLE' AND version=$expected`, with an
`affected == 1` assertion. Matching's per-round row lock and partial-unique
claim index serialize matching attempts separately.

## 4. Why can SELECT-then-UPDATE fail?

Without a row lock/version predicate, two callers can read the same AVAILABLE
row and version, then both write; the later write overwrites the earlier
reservation, leaving the Driver assigned to one trip while another trip's
attempt believes it won, or leaving two active histories. Checks in application
memory do not serialize concurrent transactions.

## 5. What does `affected_rows = 0` mean?

The guarded write's preconditions did not hold. Because the row lock should make
that impossible during a valid reserve/release, the service treats it as a loud
invariant violation, not a normal conflict. Normal conflicts are detected on
the locked row and returned as typed outcomes before the update.

## 6. Why not Redlock for final assignment?

Redlock is a distributed lock with lease/clock assumptions; it cannot provide
the durable, inspectable authority and history that PostgreSQL provides. The
correctness mechanism here is the authoritative row plus its guard and
transaction, which survives process crashes and is auditable. Redis locks would
add a second failure domain without replacing the database decision.

## 7. What is `reservationId`?

A Driver-owned immutable UUID that identifies one logical reservation attempt
for `(TripId, MatchingRound, attempt ordinal, DriverId)`. It is generated when
the attempt identity is minted, persisted in `matching_attempts` and in
`driver_reservation_history`, and used for exact release/reconciliation. It is
not reused for a different Driver or logical attempt.

## 8. Why reuse it after timeout?

The timeout means the response was lost, not that the Driver rejected the
request; the Driver may already have committed that reservation. Reusing the
original `reservationId` lets reconciliation query/retry the same operation and
converge to the truth. Minting a new one could double-reserve the Driver or
orphan a committed reservation.

## 9. When can Matching try another Driver?

Only after the current attempt is conclusively resolved: a definitive rejection
(or exact historical release evidence), no in-flight/unknown/reserved attempt,
predecessors rejected, and the round/stage still eligible. While any attempt is
UNKNOWN, the next candidate is blocked.

## 10. Why persist MatchingAttempt before the network call?

So a crash or lost reply leaves a durable identity to reconcile. The claim
transaction records `IN_FLIGHT`, DriverId, ReservationId and
observed driver version before the HTTP reserve; the response can then be
classified and finalized against that exact row.

## 11. Why persist the stage snapshot?

It freezes the candidate order and determinants (distance, observed version,
captured-at, policy, dense ordinals) that produced the attempt ledger. Replays
and audits use the same evidence; recomputation with changed Redis/policy can
never rewrite history. The snapshot is evidence only, not reservation
authority.

## 12. Why is stage monotonic?

A stage may only open at `CurrentStage + 1` under the round-row lock; equal or
lower stages are replays, higher skips are rejected. This prevents a late or
duplicated worker from reopening/overwriting an earlier stage or skipping
directly to a farther stage with different eligibility results.

## 13. Why does UNKNOWN block stage advancement?

The missing outcome may be a committed reservation. Advancing or trying the
next candidate could create a second active reservation or hide the first. The
attempt ledger gates both successor ordinals and the next stage until the exact
identity is reconciled.

## 14. Why can stale location hurt efficiency but not safety?

A stale marker may omit a driver or rank a farther one, increasing attempts or
distance. It cannot change the reservation decision: the Driver row's
status/version and the attempt's exact identity are authoritative, and the
reserve call revalidates them transactionally.

## 15. Why tie-break deterministically?

Distance ties must not depend on Redis enumeration, dictionary order, culture
or scheduling. Ranking v1 uses distance ascending, then `DriverId` ordinal
comparison, producing the same order for the same eligible set and policy
(RHI-015) and making tests/replays meaningful.

## 16. What does Progressive Matching improve in this course?

It provides a deterministic, staged widening policy (S0→S1→S2) with frozen
snapshots, attempt budgets and safe unresolved gating, so searches can expand
predictably without sacrificing reservation safety. The equal-budget experiment
shows no universal improvement over nearest-only; it is a course-scale
explainable policy, not production SOTA dispatch.

## 17. Why not ML/RL?

The project scope is correctness, determinism and explainability at course
scale. ML/RL would add training data, non-determinism, evaluation ambiguity and
unproven safety under the same invariants; no such claim is made. H3/Kafka/
large architecture changes are explicitly out of scope.

## 18. What is conflict vs error?

A conflict is expected control flow: another caller won or the version/status
changed, and the loser gets a typed rejection. An error is an unexpected
failure (transport, invariant violation, corruption). Latency/error rates that
count conflicts as errors would misrepresent correctness.

## 19. Why use an open arrival rate?

An open model (`constant-arrival-rate`) keeps offered load independent of
response time. A closed model couples throughput to completion, so a slowing
system would reduce the offer and hide saturation. The open model lets us
separate configured load, achieved load and latency.

## 20. What are `dropped_iterations`?

Iterations k6 could not start because the generator could not sustain the
configured rate (e.g., resource limits). They mean the achieved offer is below
the target and must be reported; they are not service successes or failures.

## 21. Why use 3–5 runs?

Single runs are sensitive to JIT/warmup, host scheduling and container startup.
Three runs expose dispersion; the retained warmup run and post-baseline
confirmation show stability. Percentiles and claims are reported with
repetition counts and limitations, not as universal constants.

## 22. What does E01 prove and not prove?

It proves that with one AVAILABLE Driver and N simultaneous reserves, exactly
one caller wins, N−1 receive typed conflicts, and durable state has one active
reservation/history at every level, on this host/database. It does not prove
fleet-wide throughput, network/gateway behavior, or production SLOs.

## 23. How does Ride Rescue interact with reservation fencing?

Rescue/replacement creates a new round only after the superseded attempt has
exact authoritative cleanup evidence; intake also requires Trip authority
permission. Old results carry the old identity and cannot advance the new
round; a stale release cannot release the newer reservation.

## 24. Why must old cleanup finish before replacement round?

Otherwise the old reservation could still be active/unknown while the new round
reserves the same or another Driver, creating two authorities or releasing the
wrong reservation. Cleanup-observation plus exact round/reservation binding
make the transition safe.

## 25. Why can an old Driver not act after Rescue?

Trip assignment and Driver reservation are exact-identity fenced. Accept/start/
complete commands carry the reservation/round/version; a command from the
superseded Driver no longer matches the current Trip assignment or Driver
binding, so it is rejected as stale. The UI may still show an old marker, but it
cannot establish authority.
