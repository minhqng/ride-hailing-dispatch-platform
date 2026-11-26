# B-W12 Task Matrix

Baseline: `origin/main` = `f32aa6b14c441650242d603b039bf1f096861bd8`, tree
`9f22c1a44f93c88e1dfc4bd755be74ee2a53188d` (matches the session directive).

Status vocabulary: `PASS` means implemented and executed in this checkpoint,
not that a remote CI or a human review passed. `TEAM_DEPENDENCY` means the
B-owned part exists and the remaining acceptance is owned by another member.

| Task | Deliverable | Status | Evidence |
|---|---|---|---|
| B-W12-01 | Driver spans/structured logs on the real reserve/release/query paths | PASS | `DriverTelemetry`, wrappers in `ReserveDriverService`/`ReleaseDriverService`/`QueryReservationOutcomeService`, `Driver.Tests.DriverTelemetryTests` 5/5 |
| B-W12-02 | Matching spans/logs across stage, attempt, reconciliation and Redis discovery | PASS | `MatchingTelemetry`, `MatchingWorkflowRunner`, `MatchingReservationExecutionService`, `ProgressiveMatchingService`, `CandidateDiscoveryAdapter`; `Matching.Tests.MatchingTelemetryTests` 3/3 |
| B-W12-03 | Canonical metric families, bounded labels, units | PASS | `metrics-and-traces.md`; meter-listener tests in both suites |
| B-W12-04 | Matching→Driver resilience review/tuning | PASS | `resilience-config-and-measurements.md`; bounded circuit breaker + 3/3 tests; existing 5 s attempt budget and single retry owner retained |
| B-W12-05 | Reservation identity preserved across faults | PASS | `reservation-identity-proof.md`; `CircuitOpenReply_StaysUnknownWithSameIdentity_AndRetryNeverMintsANewReservation` (real Driver/Matching PostgreSQL), plus existing W11 lost-response/timeout/concurrency proofs |
| B-W12-06 | Full B regression | PASS | `regression-summary.md`: Driver 375/375, Matching 358/358, DriverMatching.Integration 170/170 (real PostgreSQL, Redis, RabbitMQ where the suite requires them) |
| B-W12-07 | Core evidence audit | PASS | `core-gate-audit.md` |
| B-W12-M01 | Mobile matching diagnostics | PASS (backend contract) / screen `TEAM_DEPENDENCY` | `mobile-diagnostics-handoff.md`; read-only `MatchingRecoveryDiagnostics.InspectDetailedAsync` and Development-only `GET /dev/matching/diagnostics/{tripId}/{round}`. D owns the Rider/Driver screen; no Android production code was changed. |
| B-W12-M02 | PickupChallenge stale-assignment review | `TEAM_DEPENDENCY` | `pickup-challenge-review.md`: `B_W12_PICKUP_REVIEW: BLOCKED_BY_A_C_IMPLEMENTATION`. Current StartTrip remains fail-closed `412 PICKUP_VERIFICATION_REQUIRED`; no PIN service was added inside B. |
| B-W12-08 | B-owned Core Gate assessment | PASS (B scope) | `core-gate-audit.md`: `B_W12_CORE: GREEN`, `TEAM_G1: NOT_PROVEN`, `W12_PICKUP: TEAM_DEPENDENCY` |

## Acceptance matrix (B-owned)

```text
W12_DRIVER_TELEMETRY: PASS
W12_MATCHING_TELEMETRY: PASS
W12_METRICS: PASS
W12_RESILIENCE: PASS
W12_IDENTITY_PROOF: PASS
W12_B_REGRESSION: PASS
W12_MOBILE_DIAGNOSTICS: TEAM_DEPENDENCY
W12_PICKUP_REVIEW: TEAM_DEPENDENCY
W12_B_CORE_GATE: GREEN
TEAM_G1: NOT_PROVEN
```

`TEAM_G1` is not claimed: the canonical W12 exit additionally requires a real
current PickupChallenge verification, positive Start→Complete and an actual
two-device execution, all owned by A/C/D/team acceptance.

## Deliberately unchanged behavior

- Trip owns Trip lifecycle/current assignment; Driver owns reservation state;
  Matching owns rounds/attempts; Redis remains a derived projection.
- No Matching write to the Driver database; Matching only calls the
  authenticated Driver HTTP authority.
- A `DependencyUnavailable`/timeout/circuit-open reserve outcome remains
  `UNKNOWN` until exact reconciliation; it is never converted to success.
- The existing reconciliation path is the only retry owner and reuses the exact
  attempt identity (`tripId`, `matchingRound`, `ordinal`, `driverId`,
  `reservationId`, `observedDriverVersion`).
