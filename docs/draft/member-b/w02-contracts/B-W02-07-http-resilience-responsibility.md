# B-W02-07 — HTTP Resilience Responsibility (DRAFT)

> **Status:** DRAFT. **Parents:** `01 §8.4`, `02` HTTP resilience, `05B` W2/W7/W12. Tooling refs only, semantics owned by 00–04.

## Responsibility split (Matching → Driver)

* Attempt timeout: bounds one `ReserveDriver` call; on expiry caller state = UNKNOWN, never FAILED.
* Total timeout: bounds whole reconcile window; expiry → visible terminal/error, never silent drop, never auto-advance.
* Retry owner: workflow owns business progression; transport owns delivery retry only. No broker × HTTP × workflow multiplication.
* Same-identity retry allowed only for transient-before-effect; UNKNOWN path reuses SAME `reservationId` via reconcile, never new ID.
* Circuit breaker protects resources; it proves nothing about previous side effect.
* Hedging (parallel duplicate reserve for speed) is FORBIDDEN on side-effecting reserve/release.
* Reconciliation path is mandatory: `QueryReservationOutcome` same identity until conclusive or bounded policy exhausts to review.

## Config

Values (timeouts, breaker thresholds) are measured later (W12), not guessed here. This file freezes responsibility, not numbers.
