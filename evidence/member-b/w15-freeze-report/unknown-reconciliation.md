# UNKNOWN reconciliation lifecycle (B-W15-06)

Source: `MatchingAttemptClaimService`, `MatchingReservationExecutionService`,
`DriverAuthorityCircuitBreaker`, `QueryReservationOutcome`, W12 R1–R3 repairs.

## 1. Lifecycle

```text
1. Claim          Matching persists the attempt as IN_FLIGHT (exact R, D, version)
2. Request        Sends reserve(D, T, R, expectedVersion) to Driver authority
3. Driver may commit  D becomes RESERVED under R (durable)
4. Response lost  Timeout / transport failure / circuit-open / malformed reply
5. UNKNOWN        Attempt transitions IN_FLIGHT -> UNKNOWN; same R; no new identity
6. Gate           No next candidate and no next stage while UNKNOWN exists
7. Reconcile      Query Driver authority for the exact (D, T, R) identity
8. Evidence       Owned/Reserved -> RESERVED; definitive rejection -> REJECTED;
                  NotObserved + permitted retry -> exact same-R retry;
                  anything else -> remain UNKNOWN
9. Terminal       RESERVED or REJECTED; progress fact written with the new revision
```

The attempt row is persisted **before** the network call, so a crash between
request and reply always leaves a durable identity to reconcile. Reconciliation
is the only retry owner; it never mints a new `ReservationId`.

## 2. Known rejection vs unknown outcome

| Reply class | Classification |
|---|---|
| typed 400 validation | conclusive rejection (DeadLetter/REJECTED path) |
| typed domain conflict (`different-reservation`, version conflict) | conclusive rejection for this attempt |
| `Owned` / `Reserved` for exact R | conclusive success |
| `HistoricallyReleased` | conclusive loser (released evidence) |
| timeout, transport error, circuit open, malformed/incomplete reply | **unknown**; never converted to rejection |
| caller/shutdown cancellation after the request may have been sent | unknown; cleanup best-effort write, then rethrow |

A malformed or empty HTTP 200 is protocol uncertainty, not success or
rejection. W12 R1 fixed the adapter so health/completion is recorded only after
full status/body/schema/validation classification; repeated malformed replies
open the circuit, and a circuit-open reply stays UNKNOWN with the original
identity.

## 3. Why a new ReservationId on retry would be unsafe

The Driver may already have committed R. Minting R' and retrying could:

- double-reserve the Driver (R then R'), or
- leave the committed R orphaned while Matching believes R' is current,
- break the exact cleanup/release lineage, and
- hide a real assignment from the Trip authority.

Driver's reservation identity uniqueness and Matching's exact attempt identity
exist to make this impossible: a retry/reconciliation reuses the original R;
Driver answers "already owned by R" rather than creating a second reservation.

## 4. Circuit breaker, budgets and generation safety

- The Driver authority circuit breaker opens on repeated protocol/probe
  failures. An open circuit produces a typed unknown outcome; it cannot
  confirm rejection or create identity.
- Authority calls use a bounded dependency budget linked to the caller token.
  W12 R2 separated the dependency budget from caller/shutdown cancellation: a
  caller cancellation is not reclassified as a dependency timeout, and stale
  breaker completions are fenced by admission generation. One current probe
  owns recovery; old success/failure/cancellation/disposal cannot alter newer
  state.
- W12 R3 isolated telemetry/observers from business commits: a throwing
  exporter/log callback cannot roll back or reclassify a committed reservation.
- Redelivery/reconnect: replayed messages hit durable receipts/idempotency;
  they do not replay the reserve command. W14 proves a real broker redelivery
  after commit-before-ACK keeps one receipt/input/round, and the full-path
  replay keeps one attempt/ReservationId.

## 5. Cancellation interaction

Cancellation cannot erase uncertainty. A cancellation tombstone may stop new
candidates, but the existing uncertain attempt is still resolved by
authoritative driver state. If the Driver committed, finalization records
RESERVED for the exact identity (late winner/cleanup path); if it is
conclusively not observed and retry is not permitted, it remains UNKNOWN or
REJECTED according to the durable evidence. A cancellation arriving before
admission leaves a tombstone that makes the round terminal without executing.

## 6. Verified evidence

- `ReservationReconciliationTests` (real PostgreSQL): commit-then-lost-response
  (`UNKNOWN`, next blocked, same R reconciles, one history row), circuit-open
  same-identity, concurrent reconcilers, historical release, old success vs
  newer rejection, caller cancellation after commit.
- W12 R1/R2/R3 discriminating controls and negative tests (retained at
  `../w12-w13-review-repair/`).
- W14 executed 6/6 identity tests, including
  `CommitThenLostResponse_DurableR1BlocksD2_AndSameR1Reconciles` and both
  `OldNotObserved...` variants.
- Failure semantics are also encoded in `RetryPolicy` (unknown side effect =>
  reconcile, transient => bounded retry, conflict => reject, duplicate => ACK
  only after durable dedup).
