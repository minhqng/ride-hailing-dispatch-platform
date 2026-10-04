# B-W02-04 — Reconciliation Query/Result (DRAFT)

> **Status:** DRAFT. **Parents:** `01 §6.4`, RHI-008, RHL-001.

## Question

"What happened to reservation attempt R?" — not "may I try a new Driver?".

## Operation (conceptual)

`QueryReservationOutcome(tripId, driverId, reservationId)` — same identity as the UNKNOWN attempt. Idempotent read, no side effect, reusable until conclusive.

## Results

| Result | Meaning | Matching action |
|---|---|---|
| `OWNED_BY_THIS_RESERVATION` | R committed and still current | attempt → RESERVED, round may conclude |
| `NOT_COMMITTED / AVAILABLE` | R definitively absent under contract | attempt conclusive non-winning, may continue |
| `RESERVED_BY_OTHER` | Driver held by other trip/token | conclusive, continue |
| `OFFLINE` | Driver offline | conclusive, continue |
| `ON_TRIP` | Driver on trip | conclusive, continue |
| `NOT_FOUND` | driver/attempt unknown | treat per policy as conclusive or visible FAILED, never silent |
| `STILL_UNKNOWN` | dependency unavailable | remain UNKNOWN, retry reconcile with backoff, still block next candidate/stage |

Only a conclusive row allows Matching to advance. `STILL_UNKNOWN` keeps round visible (liveness RHL-001) without violating safety.
