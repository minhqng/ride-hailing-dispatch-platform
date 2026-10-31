# B-W12-04/05 Resilience Configuration and Measurements

## Inspected pipeline (pre-existing values retained)

| Element | Current value | Owner / file | Decision |
|---|---|---|---|
| HTTP attempt timeout | 5 s `HttpClient.Timeout` | `Security/AuthorityHttpClient.cs` | Retained. No measured evidence in this checkpoint shows it is wrong; W13 establishes the real latency baseline. No `Polly` or automatic HTTP retry handler exists. |
| Authority call budget | 5 s linked CTS, also covers candidate-start permission | `MatchingReservationExecutionService.AuthorityBudget` | Retained. A timeout is classified `UNKNOWN` (remote effect unknown), never a rejection. |
| Pass budget | 30 s | `MatchingOrdinaryOptions.PassBudgetSeconds` (validated 1–300) | Retained. |
| Poll / batch / starts | 1000 ms / 20 / 20 | `MatchingOrdinaryOptions` | Retained. |
| Retry owner | reconciliation only | `MatchingReservationExecutionService.ReconcileAsync` | Retained. Only one same-identity retry per reconciliation invocation, and only when the query is `NotObserved`, the gate is still permitted and cancellation was not requested. |
| Reservation command idempotency | exact `(driverId, tripId, reservationId)` replay | Driver `ReserveDriverService` / `ReleaseDriverService` | Retained. A duplicate request converges to `ReplaySuccess`/`ReplayAlreadyReleased`; it never inserts a second reservation. |
| Broker redelivery | at-least-once intake with durable receipts; terminal facts via outbox | Matching intake/outbox | Retained. Broker redelivery cannot trigger a new reservation identity; the attempt ledger fences duplicates. |
| HTTP replay | authenticated Driver reserve/release | Driver runtime endpoints | Retained. Replay is identity-bound and does not increment versions. |
| Circuit breaker | new: 5 consecutive dependency failures → open 10 s; one half-open probe | `Matching/Infrastructure/DriverAuthorityCircuitBreaker.cs` | Added. Its only effect is fail-fast; it cannot report success. |

The settings above were not changed to manufacture an implementation diff.
The measured baseline available at this checkpoint is the deterministic test
evidence below; production latency thresholds are established in W13 against
the same code.

## Circuit breaker semantics (B-W12-04)

- Counted failures: transport exception, timeout, malformed reply, HTTP 401/403
  or 5xx. Business replies (typed 200/400/404) mark the dependency reachable
  and never open the circuit.
- Open: `ReserveAsync`/`QueryAsync` return `DependencyUnavailable(
  "degraded:driver-authority-circuit-open")` **without performing HTTP**. Matching
  finalizes the attempt as `UNKNOWN` and blocks the next candidate.
- Half-open: exactly one probe is admitted; concurrent callers receive
  `circuit-half-open-busy`. Probe success closes the circuit; probe failure
  restarts the cooldown. Caller cancellation clears the probe without judging
  the dependency.
- Fail-closed: an open circuit cannot produce `Reserved`, `ReplaySuccess`, a
  fresh `ReservationId`, a new attempt or a rejection.

## B-W12-05 invariants and evidence

```text
One logical reservation attempt → one stable reservation identity
Retry → same logical operation identity
Timeout/uncertain response → UNKNOWN until authoritative reconciliation
Different candidate → only after the current attempt is conclusively terminal
Circuit open → no fictional reservation success
No hedging
No overlapping independent retry owners
```

| Fault scenario | Test evidence | Durable assertion |
|---|---|---|
| HTTP timeout before/after Driver commit | `ReservationReconciliationTests.CommitThenLostResponse_DurableR1BlocksD2_AndSameR1Reconciles`; `DependencyOrTimeout_PreservesUnknownAndBlocksNext(timeout: true)` | attempt `UNKNOWN`, next attempt blocked, exact `R1` reconciled |
| Connection reset / dependency unavailable | `DependencyOrTimeout...` (`timeout: false`); `ProductionDependenciesFailClosed_RegardlessOfDriverUrl` | `UNKNOWN`, no success fabricated |
| Duplicate request | `ReserveDriverLockWaitTests.LoserWithSameReservation_SeesPostCommitRowAsReplay`; Driver telemetry replay test | one history row, replay label, no new version |
| Concurrent same-operation requests | `ConcurrentNotObservedReconcilersRetrySameIdentityWithOneDriverEffect`; `ConcurrentReconcilers_ConvergeUnderRoundLock` | one Driver effect under the same identity |
| Circuit open | `CircuitOpenReply_StaysUnknownWithSameIdentity_AndRetryNeverMintsANewReservation` (real Driver+Matching PostgreSQL); `DriverAuthorityCircuitBreakerTests.Open_circuit_fails_fast_without_a_driver_call` | `UNKNOWN`, zero Driver history, one reservation after same-identity retry |
| Service restart during UNKNOWN | `MatchingAttemptClaimTests.Restart_WithUnknown_PreservesStateAndIdentity_X3`; `RepeatedInvocations_PreserveExactIdentityAndBoundCounts` | same attempt identity after new service instance |
| Delayed old round result | `RescueMatchingTests` supersede/round fencing tests; `ProgressiveMatchingTests.RematchSupersedesAPriorRoundWhenReleaseBeatsItsLocalReservedCommit` | old round cannot advance a newer round |
| Rescue replacement after exact cleanup | `RideRescueHarnessTests.SimulatedTrip_ReleaseCommitResponseLost_BlocksReplacementUntilExactReconciliation_ThenReservesSameTrip`; `...InconclusiveOrWrongCleanupCannotAdmitReplacement` | replacement only after conclusive cleanup |
| Re-entry after cancellation | `MatchingCancellationProductionTests`; `ProgressiveMatchingTests` rematch/intake tests | exact released attempt required; no terminal reopen |
| Cross-service DB write | All Matching authority paths call Driver HTTP; no Driver connection string exists in Matching. `ProductionConstructorsCannotReceiveFaultCallbacks`/architecture guards. | no cross-service write |
| Redis authority | W5/W7/W11 discovery tests (`R5_NonAvailable_StaleProjectionMember_ExcludedByComputation`, `B2_StaleNearSaturation_FreshFartherStillDiscovered`) | Redis only narrows candidates; Driver decides |

## Measurements recorded in this checkpoint

- `DriverAuthorityCircuitBreakerTests`: 3/3 passed in 48 ms total (vstest);
  the open-circuit call is an in-process rejection, so it is not network-bound.
- `StalledAuthority_DoesNotHoldMatchingTransactionConnectionOrRoundLock`: a
  stalled authority does not hold a Matching transaction connection/round lock.
- Full affected suites: Driver 375/375, Matching 358/358,
  DriverMatching.Integration 170/170 (real PostgreSQL, Redis, RabbitMQ where
  required by the scenario).
- k6/arrival-rate latency thresholds are **not** claimed here; W13 measures
  them against this identical source. No production SLO is invented.
