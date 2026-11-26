# B-W13 Invariant Audit

The post-load auditor is the set of database assertions executed by each
experiment harness; no experiment reports a performance number without them.

| Invariant | How W13 checks it | Observed |
|---|---|---|
| Trip owns Trip lifecycle/current assignment | No W13 experiment writes the Trip DB; E02–E04 touch only Driver/Matching-owned resources. M simulation owns only its in-memory Trip list. | Unchanged |
| Driver owns Driver state/exact reservation | E01: exactly one RESERVED row + one active history row per contended Driver. E02: DB reserved/history rows equal k6 successes; zero duplicate trip/reservation rows; zero negative decisions. | Pass |
| Matching owns rounds/attempts | E03/E04: `matching_inputs = matching_rounds = matching_receipts` for every published message; no extra rounds. | Pass |
| Payment owns effects | Untouched; no Payment service/DB in W13. | Not exercised |
| Redis is derived, not authority | E02 Driver projection is refreshed but correctness is asserted from PostgreSQL. E03/E04 Redis is not consulted for intake authority. | Pass |
| No cross-service database writes | Driver experiments use only Driver DB; Matching experiments use only Matching DB; no shared connection strings. | Pass |
| Stable Trip/round/reservation identity | E01: losers carry distinct identities but only the winner's exact reservation is durable. E02: one deterministic identity per iteration; replay never observed. E03/E04: intake does not mint reservations. M: one Trip id and one Driver assignment per policy run. | Pass |
| No new ReservationId on uncertain retry | W12 fault proof (`CircuitOpenReply...`, lost-response tests); E02 has no retry; E04 intake creates no reservation. | Pass (W12 carry-forward) |
| No new round before old cleanup | E03/E04 only admit round 0; rescue/replacement is not exercised. | Not exercised |
| No old Driver/round action advances a replacement | Not exercised in W13; covered by W11/W12 rescue and round-fencing suites (also run in final validation). | Carry-forward |
| No duplicate logical operation effect | E03/E04: duplicates = 0 for 2000/2000/2000 and 1000 messages; E02 reserved = iterations at every rate. | Pass |
| No broker ACK before durable commit | Intake code ACKs only after the durable transaction; after every drain all messages are present in `matching_inputs`/`matching_rounds`/`matching_receipts`. Not directly packet-inspected. | Pass by durability + design; not wire-observed |
| No release of newer/ON_TRIP reservation via old cleanup | Not exercised in W13; W12 release-fencing tests remain green in final validation. | Carry-forward |
| No PickupChallenge Start bypass | PickupChallenge remains unimplemented by A/C; Start is still `412 PICKUP_VERIFICATION_REQUIRED`. No W13 change. | Unchanged / team dependency |

## Raw auditor outputs

- `contention/raw-results/nNNN-runR.json` → `database` block and
  `invariantViolations` (empty for all 15 runs).
- `k6/raw-results/invariants-r*.txt` → `reserved_matches_k6=yes`,
  `history_matches_reserved=yes`, `duplicates_zero=yes`, `decisions_zero=yes`.
- `consumer-scaling/raw-results/consumers-*.json` → counts, duplicates,
  `roundsMatchInputs`, `redeliverGetDelta`.
- `backlog-recovery/raw-results/backlog-recovery.json` → same fields plus
  `duplicateBusinessEffects`.
- `progressive-vs-nearest/raw-results/*.json` → `InvariantViolations` and
  per-run result checks; final test assertion `Assert.Empty(violations)` passed.

## Explicit non-claims

- E03 does not measure C's Payment/Notification topology; that remains a team
  dependency.
- E04 did not kill RabbitMQ; it measured consumer absence. Broker quorum/failure
  validation belongs to W14.
- The simulation does not prove production authority behavior; it is labeled
  deterministic simulation and kept separate from real-infrastructure claims.
