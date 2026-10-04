# B-W02-05 — MatchingRound Identity (DRAFT)

> **Status:** DRAFT. **Parents:** `01 §3.4`, RHI-009/010.

## Fields

`tripId, matchingRound, inputMessageId (logical input identity), status, currentStage (S0|S1|S2), rankingConfigVersion, cancelRequested?, selectedDriverId?, reservationId?, resultIdentity?, version/timestamps`.

## Status

`PROCESSING | RESERVED | NO_DRIVER | CANCELLED | FAILED`. Terminal never returns to PROCESSING.

## Uniqueness

* One logical round per `(tripId, matchingRound)`.
* One logical processing result per input identity — duplicate `RideRequested` with same input identity loads existing round, never recomputes contradictory terminal outcome.
* Trip accepts result only for current `matchingRound` in a permitting state; late old round ignored.
