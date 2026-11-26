# B-W12-05 Reservation Identity Proof

Harness reused: the W11 `DriverMatching.Integration.ReservationReconciliationFixture`
(two real PostgreSQL containers: Matching and Driver) with the committed Driver
application contract adapter. No parallel fault framework was created.

## New W12 proof: circuit-open is UNKNOWN, retry preserves identity

Test:
`DriverMatching.Integration.ReservationReconciliationTests.CircuitOpenReply_StaysUnknownWithSameIdentity_AndRetryNeverMintsANewReservation`

Steps and assertions:

1. Seed one Matching attempt with `reservationId = R1` and an AVAILABLE Driver
   at version 3.
2. The authority returns exactly the reply the HTTP adapter returns while the
   breaker is open: `DependencyUnavailable("degraded:driver-authority-circuit-open")`.
3. `StartAsync` result is `DependencyUnavailable`; the durable attempt is
   `UNKNOWN` with the same `R1`; the Driver row is still `AVAILABLE`; the Driver
   reservation history is empty.
4. The breaker closes (`ReserveHook = null`) and `ReconcileAsync` runs with
   `retryNotObserved: true`. The real Driver authority commits `R1`.
5. Assertions:
   - the reconciler's query and retry carry the identical `ClaimedAttempt`;
   - `authority.Reserves` contains exactly two executions, both equal to the
     original identity (the failed start and the successful same-identity retry);
   - Matching attempt status is `RESERVED` with `reservationId = R1`;
   - Driver row is `RESERVED` with `reservationId = R1`;
   - exactly one `driver_reservation_history` row exists for the Trip with
     `reservation_id = R1`.

This proves: no new `ReservationId` on retry, no duplicate active reservation,
no fictional success while the circuit is open, and no stale release.

External raw log: `raw/driver-matching-integration.log`.

## Inherited W11 fault proofs (executed in this checkpoint)

The complete suite (170/170) includes, among others:

- `CommitThenLostResponse_DurableR1BlocksD2_AndSameR1Reconciles` — Driver commit
  succeeds, the response is suppressed; the attempt stays `UNKNOWN`; a second
  driver is untouched; reconciliation of `R1` returns `Reserved`; both ledgers
  contain the original `ReservationId` and exactly one Driver history row.
- `DependencyOrTimeout_PreservesUnknownAndBlocksNext` — timeout and dependency
  paths both remain `UNKNOWN` and block the next attempt.
- `ConcurrentNotObservedReconcilersRetrySameIdentityWithOneDriverEffect` and
  `ConcurrentReconcilers_ConvergeUnderRoundLock` — concurrent recovery produces
  one Driver effect under the same identity.
- `RepeatedInvocations_PreserveExactIdentityAndBoundCounts` — repeated
  reconciliation never mints a second identity and never reserves twice.
- `CallerCancellationAfterCommit_PropagatesAndPreservesUncertainty` — caller
  cancellation does not convert a possible commit into a rejection.
- `MatchingCommitAcknowledgementLost_DoesNotClaimRollback_InspectionFindsDurableWinner`
  — a lost Matching commit acknowledgement never claims rollback.
- `GoOfflineVersusExecution_UsesDriverPostgresRowArbitration` — Driver row
  arbitration decides the winner; Matching cannot overwrite Driver state.
- `StalledAuthority_DoesNotHoldMatchingTransactionConnectionOrRoundLock` — no
  transaction/lock is held across authority I/O.

## Structural guarantees

- Matching holds no Driver database connection string and writes no Driver
  table; the only reservation mutation path is the authenticated Driver HTTP
  endpoint, which invokes `ReserveDriverService`.
- Redis is discovery only; `ReserveDriverService` revalidates the current Driver
  row under a PostgreSQL row lock and the exact reservation identity.
- The `UNKNOWN` state and the round lock make a successor candidate
  ineligible until exact reconciliation is conclusive.
- A stale release can only match the exact current `(driverId, tripId,
  reservationId)`; otherwise it returns `StaleReservationConflict` and mutates
  nothing (`AbaStaleRelease_NeverFreesNewerReservation`,
  `ReleaseExact_StaleReservation_NeverFreesCurrent`, and the new
  `Stale_release_rejection_is_not_counted_as_success` metric test).

## Reproduction

```bash
docker run --rm \
  -v D:/ride-hailing-b-w12-observability:/src \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -w /src/backend \
  -e TESTCONTAINERS_RYUK_DISABLED=true \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal \
  mcr.microsoft.com/dotnet/sdk:10.0.402 \
  dotnet vstest tests/DriverMatching.Integration/bin/Release/net10.0/DriverMatching.Integration.dll \
  --TestCaseFilter:"FullyQualifiedName~ReservationReconciliationTests"
```

Result: all `ReservationReconciliationTests` passed (included in the 170/170
full integration run; raw log in `raw/driver-matching-integration.log`).
