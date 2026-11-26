# B-W12-08 Core Gate Assessment (B-owned scope)

This is a B-owned technical assessment, not team acceptance and not a
substitute for independent review. No remote CI was executed (billing waiver
recorded separately).

| Gate item | Assessment | Evidence |
|---|---|---|
| RHI-001 — at most one active reservation/trip per Driver | GREEN (B scope) | `GoOfflineReserveRaceTests.TrueRace_ExactlyOneWinner_LegalLoser`, `ReserveDriverConcurrencyTests`, `ReservationAtomicityTests`, `DriverTelemetryTests.Confirmed_reservation_increments_success_only` (real PostgreSQL) |
| RHI-002 — only legal transitions; only eligible AVAILABLE can be reserved | GREEN | Driver FSM/domain tests, `ReserveDriverDomainTests`, `DriverFsmTests`, `GoOfflineFenceAdvanceTests` |
| RHI-005 — release fenced by exact current `tripId + reservationId` | GREEN | `ReleaseConcurrencyTests.AbaStaleRelease_NeverFreesNewerReservation`, `DriverReleaseDomainTests.ReleaseExact_StaleReservation_NeverFreesCurrent`, `DriverTelemetryTests.Stale_release_rejection_is_not_counted_as_success` |
| RHI-007 — discovery/ranking derived; assignment through Driver authority | GREEN | `DiscoveryRedisTests`, `ProgressiveMatchingTests`, `MatchingReservationExecutionService` writes only Matching; Driver HTTP authority only |
| RHI-008 — IN_FLIGHT/UNKNOWN must reconcile the same reservation before another candidate | GREEN | `ReservationReconciliationTests` timeout/lost-response/concurrent reconciliation; `CircuitOpenReply_StaysUnknownWithSameIdentity...` |
| RHI-011/012 — older Driver version/location cannot overwrite newer projection | GREEN | `DriverProjectionReorderTests` (fixed seeds), `ProjectionGuardTests`, `StaleRedisProofTests` |
| RHI-013/014/015 — monotonic S0→S1→S2, conclusive advancement, deterministic ranking | GREEN | `ProgressiveMatchingTests`, `ProgressiveLedgerValidator` tests, `RankerTests`, `MatchingRoundSnapshotTests` |
| RHI-027/028 — no replacement before conclusive cleanup; late old evidence cannot advance | GREEN | `RideRescueHarnessTests` replacement/cleanup/late-evidence tests, `RescueMatchingTests`, `ReservationLoserLivenessTests` |
| No direct Matching write to Driver DB | GREEN | Matching has no Driver connection string; `DriverApiClient` shell + authenticated HTTP authority; architecture guard tests (`ProductionConstructorsCannotReceiveFaultCallbacks`, boundary tests) |
| No Redis authority shortcut | GREEN | `CandidateDiscoveryAdapter` is advisory; `ReserveDriverService` revalidates the Driver row and identity; `R5_...`/`B2_...` discovery tests |
| No HIGH/CRITICAL B-owned defect in this checkpoint | No open defect identified | Full affected suites pass (Driver 375, Matching 358, Integration 170); independent human review still pending |

## Recorded verdicts

```text
B_W12_CORE: GREEN
TEAM_G1: NOT_PROVEN
W12_PICKUP: TEAM_DEPENDENCY
```

## Explicit non-claims

- `TEAM_G1` is not GREEN. The canonical G1 lifecycle condition requires a real
  server-owned PickupChallenge, positive Start→IN_PROGRESS→Complete and a real
  two-device execution. Those are A/C/D/team acceptance items.
- `REAL_TWO_DEVICE` remains `NOT_RUN`.
- No production relay activation, deployment or credential provisioning is
  claimed.
- This audit does not self-approve the work; a fresh independent review is the
  required next step.
