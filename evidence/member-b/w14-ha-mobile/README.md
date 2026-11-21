# B-W14 — RabbitMQ failure validation support + Mobile Matching hardening

Branch: `feature/B-W14-broker-ha-mobile-hardening`
Worktree: `D:/ride-hailing-b-w14`
Parent/baseline: `8d4f596e8882d30ab74872b694b61b79e4b31803`
(tree `2a7c3eb9ef873200e43d1c0984d5c33a2b81d741`), the reviewed PR #101 head.
PR #101 is still **OPEN and unmerged**; this checkpoint is stacked on that
reviewed dependency and must not be replayed onto `main` independently. Remote
`main` remains `f32aa6b14c441650242d603b039bf1f096861bd8`.

No remote Git mutation occurred. All commits are local.

## Status

```text
B_W14_SOURCE: READY
B_W14_REAL_HA_GATE: BLOCKED_BY_C_TOPOLOGY
B_W14_03_BACKLOG: PASS
B_W14_04_IDENTITY (single-node/transport): PASS
B_W14_MOBILE_CONTRACT_REVIEW: PASS (A/D reviews pending)
B_W14_MOBILE_JVM_REGRESSION: PASS (643 tests)
B_W14_DEVICE_E2E: NOT_RUN
B_W14_M06_P1: NOT_APPLICABLE
```

The canonical 3-node quorum campaign was not executed: no C topology,
credentials, authorization or C W14 evidence exists. B prepared the bounded
workload/audit harness, ran truthful single-node broker-failure experiments,
and preserved the blocked gate rather than overclaiming.

## Source delta (W14)

1. `backend/tests/DriverMatching.Integration/MatchingBrokerRedeliveryTests.cs`
   — real PostgreSQL + RabbitMQ consumer restart before ACK; redelivery replay
   keeps one receipt/input/round and mints no reservation identity.
2. `OrdinaryMatchingProductionTests.cs` — monitoring/management helpers and the
   full-path test that republishes the exact committed `RideRequested` body
   after `DRIVER_RESERVED` and asserts one round/attempt/`ReservationId`.
3. `scripts/test/w14-broker-failure.py` — bounded harness: single-node broker
   restart, consumer absence, durable audit, read-only cluster-info mode.

No production Driver/Matching behavior changed in W14.

## Evidence map

| File | Contents |
|---|---|
| `task-matrix.md` | 10-task status and acceptance matrix |
| `cluster-topology.md` | Current topology, C prerequisites, exact 3-node commands, audit SQL |
| `node-loss-experiment.md` | Canonical campaign status + single-node outage results |
| `reconnect-redelivery.md` | Reconnect design and real redelivery proofs |
| `reservation-identity-audit.md` | Fault-window matrix and 6/6 executed identity tests |
| `backlog-recovery.md` | Consumer absence vs broker restart vs quorum; accounting limits |
| `mobile-contract-review.md` | M01–M05 with code evidence and A/D handoffs |
| `regression-summary.md` | Build, backend test, Android JVM commands/totals |
| `limitations.md` | Explicit scope, environment and evidence limits |
| `raw-results/run1/` | Broker JSON records, identity log/TRX, Android XML archive |
| `evidence-manifest.json` | Artifact sizes and SHA-256 |

## Reproduction

```bash
# Backend release build
cd backend
dotnet build RideHailing.Backend.slnx -c Release --no-incremental -m:1

# Matching image for the harness
docker build -f backend/Dockerfile \
  --build-arg PROJECT_PATH=src/Services/Matching \
  --build-arg ASSEMBLY_NAME=Matching \
  -t b-w14-matching:w14-8d4f596 .

# Single-node broker outage (B-local only; not quorum)
MATCHING_IMAGE=b-w14-matching:w14-8d4f596 RUN_ID=run1 \
  python scripts/test/w14-broker-failure.py --mode broker-restart --batch 400 --outage-seconds 8

# Consumer absence / backlog accounting
MATCHING_IMAGE=b-w14-matching:w14-8d4f596 RUN_ID=run1 \
  python scripts/test/w14-broker-failure.py --mode consumer-absence

# Identity/reconciliation tests (see regression-summary.md for the full filter)
cd backend && TESTCONTAINERS_RYUK_DISABLED=true dotnet test \
  tests/DriverMatching.Integration/DriverMatching.Integration.csproj -c Release \
  --filter "FullyQualifiedName~MatchingBrokerRedeliveryTests|FullyQualifiedName~Replayed_ride_requested_after_reservation|FullyQualifiedName~CommitThenLostResponse|FullyQualifiedName~CircuitOpenReply|FullyQualifiedName~OldNotObserved"
```

The harness removes its containers/network unless `KEEP=1`. It never targets
production.

## Boundaries

- No 3-node quorum/HA claim; PostgreSQL and Redis remain failure domains.
- No exactly-once claim; at-least-once plus durable idempotency.
- No device/API 36 execution, no A/C/D approval, no release tag, no
  production relay activation.
- `remote CI = WAIVED_DUE_TO_BILLING`; local real-infrastructure evidence is the
  required gate.

## Post-review correction

F-01/F-02 corrections are recorded in
`../w14-w16-review-correction/README.md`. The historical W14 manifest remains
bound to the original checkpoint; the correction manifest is canonical for the
corrected report bytes. Original raw JSON/TRX were not modified.
