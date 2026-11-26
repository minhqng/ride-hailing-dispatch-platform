# B-W12-M01 Mobile Matching Diagnostics — Handoff

## What B delivered

A read-only diagnostic contract over the durable Matching ledger:

- `MatchingRecoveryDiagnostics.InspectDetailedAsync(tripId, matchingRound)`
  returns stage, round status, cancellation, local supersession, UNKNOWN status,
  attempt count and per-attempt reconciliation classification.
- Development-only route:
  `GET /dev/matching/diagnostics/{tripId:guid}/{round:int}` on the Matching host.
  It requires `ConnectionStrings:MatchingDatabase` and is mapped only when
  `ASPNETCORE_ENVIRONMENT=Development`. It is not a production API and grants no
  assignment authority.

## Contract (camelCase JSON)

```json
{
  "tripId": "2b0c4a9d-7a0f-4e2c-9b6d-0a1f9c3d5e70",
  "matchingRound": 0,
  "stage": 0,
  "roundStatus": "PROCESSING",
  "cancelRequested": false,
  "locallySuperseded": false,
  "unknownOutcome": true,
  "candidateAttempts": 2,
  "attempts": [
    { "ordinal": 0, "stageNo": 0, "status": "REJECTED", "reconciliation": "conclusive-rejection" },
    { "ordinal": 1, "stageNo": 0, "status": "UNKNOWN", "reconciliation": "required" }
  ],
  "authority": "matching-local-read-only"
}
```

Field meanings:

- `stage`: current progressive stage (`-1` accepted, `0..2` S0..S2).
- `roundStatus`: durable Matching round status (`PROCESSING`, `RESERVED`,
  `NO_DRIVER`, `CANCELLED`).
- `unknownOutcome`: any attempt is `IN_FLIGHT`/`UNKNOWN` and requires exact
  reconciliation before progress.
- `reconciliation`: `required`, `not-claimed`, `conclusive-success`,
  `conclusive-rejection` or `unknown-state`.
- `authority`: constant marker proving this is not a source of Trip/Rider/
  Driver assignment truth.
- No coordinates, tokens or raw payloads are returned. `driverId` is
  deliberately omitted from the contract.

## Ownership boundary and D handoff

- Rider/Driver screens are D-owned. B did **not** modify Android source,
  navigation, layout or a second Driver state machine.
- Suggested D integration (minimal): add a debug-only settings entry that calls
  the Development route through an approved Gateway/development proxy and
  renders stage, attempt list and UNKNOWN/reconciliation status. Production
  clients must not call `/dev/*`.
- A future production diagnostic route requires an A/D-owned authenticated
  Gateway contract; B will provide the read-only backing query but will not
  invent a mobile-facing authorization surface.

## Evidence level

Backend contract + query are covered by `Matching.Tests` (host and diagnostics
tests). The D-owned screen and physical device rendering are `TEAM_DEPENDENCY`;
no screenshot or device execution is claimed.
