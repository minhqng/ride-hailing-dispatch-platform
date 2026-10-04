# B-W02-03 — Reservation Result Vocabulary (DRAFT)

> **Status:** DRAFT. **Parents:** `01 §6.3, §8.1–8.3`, RHI-001/008.

## Vocabulary (Driver domain responses + caller-side uncertainty)

| Code | Meaning | Next action |
|---|---|---|
| `SUCCESS_CURRENT` | this call committed RESERVED now | Matching records attempt RESERVED |
| `ALREADY_OWNED_BY_SAME_RESERVATION` | same `driverId+tripId+reservationId` already current | canonical success, no new effect |
| `CONFLICT_NOT_AVAILABLE` | Driver no longer AVAILABLE (offline/reserved/on-trip) | attempt conclusive non-winning, may continue |
| `CONFLICT_OTHER_RESERVATION` | reserved under other trip/token | conclusive, never overwrite |
| `INVALID` | illegal transition/request (e.g. OFFLINE→RESERVED direct) | `DO_NOT_RETRY` until input/state changes |
| `UNKNOWN_AT_CALLER` | timeout/connection loss, remote effect possible but unproven | NOT a Driver response; caller sets attempt UNKNOWN, MUST reconcile same `reservationId`, MUST NOT try next candidate |

## Rules

* TIMEOUT ≠ FAILED. `UNKNOWN_AT_CALLER` → `RECONCILE_EXISTING` (same identity), never new `reservationId`.
* Conflict is expected control flow, not 5xx. Metrics/logs distinguish `reserve_conflict_total` from system errors.
* Error envelope carries stable `code + retryDirective + resourceId + correlationId`; `message` is not parsed as logic.
