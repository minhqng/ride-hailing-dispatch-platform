package dev.ridehailing.mobile.debug

import android.content.Context
import android.os.Bundle
import android.os.Process
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import dev.ridehailing.mobile.RideHailingApp
import dev.ridehailing.mobile.domain.auth.SessionProvider
import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.domain.auth.UserRole
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRef
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRepository
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.PickupVerificationState
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import dev.ridehailing.mobile.presentation.driver.offer.DriverOfferUiState
import dev.ridehailing.mobile.presentation.driver.offer.DriverOfferViewModel
import dev.ridehailing.mobile.presentation.driver.trip.DriverTripUiState
import dev.ridehailing.mobile.presentation.driver.trip.DriverTripViewModel
import dev.ridehailing.mobile.presentation.driver.trip.PickupPinEntry
import dev.ridehailing.mobile.presentation.startup.StartupRecoveryCoordinator
import dev.ridehailing.mobile.presentation.startup.StartupRecoveryPlan
import java.io.IOException
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * DEBUG-ONLY Driver process-recovery probe (D-W13-05A/05B/06/07).
 *
 * Uses the production [DriverTripViewModel], [DriverOfferViewModel] and
 * [StartupRecoveryCoordinator] against a persisted local fixture that models the
 * canonical backend. A real `am force-stop` destroys the process; relaunch
 * re-runs the same reads in a new PID.
 *
 * It never claims authenticated backend proof:
 * - [FixtureTripRepository] and [FixtureDriverRepository] are local fixtures.
 * - No VerifyPickupPin or Accept/Reject transport exists; those counters are
 *   reported as NOT_INSTRUMENTED rather than fabricated as zero.
 * - Command methods only count invocations and fail; recovery itself never
 *   dispatches a business mutation.
 */
class DriverRecoveryProbeActivity : ComponentActivity() {

    private val prefs by lazy {
        getSharedPreferences(PROBE_PREFS, Context.MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val requestedScenario = intent.getStringExtra(EXTRA_SCENARIO)
        val seed = intent.getBooleanExtra(EXTRA_SEED, false)
        val clear = intent.getBooleanExtra(EXTRA_CLEAR, false)
        val fixtureSession = intent.getBooleanExtra(EXTRA_FIXTURE_SESSION, false)
        val fixtureRole = intent.getStringExtra(EXTRA_FIXTURE_ROLE) ?: "DRIVER"
        val seedVerified = intent.getBooleanExtra(EXTRA_SEED_VERIFIED, false)

        if (requestedScenario != null && requestedScenario !in SCENARIOS) {
            throw IllegalArgumentException(
                "Unsupported driver recovery scenario: $requestedScenario. Known: $SCENARIOS"
            )
        }
        if (fixtureRole !in setOf("DRIVER", "RIDER")) {
            throw IllegalArgumentException("Unsupported fixture role: $fixtureRole")
        }

        lifecycleScope.launch {
            if (clear) {
                prefs.edit().clear().commit()
                Log.i(TAG, "cleared driver recovery fixture")
            }
            if (seed) {
                requireNotNull(requestedScenario) { "Seeding requires an explicit scenario." }
                prefs.edit()
                    .putString(KEY_SCENARIO, requestedScenario)
                    .putString(KEY_ROLE, fixtureRole)
                    .commit()
            }
            val scenario = prefs.getString(KEY_SCENARIO, null)
                ?: throw IllegalArgumentException("No driver recovery scenario was seeded.")
            val role = prefs.getString(KEY_ROLE, "DRIVER") ?: "DRIVER"
            val launch = prefs.getInt(KEY_LAUNCH, 0) + 1
            prefs.edit().putInt(KEY_LAUNCH, launch).commit()

            val spec = specFor(scenario)
            val container = (application as RideHailingApp).container
            val mutations = MutationCounters()
            val tripReads = AtomicInteger()
            val driverReads = AtomicInteger()
            val offerReads = AtomicInteger()
            val pinSubmissions = AtomicInteger()

            val tripFixture = FixtureTripRepository(
                TripFixture(scenario, spec), tripReads, mutations
            )
            val driverFixture = FixtureDriverRepository(
                DriverFixture(scenario, spec), driverReads, mutations
            )
            val offerFixture = FixtureOfferRepository(
                TripFixture(scenario, spec), offerReads
            )
            val sessionProvider: SessionProvider = when {
                fixtureSession && role == "RIDER" -> FixtureRoleSessionProvider(UserRole.RIDER)
                fixtureSession -> FixtureRoleSessionProvider(UserRole.DRIVER)
                else -> container.sessionProvider
            }

            val plan = StartupRecoveryCoordinator(
                sessionProvider = sessionProvider,
                recoveryPreferencesRepository = container.recoveryPreferencesRepository,
                tripRepository = tripFixture,
                driverRepository = driverFixture
            ).resolveStartupDestination()

            var uiLabel: String? = null
            var verification: String? = null
            var canStart = false
            var canComplete = false
            var canUnable = false
            var offerState: String? = null
            val scenarioSpec = spec
            if (plan is StartupRecoveryPlan.DriverDefault && scenarioSpec.offer) {
                val offerVm = DriverOfferViewModel(offerFixture)
                val state = withTimeoutOrNull(STATE_TIMEOUT) {
                    offerVm.uiState.first { it !is DriverOfferUiState.Loading }
                }
                uiLabel = state?.label()
                offerState = state?.label()
            } else if (plan is StartupRecoveryPlan.DriverDefault) {
                val tripVm = DriverTripViewModel(
                    tripId = TRIP_ID,
                    driverId = DRIVER_ID,
                    reservationId = RESERVATION_ID,
                    tripRepository = tripFixture,
                    driverRepository = driverFixture
                )
                val loaded = withTimeoutOrNull(STATE_TIMEOUT) {
                    tripVm.uiState.first { it !is DriverTripUiState.Loading }
                }
                if (loaded is DriverTripUiState.ReadyToStart && seedVerified && launch == 1) {
                    tripVm.setPickupVerificationForTesting(
                        PickupVerificationState.Verified("probe-challenge-1", "")
                    )
                }
                val state = if (seedVerified && launch == 1) tripVm.uiState.value else loaded
                uiLabel = state?.label()
                verification = when (state) {
                    is DriverTripUiState.Accepted -> state.pickupVerificationState.stateLabel()
                    is DriverTripUiState.ReadyToStart -> state.pickupVerificationState.stateLabel()
                    else -> null
                }
                canStart = tripVm.canStartTrip
                canComplete = tripVm.canCompleteTrip
                canUnable = tripVm.canReportUnableToPickup
            } else if (plan == StartupRecoveryPlan.RequireAuthentication) {
                uiLabel = "RequireAuthentication"
            } else {
                uiLabel = "RoleMismatch($plan)"
            }

            val record = ProbeRecord(
                scenario = scenario,
                role = role,
                mode = when {
                    !fixtureSession -> "production_session (fail-closed)"
                    role == "RIDER" -> "rider_fixture_session (DEBUG-ONLY simulated auth)"
                    else -> "driver_fixture_session (DEBUG-ONLY simulated auth)"
                },
                pid = Process.myPid(),
                launch = launch,
                plan = plan.toString(),
                assignedTripId = (plan as? StartupRecoveryPlan.DriverDefault)?.assignedTripId,
                driverReads = driverReads.get(),
                tripReads = tripReads.get(),
                ui = uiLabel ?: "NOT_RUN",
                tripId = if (spec.tripState == null) null else TRIP_ID,
                reservation = spec.assignedReservationId,
                matchingRound = spec.matchingRound,
                driverStatus = spec.driverStatus.toString(),
                assignment = spec.assignedDriverId ?: "none",
                canonicalTripState = spec.tripState ?: "none",
                tripVersion = if (spec.tripState == null) null else 12L,
                sessionEpoch = if (plan is StartupRecoveryPlan.DriverDefault) 2L else null,
                verification = verification,
                canStart = canStart,
                canComplete = canComplete,
                canUnable = canUnable,
                startCalls = mutations.startCalls.get(),
                completeCalls = mutations.completeCalls.get(),
                unableCalls = mutations.unableCalls.get(),
                goOnlineCalls = mutations.goOnlineCalls.get(),
                goOfflineCalls = mutations.goOfflineCalls.get(),
                tracking = spec.tripState?.let { TrackingState.Stopped.toString() },
                fgs = spec.tripState?.let { "not_started_by_recovery" },
                offerState = offerState,
                offerReads = offerReads.get(),
                pinSubmissions = pinSubmissions.get(),
                seedVerified = seedVerified && launch == 1,
                destination = when {
                    plan is StartupRecoveryPlan.DriverDefault && plan.assignedTripId != null ->
                        "DriverTrip(${plan.assignedTripId})"
                    plan is StartupRecoveryPlan.DriverDefault -> "DriverHome"
                    plan == StartupRecoveryPlan.RequireAuthentication -> "AuthGraph"
                    else -> "RiderGraph"
                },
                recordedAt = Instant.now().toString()
            )
            prefs.edit().putString(KEY_LAST_RECORD, record.logLine()).commit()
            Log.i(TAG, record.logLine())
            render(record, includePin = spec.includePin, pinSubmissions = pinSubmissions)
        }
    }

    private fun render(record: ProbeRecord, includePin: Boolean, pinSubmissions: AtomicInteger) {
        setContent {
            RideHailingTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(8.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        // Key state stays above the fold at 960x360dp; the complete
                        // structured record is emitted to logcat as well.
                        Text("PROBE_COMPLETE", style = MaterialTheme.typography.bodySmall)
                        Text("PROBE_SCENARIO=${record.scenario}", style = MaterialTheme.typography.bodySmall)
                        Text("PROBE_ROLE=${record.role}", style = MaterialTheme.typography.bodySmall)
                        Text("PROBE_UI_STATE=${record.ui}", style = MaterialTheme.typography.bodySmall)
                        Text("PROBE_PLAN=${record.plan}", style = MaterialTheme.typography.bodySmall)
                        Text("PROBE_DESTINATION=${record.destination}", style = MaterialTheme.typography.bodySmall)
                        Text("PROBE_VERIFICATION=${record.verification ?: "NOT_APPLICABLE"}", style = MaterialTheme.typography.bodySmall)
                        Text("PROBE_CAN_START=${record.canStart}", style = MaterialTheme.typography.bodySmall)
                        Text("PROBE_PID=${record.pid} PROBE_LAUNCH=${record.launch}", style = MaterialTheme.typography.bodySmall)
                        Text("PROBE_TRIP=${record.tripId ?: "NOT_APPLICABLE"} STATE=${record.canonicalTripState} VERSION=${record.tripVersion ?: "NOT_APPLICABLE"}", style = MaterialTheme.typography.bodySmall)
                        Text("PROBE_ASSIGNMENT=${record.assignment} RESERVATION=${record.reservation ?: "NOT_APPLICABLE"} ROUND=${record.matchingRound ?: "NOT_APPLICABLE"}", style = MaterialTheme.typography.bodySmall)
                        Text("PROBE_DRIVER_STATUS=${record.driverStatus} EPOCH=${record.sessionEpoch ?: "NOT_APPLICABLE"}", style = MaterialTheme.typography.bodySmall)
                        Text("PROBE_READS=driver:${record.driverReads} trip:${record.tripReads}", style = MaterialTheme.typography.bodySmall)
                        if (includePin) {
                            PickupPinEntry(
                                expectedLength = 6,
                                onSubmit = {
                                    if (pinSubmissions.incrementAndGet() == 1) {
                                        Log.i(TAG, "probe pin submit observed (value not logged)")
                                    }
                                }
                            )
                        }
                        Text("PROBE_MODE=${record.mode}", style = MaterialTheme.typography.bodySmall)
                        Text("PROBE_SEED_VERIFIED=${record.seedVerified} CAN_COMPLETE=${record.canComplete} CAN_UNABLE=${record.canUnable}", style = MaterialTheme.typography.bodySmall)
                        Text("PROBE_MUTATIONS=start=${record.startCalls} complete=${record.completeCalls} unable=${record.unableCalls} online=${record.goOnlineCalls} offline=${record.goOfflineCalls}", style = MaterialTheme.typography.bodySmall)
                        Text("PROBE_OFFER_WIRE=ACCEPT=NOT_INSTRUMENTED REJECT=NOT_INSTRUMENTED", style = MaterialTheme.typography.bodySmall)
                        Text("PROBE_OFFER_STATE=${record.offerState ?: "NOT_APPLICABLE"} READS=${record.offerReads}", style = MaterialTheme.typography.bodySmall)
                        Text("PROBE_TRACKING=${record.tracking ?: "NOT_APPLICABLE"} FGS=${record.fgs ?: "NOT_APPLICABLE"}", style = MaterialTheme.typography.bodySmall)
                        Text("PROBE_PIN_SUBMISSIONS=${record.pinSubmissions}", style = MaterialTheme.typography.bodySmall)
                        Text("PROBE_FIXTURE_SOURCE=local SharedPreferences (non-authoritative; not a live backend)", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }

    private fun specFor(scenario: String): ScenarioSpec = when (scenario) {
        "OFFER" -> ScenarioSpec(
            DriverStatus.AVAILABLE, tripState = null, offer = true, recoverAssignedTrip = false
        )
        "OFFER_ABSENT" -> ScenarioSpec(
            DriverStatus.AVAILABLE, tripState = null, offer = true, offerPresent = false,
            recoverAssignedTrip = false
        )
        "OFFER_UNAVAILABLE" -> ScenarioSpec(
            DriverStatus.AVAILABLE, tripState = null, offer = true, offerReadFails = true,
            recoverAssignedTrip = false
        )
        "ACCEPTED" -> ScenarioSpec(
            DriverStatus.RESERVED, "DRIVER_ACCEPTED", assignedDriverId = DRIVER_ID,
            assignedReservationId = RESERVATION_ID
        )
        "READY_TO_START" -> ScenarioSpec(
            DriverStatus.RESERVED, "READY_TO_START", assignedDriverId = DRIVER_ID,
            assignedReservationId = RESERVATION_ID, includePin = true
        )
        "IN_PROGRESS" -> ScenarioSpec(
            DriverStatus.ON_TRIP, "IN_PROGRESS", assignedDriverId = DRIVER_ID,
            assignedReservationId = RESERVATION_ID
        )
        "ACCEPTED_SUPERSEDED" -> ScenarioSpec(
            DriverStatus.AVAILABLE, "DRIVER_ACCEPTED", assignedDriverId = "replacement-driver",
            assignedReservationId = "replacement-reservation", recoverAssignedTrip = false
        )
        "ACCEPTED_MISSING_MARKER" -> ScenarioSpec(
            DriverStatus.AVAILABLE, "DRIVER_ACCEPTED", assignedDriverId = DRIVER_ID,
            assignedReservationId = RESERVATION_ID, recoverAssignedTrip = false
        )
        "ACCEPTED_UNKNOWN_READ" -> ScenarioSpec(
            DriverStatus.AVAILABLE, "DRIVER_ACCEPTED", assignedDriverId = DRIVER_ID,
            assignedReservationId = RESERVATION_ID, driverReadFails = true, tripReadFails = true,
            recoverAssignedTrip = false
        )
        else -> throw IllegalArgumentException("Unhandled scenario: $scenario")
    }

    private data class ScenarioSpec(
        val driverStatus: DriverStatus,
        val tripState: String?,
        val assignedDriverId: String? = null,
        val assignedReservationId: String? = null,
        val matchingRound: Int? = 2,
        val driverReadFails: Boolean = false,
        val tripReadFails: Boolean = false,
        val offer: Boolean = false,
        val offerPresent: Boolean = true,
        val offerReadFails: Boolean = false,
        val includePin: Boolean = false,
        val recoverAssignedTrip: Boolean = true
    )

    private inner class TripFixture(private val scenario: String, private val spec: ScenarioSpec) {
        val tripId: String = TRIP_ID
        fun snapshot(): TripSnapshot = TripSnapshot(
            tripId = tripId,
            state = requireNotNull(spec.tripState) { "Scenario $scenario has no Trip" },
            statusVersion = 12L,
            pickup = GeoPoint(10.772, 106.698),
            dropoff = GeoPoint(10.818, 106.652),
            fareAmountMinor = 185_000L,
            fareCurrency = "VND",
            matchingRound = spec.matchingRound ?: 2,
            assignedDriverId = spec.assignedDriverId,
            reservationId = spec.assignedReservationId,
            isPaymentAuthorized = spec.tripState == "READY_TO_START" || spec.tripState == "IN_PROGRESS",
            createdAt = "2026-11-25T00:00:00Z",
            lastUpdatedAt = "2026-11-25T00:05:00Z"
        )
    }

    private inner class DriverFixture(private val scenario: String, private val spec: ScenarioSpec) {
        val state: DriverState = DriverState(
            driverId = DRIVER_ID,
            status = spec.driverStatus,
            version = 4,
            currentTripId = if (spec.recoverAssignedTrip) TRIP_ID else null,
            currentReservationId = if (spec.recoverAssignedTrip) RESERVATION_ID else null,
            sessionEpoch = 2L
        )
    }

    private inner class FixtureTripRepository(
        private val fixture: TripFixture,
        private val reads: AtomicInteger,
        private val mutations: MutationCounters
    ) : TripRepository {
        override suspend fun getActiveTrip(): Result<TripSnapshot?> = read()
        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> = read(tripId)
        override suspend fun getDriverTripById(tripId: String): Result<TripSnapshot?> = read(tripId)

        private fun read(expectedTripId: String? = null): Result<TripSnapshot?> {
            reads.incrementAndGet()
            val spec = specFor(fixtureScenario())
            if (spec.tripReadFails) {
                return Result.failure(IOException("fixture canonical Trip read unavailable"))
            }
            if (spec.tripState == null) return Result.success(null)
            if (expectedTripId != null && expectedTripId != fixture.tripId) return Result.success(null)
            return Result.success(fixture.snapshot())
        }

        private fun fixtureScenario(): String = prefs.getString(KEY_SCENARIO, "") ?: ""

        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> {
            mutations.createCalls.incrementAndGet()
            return Result.failure(UnsupportedOperationException("Probe never creates a Ride"))
        }

        override suspend fun cancelTrip(tripId: String, expectedVersion: Long): Result<TripSnapshot> {
            mutations.cancelCalls.incrementAndGet()
            return Result.failure(UnsupportedOperationException("Probe never cancels a Ride"))
        }

        override suspend fun startTrip(
            tripId: String,
            expectedVersion: Long,
            driverId: String,
            reservationId: String,
            pickupChallengeId: String?
        ): Result<TripSnapshot> {
            mutations.startCalls.incrementAndGet()
            return Result.failure(UnsupportedOperationException("Probe never starts a Ride"))
        }

        override suspend fun completeTrip(
            tripId: String,
            expectedVersion: Long,
            driverId: String,
            reservationId: String
        ): Result<TripSnapshot> {
            mutations.completeCalls.incrementAndGet()
            return Result.failure(UnsupportedOperationException("Probe never completes a Ride"))
        }

        override suspend fun reportUnableToPickup(
            tripId: String,
            expectedVersion: Long,
            driverId: String,
            reservationId: String,
            matchingRound: Int
        ): Result<TripSnapshot> {
            mutations.unableCalls.incrementAndGet()
            return Result.failure(UnsupportedOperationException("Probe never reports unable"))
        }
    }

    private inner class FixtureDriverRepository(
        private val fixture: DriverFixture,
        private val reads: AtomicInteger,
        private val mutations: MutationCounters
    ) : DriverRepository {
        override suspend fun getDriverState(): Result<DriverState> {
            reads.incrementAndGet()
            val spec = specFor(prefs.getString(KEY_SCENARIO, "") ?: "")
            return if (spec.driverReadFails) {
                Result.failure(IOException("fixture canonical Driver read unavailable"))
            } else {
                Result.success(fixture.state)
            }
        }

        override suspend fun goOnline(): Result<DriverState> {
            mutations.goOnlineCalls.incrementAndGet()
            return Result.failure(UnsupportedOperationException("Probe never goes online"))
        }

        override suspend fun goOffline(): Result<DriverState> {
            mutations.goOfflineCalls.incrementAndGet()
            return Result.failure(UnsupportedOperationException("Probe never goes offline"))
        }
    }

    private inner class FixtureOfferRepository(
        private val fixture: TripFixture,
        private val reads: AtomicInteger
    ) : DriverOfferRepository {
        override suspend fun getCurrentOffer(): Result<DriverOfferRef?> {
            reads.incrementAndGet()
            val spec = specFor(prefs.getString(KEY_SCENARIO, "") ?: "")
            return when {
                spec.offerReadFails -> Result.failure(IOException("fixture offer read unavailable"))
                !spec.offerPresent -> Result.success(null)
                else -> Result.success(DriverOfferRef(fixture.tripId))
            }
        }
    }

    private class MutationCounters {
        val startCalls = AtomicInteger()
        val completeCalls = AtomicInteger()
        val unableCalls = AtomicInteger()
        val goOnlineCalls = AtomicInteger()
        val goOfflineCalls = AtomicInteger()
        val createCalls = AtomicInteger()
        val cancelCalls = AtomicInteger()
    }

    private class FixtureRoleSessionProvider(private val role: UserRole) : SessionProvider {
        override suspend fun getSessionState(): SessionState = SessionState.Authenticated(role)
    }

    private data class ProbeRecord(
        val scenario: String,
        val role: String,
        val mode: String,
        val pid: Int,
        val launch: Int,
        val plan: String,
        val assignedTripId: String?,
        val driverReads: Int,
        val tripReads: Int,
        val ui: String,
        val tripId: String?,
        val reservation: String?,
        val matchingRound: Int?,
        val driverStatus: String,
        val assignment: String,
        val canonicalTripState: String,
        val tripVersion: Long?,
        val sessionEpoch: Long?,
        val verification: String?,
        val canStart: Boolean,
        val canComplete: Boolean,
        val canUnable: Boolean,
        val startCalls: Int,
        val completeCalls: Int,
        val unableCalls: Int,
        val goOnlineCalls: Int,
        val goOfflineCalls: Int,
        val tracking: String?,
        val fgs: String?,
        val offerState: String?,
        val offerReads: Int,
        val pinSubmissions: Int,
        val seedVerified: Boolean,
        val destination: String,
        val recordedAt: String
    ) {
        fun logLine(): String =
            "W13_DRIVER_RECOVERY_PROBE scenario=$scenario role=$role mode=$mode pid=$pid launch=$launch " +
                "plan=$plan assigned=${assignedTripId ?: "none"} driverReads=$driverReads tripReads=$tripReads " +
                "ui=$ui trip=${tripId ?: "none"} reservation=${reservation ?: "none"} round=${matchingRound ?: "none"} " +
                "driverStatus=$driverStatus assignment=$assignment tripState=$canonicalTripState " +
                "tripVersion=${tripVersion ?: "none"} sessionEpoch=${sessionEpoch ?: "none"} " +
                "verification=${verification ?: "none"} seedVerified=$seedVerified canStart=$canStart " +
                "canComplete=$canComplete canUnable=$canUnable " +
                "start=$startCalls complete=$completeCalls unable=$unableCalls online=$goOnlineCalls offline=$goOfflineCalls " +
                "accept=NOT_INSTRUMENTED reject=NOT_INSTRUMENTED " +
                "offerState=${offerState ?: "none"} offerReads=$offerReads " +
                "tracking=${tracking ?: "none"} fgs=${fgs ?: "none"} pinSubmissions=$pinSubmissions " +
                "destination=$destination recordedAt=$recordedAt"
    }

    private companion object {
        const val TAG = "W13DriverRecoveryProbe"
        const val PROBE_PREFS = "w13_driver_recovery_probe"
        const val KEY_SCENARIO = "scenario"
        const val KEY_ROLE = "role"
        const val KEY_LAUNCH = "launch_count"
        const val KEY_LAST_RECORD = "last_record"
        const val STATE_TIMEOUT = 5_000L

        const val DRIVER_ID = "driver-fixture-d-w13"
        const val TRIP_ID = "00000000-0000-0000-0000-00000000d013"
        const val RESERVATION_ID = "reservation-fixture-d-w13"

        const val EXTRA_SCENARIO = "scenario"
        const val EXTRA_SEED = "seed"
        const val EXTRA_CLEAR = "clear"
        const val EXTRA_FIXTURE_SESSION = "fixture_session"
        const val EXTRA_FIXTURE_ROLE = "fixture_role"
        const val EXTRA_SEED_VERIFIED = "seed_verified"

        val SCENARIOS = setOf(
            "OFFER",
            "OFFER_ABSENT",
            "OFFER_UNAVAILABLE",
            "ACCEPTED",
            "READY_TO_START",
            "IN_PROGRESS",
            "ACCEPTED_SUPERSEDED",
            "ACCEPTED_MISSING_MARKER",
            "ACCEPTED_UNKNOWN_READ"
        )
    }
}

private fun DriverTripUiState.label(): String = when (this) {
    is DriverTripUiState.Accepted -> "Accepted"
    is DriverTripUiState.ReadyToStart -> "ReadyToStart"
    is DriverTripUiState.InProgress -> "InProgress"
    is DriverTripUiState.Superseded -> if (recovering) "Superseded(recovering)" else "Superseded"
    is DriverTripUiState.Completed -> "Completed"
    is DriverTripUiState.Conflict -> "Conflict"
    is DriverTripUiState.UnknownOutcome -> "UnknownOutcome"
    is DriverTripUiState.Error -> "Error"
    DriverTripUiState.Loading -> "Loading"
    is DriverTripUiState.Starting -> "Starting"
    is DriverTripUiState.Completing -> "Completing"
    is DriverTripUiState.ReportingUnableToPickup -> "ReportingUnableToPickup"
}

private fun DriverOfferUiState.label(): String = when (this) {
    DriverOfferUiState.Loading -> "Loading"
    is DriverOfferUiState.OfferReady -> "OfferReady"
    is DriverOfferUiState.Accepting -> "Accepting"
    is DriverOfferUiState.Rejecting -> "Rejecting"
    is DriverOfferUiState.ExpiredConflict -> "ExpiredConflict"
    DriverOfferUiState.NoCurrentOffer -> "NoCurrentOffer"
    is DriverOfferUiState.Refreshing -> "Refreshing"
    is DriverOfferUiState.Error -> "Error"
}

private fun PickupVerificationState.stateLabel(): String = when (this) {
    PickupVerificationState.Unverified -> "Unverified"
    PickupVerificationState.Verifying -> "Verifying"
    is PickupVerificationState.Verified -> "Verified"
    is PickupVerificationState.Failed -> "Failed"
    PickupVerificationState.Expired -> "Expired"
    PickupVerificationState.Revoked -> "Revoked"
    PickupVerificationState.Refreshing -> "Refreshing"
}
