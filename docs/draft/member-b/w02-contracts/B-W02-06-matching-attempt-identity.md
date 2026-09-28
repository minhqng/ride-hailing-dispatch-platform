# B-W02-06 — MatchingAttempt Identity (DRAFT)

> **Status:** DRAFT. **Parents:** `01 §3.6–3.7`, RHI-008/013/014/017.

## Fields

`tripId, matchingRound, stageNo, ordinal, driverId, reservationId (one stable ID per attempt), score snapshot/explanation, state, lastOutcome/error class`.

## States

`READY | IN_FLIGHT | UNKNOWN | REJECTED | RESERVED`.

* Persist `IN_FLIGHT + reservationId` before the network call.
* TIMEOUT → `UNKNOWN` (same `reservationId`), block next candidate/stage.
* `REJECTED` = conclusive non-winning (conflict/ineligible). Same round MUST NOT retry conclusively rejected candidate under fresh identity.
* `RESERVED` = this attempt won.

## Stage gate

Stage advances only when all persisted attempts in current stage are conclusive (no `IN_FLIGHT`/`UNKNOWN`). S0→S1→S2 monotonic, no skip/back.
