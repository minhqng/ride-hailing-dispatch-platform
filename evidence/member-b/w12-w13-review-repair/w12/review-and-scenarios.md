# W12 bounded review and scenario coverage

Threat model: Driver owns reservation state; Matching owns durable attempts and stages; external HTTP replies are untrusted evidence. Instrumentation providers are callbacks without business authority. The repair does not add endpoint access, database access across service boundaries, or a new retry owner.

Relevant scenario dimensions: input shape/required fields, concurrent timing, state transitions, transport/cancellation environment, observer error cascades, identity integrity, dependency protocol integration and telemetry privacy. UI accessibility, pricing and new payment behavior are outside the changed surface.

| Failure window | Regression oracle |
|---|---|
| Five malformed replies, empty or unsupported body | circuit opens; identical reservation identity; no extra HTTP calls |
| Old success after open | cooldown remains in force |
| Old failure/cancellation during probe | current probe retains exclusive ownership |
| Old failure after recovery | recovered generation stays closed |
| Concurrent half-open attempts | one HTTP call admitted |
| Current probe failure/success/cancellation | reopen/close/release only the owned slot |
| Valid business denial | dependency failure count resets under existing policy |
| Throwing metric, Activity start/stop or logger | original business result and committed state survive |
| Reserve committed, response suppressed | UNKNOWN retained, exact original reservation reconciled |
| Telemetry failure before Matching finalization | durable attempt/round finalization still occurs |
| Unrelated business exception | exception propagates |
| Diagnostic ledger query | UNKNOWN and conclusive states match persisted attempts |

Inline two-pass review inspected the full repair diff against the canonical contracts, caller sites and existing tests. Database mutations, reservation fences, admission/ACK ownership and public wire contracts remain unchanged. New metric labels remain bounded; safe candidate trace values contain no coordinates. Real PostgreSQL assertions supplement HTTP controls. A fresh independent second review remains the delivery boundary; this session does not supply cross-team sign-off.

Retained failed setup runs and the initial integration oracle mismatch are diagnostic execution records, never passing evidence. Only corrected final-source checks can satisfy the W12 gate.
