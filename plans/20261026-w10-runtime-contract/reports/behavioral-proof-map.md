# Safe runtime behavioral proofs

These classifications describe local tests, not deployed operation. The final suite
counts and source trees are recorded in the build report. Existing coverage is reused
where the invariant did not change; test count is not an acceptance criterion.

The new [runtime integration suite](../../../backend/tests/Trip.Tests/Integration/DriverRuntimeHttpTests.cs)
uses real Kestrel listeners, the production JWT validator with ephemeral test-issued
credentials, isolated PostgreSQL schemas, and real RabbitMQ containers. It never
registers a permissive production authentication handler. The broker cases pump real
production relay/consumer components deterministically rather than running an entire
deployed fleet. Redis authority is exercised by existing Driver/Matching suites;
this new harness deliberately reports the Driver projection as degraded.

| Required scenario | Evidence and actual layer |
|---|---|
| 1. DriverAccepted creates authorization intent | `Acceptance_commits_one_fact_then_real_broker_redelivery_advances_Saga_once`: authenticated B HTTP acceptance commits receipt and outbox; reconstructed B relay publishes to RabbitMQ; A consumer commits Saga and one authorization intent. REAL_HTTP_E2E + REAL_BROKER_INTEGRATION + REAL_DATABASE_INTEGRATION. |
| 2. PaymentAuthorized reaches READY_TO_START | Same test, success case: A command goes through real broker to C repository/consumer/outbox and back to A; safe read reports AUTHORIZED. C's existing simulator is used, not a real payment provider. Start remains blocked. REAL_BROKER_INTEGRATION + REAL_DATABASE_INTEGRATION. |
| 3. Final authorization failure releases exact Driver | Same test, decline case: C commits an actual final decline under the same key; A cleanup executor calls B over guarded HTTP; B release fact returns through broker; Trip CANCELLED, Saga COMPENSATED, exact cleanup confirmed. REAL_HTTP_E2E + REAL_BROKER_INTEGRATION + REAL_DATABASE_INTEGRATION. |
| 4. Duplicate DriverAccepted | Actual consumer channel closes after commit before ACK; broker redelivers; one receipt/Saga intent survives. REAL_BROKER_INTEGRATION + REAL_DATABASE_INTEGRATION. |
| 5. Duplicate Payment results | C command and A result delivered twice; one business result/intent. Existing Saga suite also checks distinct-message duplicate result identities. REAL_BROKER_INTEGRATION + REAL_DATABASE_INTEGRATION. |
| 6. Stale acceptance/round and wrong reservation | Runtime test sends wrong round/reservation with newer source version and asserts unchanged Saga step/assignment. Existing `StaleMatchingRoundAcceptance_RejectedWithoutMutation` and `StaleDriverAcceptanceCannotResurrectReleasedAssignment` cover domain lineage loss. REAL_DATABASE_INTEGRATION + COMPONENT_TEST; this is not a live reassignment journey. |
| 7. Old release after newer ownership | `Release_retries_same_durable_command_and_cannot_release_a_new_reservation` asserts old-operation replay leaves new reservation/version intact. REAL_HTTP_E2E + REAL_DATABASE_INTEGRATION. |
| 8. Start success/replay | Existing B lifecycle service tests use explicitly trusted test authorities and durable PostgreSQL history. Preconditioned component proof only; no production Start success, PIN issuance or verified pickup is claimed. COMPONENT_TEST + REAL_DATABASE_INTEGRATION. |
| 9. Start stale/wrong assignment | Runtime negative Start route tests reject wrong reservation, wrong actor/session/role and unauthorized service. Production-mode test rejects client pickup fields and retains READY_TO_START with no pending mutation. REAL_HTTP_E2E + REAL_DATABASE_INTEGRATION. |
| 10. Complete success/replay | `Complete_from_canonical_running_fixture_replays_and_recovers_after_lost_Driver_response`: trusted canonical IN_PROGRESS fixture, actual A/B HTTP and durable receipts, one effect/version. REAL_HTTP_E2E + REAL_DATABASE_INTEGRATION; seeded running state does not prove a physical ride. |
| 11. Capture failure after completion | Existing `Completed_trip_never_regresses_under_capture_events` persists completion/capture intent, then pending/review/late captured events; COMPLETED never regresses. REAL_DATABASE_INTEGRATION (consumer/component ingress). |
| 12. Driver unavailable during compensation | Real B host stopped and restarted at the same address; actual cleanup executor retains exact pending intent and resumes. REAL_HTTP_E2E + REAL_DATABASE_INTEGRATION. |
| 13. Unknown commit converges | Real B commit followed by deterministic dropped HTTP response; A pending command survives, retry uses exact persisted identity, B replays without second transition. Android independently checks refetch/error mapping. REAL_HTTP_E2E + REAL_DATABASE_INTEGRATION + COMPONENT_TEST. |
| 14. Crash before broker publication | Acceptance commits before relay exists; new relay instance reads committed outbox and publishes stable MessageId/business OperationId. REAL_BROKER_INTEGRATION + REAL_DATABASE_INTEGRATION; deterministic restart boundary, not OS process killing. |
| 15. Crash after commit before ACK | Actual RabbitMQ channel close/redelivery described above. REAL_BROKER_INTEGRATION + REAL_DATABASE_INTEGRATION. |
| 16. Unauthorized read/mutation | Valid foreign Driver profile/session receives 404, spoof body DriverId grants no access, wrong/missing role/identity and revoked session rejected; Gateway cannot proxy internal authority. REAL_HTTP_E2E + REAL_DATABASE_INTEGRATION. |
| 17. Android unknown/refetch | `RealTripRepositoryTest` uses Retrofit/MockWebServer to inspect exact paths/body, stable UUID after unknown result and canonical read-back. Existing ViewModel lifecycle tests cover refetch/in-flight behavior. COMPONENT_TEST; backend server is TEST_DOUBLE_ONLY at this layer. |
| 18. Account/session invalidation | ViewModel tests invalidate the real session-grant mechanism during deliberately noncooperative Trip, Driver identity and offline callbacks; late results, navigation and subsequent commands cannot reclaim the screen. COMPONENT_TEST with repository test doubles. |

Extra regressions covered by the same focused cases: acceptance and release UUID
namespace collision; acceptance-only version increment concurrent with prepared
compensation; UTF-8 correlation rejected before an unpublishable fact can commit;
ON_TRIP release rejection; exact durable Complete authority; safe payment review and
unavailable projections; preservation of last-known Android state.

Production-mode Start's assignment query is a read-only HTTP test fixture; it proves
the deployed host's negative pickup guard and absence of a client bypass. The other
runtime tests use the actual B authority host. Neither is a live PickupChallenge test.

Production Identity issuance, enabled production relay, real payment provider and
real two-device execution: NOT_RUN. They are not inferred from local credentials,
manual component pumping, seeded state, JVM tests or instrumentation compilation.
