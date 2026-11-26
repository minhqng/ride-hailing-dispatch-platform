# Driver regression boundary

Fresh JVM totals are in validation-summary.md and per-module JUnit receipts.
These exercise local contracts, typed failures and fixtures/HTTP test servers.
They are not authenticated live-service acceptance.

| Flow | Existing highest-value regression surface | Authentic acceptance |
|---|---|---|
| GoOnline / GoOffline | RealDriverRepositoryTest, DriverHomeViewModelTest, DriverHomeStaleRefetchTest | NOT_RUN against authenticated services |
| Location upload / interruption | RealDriverLocationUploaderTest, DriverLifecycleSessionStoreTest, DriverTrackingCoordinatorTest, DriverTrackingBridgeTest | Actual authorized telemetry upload NOT_RUN |
| Offer refetch / expired / conflict | DriverOfferViewModelTest, DriverOfferUiStateTest, UnavailableDriverOfferRepositoryTest, strict production content cases | Query transport remains unavailable; Accept/Reject wire absent |
| Accept / Reject | Current DriverOffer screen is query-only and fail-closed for lifecycle states | TEAM_DEPENDENCY with B; no fake command success |
| Accepted / READY_TO_START | DriverTripViewModelTest and DriverTripScreenTest | Actual assignment/challenge integration NOT_RUN |
| Pickup fail-closed / Start conflict | TripStartGuardTest, DriverTripViewModelTest; reservation/round invalidation preserved | Backend Start still returns 412 until verification exists |
| IN_PROGRESS / Complete | DriverTripViewModelTest and RiderDriverViewModelLifecycleConvergenceTest | Local command/snapshot contract only; real completed ride NOT_RUN |
| Ride Rescue / old Driver superseded | DriverTripViewModelTest and DriverTripScreenTest | Actual cross-team rescue/refetch NOT_RUN |
| Process death | StartupRecoveryCoordinatorTest, StartupRecoveryIntegrationTest, historical force-stop fixture receipts | Driver OFFER/ACCEPTED, READY_TO_START and genuine Driver IN_PROGRESS missing |
| Stale notification / deeplink | NotificationRouteCoordinatorTest, NotificationRoutingPayloadParserTest, NotificationAbsenceRecoveryTest | Optimized authenticated routing with C remains NOT_RUN |
| UNKNOWN command recovery | DriverHomeViewModelTest, DriverTripViewModelTest, CreateRideUseCaseTest | No fresh business identity on ambiguous retry; live transport uncertainty NOT_RUN |
| Account switch / logout | DriverHomeSessionLifecycleTest, DriverProductionPermissionBoundaryTest, RealDriverRepositoryLifecycleGenerationTest | Real account/session runtime walk NOT_RUN |

No operation is authorized from a local FGS flag, map marker or restored UI.
The service holds a notification; canonical Driver/Trip snapshots own business
state. No missing A/B/C endpoint was implemented for these tests. Source/privacy
review and cross-team requirements are in test-quality-and-review.md.

The full authenticated Driver gate is NOT_RUN even when all selected local
regressions pass. Physical two-device E2E and team G1/M2 remain NOT_PROVEN.

Fresh local receipts now include the full 189-case presentation suite, all 696
JVM tests, two real OS-FGS resize tests and an active-FGS force-stop/new-PID
fixture probe. The probe has no Accept/Start/Complete command wiring; its counters
are explicitly NOT_INSTRUMENTED for those paths. No authenticated full Driver
regression is claimed and the canonical full-flow gate remains NOT_RUN.
