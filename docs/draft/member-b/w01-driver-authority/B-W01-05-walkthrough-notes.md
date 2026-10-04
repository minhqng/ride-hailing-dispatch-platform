# B-W01-05 — Authority Walkthrough Notes (DRAFT)

> **Status:** DRAFT template + initial questions. Fill after sync.
> **Blocker template source:** `05B §25`.

## To A (Trip/assignment)

* Q: What makes an assignment "current"? (`tripId, matchingRound, driverId, reservationId`?)
* Q: How does Trip reject a stale round result?
* Expected: Trip stores exact Driver + reservation; accepts result only for current `matchingRound` (RHI-010); terminal never regresses (RHI-004).

## To C (Payment/MQ/retry)

* Q: Which retries may happen outside Matching (broker, HTTP client, workflow)?
* Q: How could retry multiplication occur (broker × HTTP × workflow)?
* Expected: one retry owner per boundary; side-effecting reserve reuses same `reservationId`; no hedging on reserve (`01 §8.4`).

## To D (Driver Android/location)

* Q: Which Driver Android states need canonical backend fields (online status, authoritative state, location accept/reject, recovery guidance)?
* Expected: local FGS ≠ AVAILABLE; map marker ≠ assignment; server owns expiry; recovery = refetch canonical Driver/Trip.

## Log

| Date | With | Observed | Expected | Decision / owner | Deadline | Gate impact |
|---|---|---|---|---|---|---|
| — | A | — | — | — | — | G0 contract freeze |
| — | C | — | — | — | — | G0 retry ownership |
| — | D | — | — | — | — | W4 online/location integration |
