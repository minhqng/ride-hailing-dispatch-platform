# Test quality and scenario audit

Scope: original A/D W10 tests, affected W09 Trip persistence/receipts, integrated B/C suites, new leader regressions. This is a Build-session audit, not independent full-team acceptance.

## Evidence and changes

- Original Saga suite on delivered W09 + A: 8 passed, 5 failed. Obsolete DriverReleased was rejected before receipt claim. After separate F8 repair, the full Trip suite passed 295/0/0. Three additional cases prove stale/equal and missing/zero Driver source versions cannot confirm compensation. Existing alias-rejection and legacy-null receipt tests remain.
- Offline regression: one test failed because the callback navigated after repository UNKNOWN. The repair requires authoritative OFFLINE before navigation and preserves the error on screen.
- Offline reconciliation regression: one test failed because ReconcileUnknown queried only Trip after a Driver mutation. The final repair queries Driver authority and retains Driver UNKNOWN instead of clearing it with a Trip read.
- Receipt regression: 14 affected JVM tests ran, four failed when expectations required unavailable capture state. The old implementation inferred PendingCapture/Review from authorization. The repair uses unavailable until a server projection exists, preserving physical completion and the no-settlement assertions. This tightens truthfulness; it does not waive a payment check.
- Recovery: isolated real PostgreSQL schemas reconstruct W09 by removing only the W10 schema/history from a freshly migrated disposable schema, preserving W09 migrations. Existing assignment/fare/version/outbox identities and executor columns survive upgrade. Authorized and un-authorized assignments get different expected intents.
- Executor confirmation initially exposed a real missing continuation from DRIVER_ACCEPTED compensation. Stage now resumes only pre-start compensation, after exact durable obligations. A later test failure was PostgreSQL microsecond timestamp precision; the assertion now compares persisted CompletedUtc exactly with persisted ConfirmedAt rather than the in-memory 100ns clock. No tolerance or weaker success assertion was introduced.
- Early Payment result is retained as PendingWorkflow before acceptance, then reprocessed under a durable expected Saga and the original receipt identity.
- New C/Trip contract test uses the actual C handler, repository, event serialization and result outbox, real PostgreSQL and RabbitMQ. It pumps the handlers explicitly; the DriverAccepted input is a test fact. This proves infrastructure/contract compatibility, not deployed Identity or a whole ride.
- The former D `TwoDeviceRideLifecycleRegressionTest` is now `RiderDriverViewModelLifecycleConvergenceTest` (renamed 2026-10-28 under DEC-W10-ANDROID-EVIDENCE). It remains a JVM fixture collaboration; its name and layer do not prove devices, real HTTP lifecycle mutation, FGS runtime or instrumentation. D-W10-11 stays NOT_RUN. Production RealTripRepository methods remain honest unavailable methods.
- No tests were skipped, deleted or disabled by this work. No added sleeps, unbounded test loops, fake JWTs, fake provider endpoint or weakened canonical authority checks. One new broker startup has a concrete cross-member serialization purpose; recovery tests reuse the shared PostgreSQL container.

## Scenario mapping

| Dimension | Scenario / invariant | Existing or new proof | Residual limit |
|---|---|---|---|
| State/data | Existing W09 assignments upgrade and retain lineage/version | TripWorkflowRecoveryTests | Invalid legacy rows fail closed; production migration backup remains an operational requirement |
| Timing/integration | Release source version is stale/equal, null or zero | F8 Saga regressions + W09 cross-member tests | No enabled B production relay |
| Data/integration | Same Payment key with conflicting result/operation/fare | TripSagaIntegrationTests | Provider is the C simulator |
| State/error cascade | Unknown authorization, late success/failure, completed capture review | Saga tests, Payment tests | No real external provider |
| Error cascade | Crash before publication / after broker confirm / before ACK | TripOutboxTests, PaymentOutboxTests, Messaging/TripMessaging tests | Some fault tests use controlled publish outcomes; real-broker tests are identified separately |
| Timing/state | Cancel + late reserve and stale reservation cleanup | Saga, cancellation and B compensation tests | No deployed cross-service compensation chain |
| State | Completed W09 executor obligation continues Saga; unknown does not | TripWorkflowRecoveryTests | Test seeds the executor's durable verdict; existing Development cleanup tests prove that verdict producer separately |
| Timing | Payment receipt predates its Saga | Payment_result_before_acceptance_is_reconciled_from_durable_receipt | No global ordering assumption |
| Authorization | Rider-only Trip reads; Driver lifecycle endpoint absent | Existing HTTP/source guards; RealTripRepository tests | Required Driver production API is a team dependency |
| Environment | Auth/role fences, retained startup, tracking state and shutdown | Android JVM/app wiring; existing W09 tests | No physical device or FGS runtime execution this session |
| Business | Authorization does not prove capture or receipt | Four corrected JVM assertions | Receipt projection remains missing |

Scale, compliance and marketplace expansion are outside this bounded W10 change; no scalability, regulated payment or device certification claim is made. Specific new deterministic cancel/authorize and compensation/new-assignment concurrency fault campaigns were not added; existing W09/B locking/OCC tests and Saga stale-lineage tests cover constituent behavior, not a new full-team concurrency E2E. This residual proof gap must be assessed before GREEN.
