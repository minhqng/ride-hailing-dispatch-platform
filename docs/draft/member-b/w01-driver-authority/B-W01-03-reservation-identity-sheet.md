# B-W01-03 — Reservation Identity Sheet (DRAFT)

> **Status:** DRAFT for review.
> **Parents:** `docs/01-trip-matching-safety-contract.md` (§1.2–1.4, §6.3–6.4, §8.4).

## Definitions

| Identity | Scope | Reused on retry? | Purpose |
|---|---|---|---|
| `driverId` | Driver aggregate | n/a | actor/resource |
| `tripId` | one logical ride | yes | stable ride identity; Rescue keeps same `tripId` |
| `matchingRound` | one allocation round for a Trip | same round only | distinguishes replacement/rematch epochs; Rescue increments only after old cleanup conclusive |
| `reservationId` | one Driver reservation attempt | **yes for same attempt** | fencing + UNKNOWN reconciliation; one attempt = one stable ID |
| `expectedVersion` | one aggregate state revision | no (guard value, not identity) | OCC guard; `affected_rows=1` won, `=0` conflict/stale |

## Rules

1. Retrying `ReserveDriver` for the same logical attempt MUST reuse the same `reservationId` (`01 §1.3.2`).
2. A new `reservationId` means a new logical attempt, not "HTTP retry #2" (`01 §1.3.3`).
3. `correlationId` MUST NOT substitute for `tripId`/`reservationId`/`messageId`/`operationKey`.
4. TIMEOUT ≠ FAILED. Timeout = UNKNOWN until `QueryReservationOutcome(tripId, driverId, reservationId)` reconciles the SAME reservation (`01 §6.4`).
5. Release/compensation MUST carry exact `tripId + reservationId`; stale cleanup is no-op (`RHI-005`).
6. One retry owner per boundary: transport owns delivery retry; workflow owns business reconcile; side-effecting retry reuses stable identity (`01 §8.4`).

## Why `reservationId` besides `tripId`?

* One Trip → many rounds → many attempts → many drivers. `tripId` alone cannot fence which attempt owns the Driver.
* UNKNOWN handling needs to ask "what happened to R?" not "may I try a new driver?".
* Stale release needs to distinguish RA (old) from RB (current) on the same Driver.
