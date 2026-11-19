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
import dev.ridehailing.mobile.domain.driver.LocationPrecision
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import dev.ridehailing.mobile.presentation.platform.tracking.DriverTrackingCoordinator
import dev.ridehailing.mobile.service.LocationForegroundService
import dev.ridehailing.mobile.presentation.startup.StartupRecoveryCoordinator
import dev.ridehailing.mobile.presentation.startup.StartupRecoveryPlan
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * DEBUG-ONLY process-kill recovery probe (D-W09-09; rider-state scenarios
 * added for D-W13-01/02/03).
 *
 * The harness proves the durable half of the W09 recovery model across an
 * actual force-stop: the persisted recovery pointer (Rider: DataStore) and
 * the driver fixture seed keys (SharedPreferences) survive, the canonical
 * refetch re-runs in a new PID, and no CreateRide/CancelRide mutation is
 * issued. It deliberately
 * does not claim production authenticated recovery:
 *
 * - Default mode uses the real production [SessionProvider]. Production
 *   Identity is fail-closed, so the plan is RequireAuthentication.
 * - `--ez fixture_session true` uses a DEBUG-ONLY simulated Rider session so
 *   the startup coordinator's recovery path can be exercised end to end.
 * - The "backend" is a local SharedPreferences fixture, never a live service;
 *   it is labelled as such in the UI and log.
 *
 * Rider-state scenarios (D-W13-02, D-W13-03) seed an explicit fixture state
 * via `seed_fixture_state`. Only the states this app already maps in
 * `RiderActiveTripUiState` (`IN_PROGRESS`, MATCHING, RECOVERING) are accepted;
 * anything else fails the launch instead
 * of silently degrading to IN_PROGRESS. The state reported as `refetched` is
 * the one actually served by the fixture repository during the canonical
 * active-trip read the recovery resolution performed — not the pre-seeded
 * preference string. MATCHING here proves app-side recovery only; the
 * server matching lifecycle remains a Member A dependency. RECOVERING here
 * does not validate or fabricate any rescue signature.
 *
 * The Activity is scaffolded only in `app/src/debug`, is excluded from release,
 * and never bypasses the production session path unless the explicit fixture
 * extra is supplied.
 *
 * Script: `android/scripts/w09-process-kill-proof.ps1`.
 */
class ProcessKillRecoveryProbeActivity : ComponentActivity() {

    private val prefs by lazy {
        getSharedPreferences(PROBE_PREFS, Context.MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val seedMarker = intent.getStringExtra(EXTRA_SEED_MARKER)
        val seedFixtureTrip = intent.getStringExtra(EXTRA_SEED_FIXTURE_TRIP)
        val seedFixtureState = intent.getStringExtra(EXTRA_SEED_FIXTURE_STATE)
        val seedDriverState = intent.getStringExtra(EXTRA_SEED_DRIVER_STATE)
        val seedDriverId = intent.getStringExtra(EXTRA_SEED_DRIVER_ID)
        val clear = intent.getBooleanExtra(EXTRA_CLEAR, false)
        val fixtureSession = intent.getBooleanExtra(EXTRA_FIXTURE_SESSION, false)
        // DEBUG-ONLY D-W13-04 active-FGS boundary mode: without this extra
        // the probe never starts capture or the foreground service.
        val startTracking = intent.getBooleanExtra(EXTRA_START_TRACKING, false)

        if (seedDriverState != null && seedDriverState.isBlank()) {
            // A blank driver seed is never interpreted as "no seed": the
            // harness failed to supply a state and the scenario must fail
            // closed rather than fabricate a driver session.
            throw IllegalArgumentException("seed_driver_state must not be blank when provided.")
        }

        lifecycleScope.launch {
            val container = (application as RideHailingApp).container
            val recovery = container.recoveryPreferencesRepository

            if (seedFixtureState != null && seedFixtureState !in KNOWN_RIDER_STATES) {
                // An unrecognized seed would silently degrade to IN_PROGRESS and
                // fabricate exactly the scenario the caller tried to prove (D-W13-02/03).
                throw IllegalArgumentException(
                    "Unsupported rider fixture state: $seedFixtureState. " +
                        "Known states: $KNOWN_RIDER_STATES (mapped by RiderActiveTripMapper)."
                )
            }

            if (seedDriverState != null && seedDriverState !in KNOWN_DRIVER_STATES) {
                // An unrecognized driver seed would silently degrade the driver
                // session and fabricate exactly the scenario the caller tried
                // to prove (D-W13-04).
                throw IllegalArgumentException(
                    "Unsupported driver fixture state: $seedDriverState. " +
                        "Known states: $KNOWN_DRIVER_STATES (mapped by DriverStateMapper)."
                )
            }
            if (seedDriverId != null && seedDriverId.isBlank()) {
                throw IllegalArgumentException("seed_driver_id must not be blank when provided.")
            }

            if (clear) {
                recovery.clearAll()
                prefs.edit().clear().commit()
                Log.i(TAG, "cleared probe marker and fixture")
            }
            seedMarker?.let { recovery.setActiveTripId(it) }
            if (seedFixtureTrip != null || seedFixtureState != null) {
                prefs.edit().apply {
                    if (seedFixtureTrip != null) putString(KEY_FIXTURE_TRIP, seedFixtureTrip)
                    if (seedFixtureState != null) putString(KEY_FIXTURE_STATE, seedFixtureState)
                }.commit()
            }
            if (seedDriverState != null || seedDriverId != null) {
                prefs.edit().apply {
                    if (seedDriverState != null) putString(KEY_SEED_DRIVER_STATE, seedDriverState)
                    if (seedDriverId != null) putString(KEY_SEED_DRIVER_ID, seedDriverId)
                }.commit()
            }

            val launch = prefs.getInt(KEY_LAUNCH_COUNT, 0) + 1
            prefs.edit().putInt(KEY_LAUNCH_COUNT, launch).commit()

            val markerBefore = recovery.activeTripId.first()
            val fixtureTripId = prefs.getString(KEY_FIXTURE_TRIP, null)
            val fixtureState = prefs.getString(KEY_FIXTURE_STATE, "IN_PROGRESS") ?: "IN_PROGRESS"
            val seedDriverState = prefs.getString(KEY_SEED_DRIVER_STATE, null)
            val seedDriverId = prefs.getString(KEY_SEED_DRIVER_ID, null)
            val mutations = MutationCounters()
            val fixtureTrips = FixtureTripRepository(fixtureTripId, fixtureState, mutations)
            val driverSeed = if (seedDriverState != null) {
                DriverState(
                    driverId = seedDriverId ?: "driver-fixture-01",
                    status = DriverStatus.valueOf(seedDriverState),
                    version = 1,
                    sessionEpoch = 1L
                )
            } else {
                null
            }
            val driverFixture = driverSeed?.let { FixtureDriverRepository(it, mutations) }
            val sessionProvider: SessionProvider =
                when {
                    fixtureSession && seedDriverState != null -> FixtureDriverSessionProvider
                    fixtureSession -> FixtureRiderSessionProvider
                    else -> container.sessionProvider
                }
            val session = sessionProvider.getSessionState()
            // Driver-mode process-local truth: a fresh coordinator in the
            // relaunched process that capture was never requested from. Its
            // observed state is Stopped; nothing else is claimed. OS-level
            // FGS state is a host dumpsys receipt, not an app-side value.
            //
            // start_tracking=true (DEBUG-ONLY, D-W13-04 active-FGS boundary)
            // starts REAL capture on this fresh coordinator with a debug-only
            // single-sample source and NO uploader (nothing reaches any
            // backend), then starts the real production location foreground
            // service from this foreground activity - the same legal
            // sequence the production NavHost uses (Running -> Start while
            // foreground). Its receipt reports the actual coordinator state
            // and whether the foreground service accepted the start.
            var coordinatorForReceipt: DriverTrackingCoordinator? = null
            var fgsStarted = false
            var fgsStartFailure: String? = null
            var sampleArrived = false
            if (seedDriverState != null && startTracking) {
                val debugSource = object : dev.ridehailing.mobile.domain.location.DriverLocationSource {
                    override fun updates(
                        config: dev.ridehailing.mobile.domain.location.LocationCaptureConfig
                    ): kotlinx.coroutines.flow.Flow<dev.ridehailing.mobile.domain.location.LocationSample> =
                        kotlinx.coroutines.flow.flow {
                            // One deterministic fixture sample proves the
                            // collector is genuinely consuming, then holds.
                            kotlinx.coroutines.delay(200)
                            emit(
                                dev.ridehailing.mobile.domain.location.LocationSample(
                                    messageId = "w13-active-fgs-fixture",
                                    deviceSessionId = "driver-fixture-d-w13-04",
                                    sequenceNo = 0L,
                                    latitude = 10.772,
                                    longitude = 106.698,
                                    capturedAt = android.os.SystemClock.elapsedRealtime(),
                                    sessionEpoch = 1L
                                )
                            )
                            kotlinx.coroutines.awaitCancellation()
                        }
                }
                val coordinator = DriverTrackingCoordinator(debugSource)
                coordinatorForReceipt = coordinator
                val prerequisitesMet = coordinator.canStartTracking(
                    permissionState = dev.ridehailing.mobile.domain.driver.PermissionState.Granted(
                        dev.ridehailing.mobile.domain.driver.LocationPrecision.PRECISE
                    ),
                    locationServiceState = dev.ridehailing.mobile.domain.driver.LocationServiceState.Enabled
                )
                val locationPermissionGranted = androidx.core.content.ContextCompat.checkSelfPermission(
                    this@ProcessKillRecoveryProbeActivity, android.Manifest.permission.ACCESS_FINE_LOCATION
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                if (prerequisitesMet && locationPermissionGranted) {
                    coordinator.startTracking(lifecycleScope)
                    val running = kotlinx.coroutines.withTimeoutOrNull(5_000) {
                        coordinator.trackingState.first { it is TrackingState.Running }
                    } as? TrackingState.Running
                    if (running != null) {
                        LocationForegroundService.start(this@ProcessKillRecoveryProbeActivity, running.sessionId)
                        // Receipt honesty: fgsStarted reflects the service's own
                        // observed foreground state (same-process StateFlow),
                        // not merely that startForegroundService() returned.
                        // The OS-level truth is the host dumpsys receipt.
                        val serviceRunning = kotlinx.coroutines.withTimeoutOrNull(3_000) {
                            LocationForegroundService.isServiceRunning.first { it }
                        }
                        if (serviceRunning == true) {
                            fgsStarted = true
                        } else {
                            fgsStartFailure = LocationForegroundService.startFailure.value?.message
                                ?: "service did not report foreground state within 3s"
                        }
                        // Wait briefly for the collector to consume the fixture sample.
                        kotlinx.coroutines.withTimeoutOrNull(2_000) {
                            coordinator.lastSample.first { it != null }
                        }
                        sampleArrived = coordinator.lastSample.value != null
                    }
                }
            }
            val driverTrackingState: String? = when {
                coordinatorForReceipt != null -> coordinatorForReceipt.trackingState.value.toString()
                seedDriverState != null -> TrackingState.Stopped.toString()
                else -> null
            }
            val plan = StartupRecoveryCoordinator(
                sessionProvider = sessionProvider,
                recoveryPreferencesRepository = recovery,
                tripRepository = fixtureTrips,
                driverRepository = driverFixture
            ).resolveStartupDestination()
            val markerAfter = recovery.activeTripId.first()

            // Driver canonical-read observations are captured only after the
            // coordinator resolution: driverReadCount and the returned state
            // describe the getDriverState invocations the resolution actually
            // executed, never the stored seed. Unset observations (no read)
            // stay null, so a fail-closed launch cannot borrow the seeded
            // identity for its receipt.
            val driverReadCount = driverFixture?.driverReadCount() ?: 0
            val driverStateServed = driverFixture?.lastReturnedState()?.status?.toString()

            val probe = ProbeRecord(
                mode = when {
                    fixtureSession && seedDriverState != null -> MODE_DRIVER
                    fixtureSession -> MODE_FIXTURE
                    else -> MODE_PRODUCTION
                },
                pid = Process.myPid(),
                launch = launch,
                session = session.toString(),
                markerBefore = markerBefore,
                markerAfter = markerAfter,
                plan = plan.toString(),
                canonicalTripId = canonicalTripId(plan),
                fixtureTripId = fixtureTripId,
                fixtureState = fixtureState,
                driverId = seedDriverId,
                driverState = seedDriverState,
                sessionEpoch = driverSeed?.sessionEpoch,
                driverStateServed = driverStateServed,
                driverReadCount = driverReadCount,
                localTrackingState = driverTrackingState,
                fgsStarted = fgsStarted,
                fgsStartFailure = fgsStartFailure,
                sampleArrived = sampleArrived,
                goOnlineCount = mutations.goOnlineCalls.get(),
                goOfflineCount = mutations.goOfflineCalls.get(),
                refetchedState = fixtureTrips.lastServedActiveState(),
                createCalls = mutations.createCalls.get(),
                cancelCalls = mutations.cancelCalls.get(),
                recordedAt = Instant.now().toString()
            )
            prefs.edit()
                .putString(KEY_LAST_RECORD, probe.logLine())
                .putInt(KEY_LAST_PID, probe.pid)
                .putInt(KEY_LAST_LAUNCH, probe.launch)
                .commit()
            Log.i(TAG, probe.logLine())
            render(probe)
        }
    }

    private fun render(probe: ProbeRecord) {
        setContent {
            RideHailingTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("W09 Process-Kill Probe", style = MaterialTheme.typography.headlineSmall)
                        Text("Mode: ${probe.mode}", style = MaterialTheme.typography.bodyMedium)
                        Text("PID: ${probe.pid}", style = MaterialTheme.typography.bodyMedium)
                        Text("Launch: ${probe.launch}", style = MaterialTheme.typography.bodyMedium)
                        Text("Session: ${probe.session}", style = MaterialTheme.typography.bodyMedium)
                        Text("Marker before: ${probe.markerBefore}", style = MaterialTheme.typography.bodyMedium)
                        Text("Plan: ${probe.plan}", style = MaterialTheme.typography.bodyMedium)
                        Text("Canonical trip: ${probe.canonicalTripId}", style = MaterialTheme.typography.bodyMedium)
                        Text("Marker after: ${probe.markerAfter}", style = MaterialTheme.typography.bodyMedium)
                        Text("Fixture trip: ${probe.fixtureTripId}", style = MaterialTheme.typography.bodyMedium)
                        Text("Fixture state: ${probe.fixtureState}", style = MaterialTheme.typography.bodyMedium)
                        Text("Refetched state: ${probe.refetchedState ?: "not fetched"}", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Mutation calls: create=${probe.createCalls} cancel=${probe.cancelCalls}",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text("Tracking: ${probe.localTrackingState ?: "not started"}", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "FGS started: ${probe.fgsStarted}" + (probe.fgsStartFailure?.let { " (failed: $it)" } ?: ""),
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            "Fixture source: local SharedPreferences (non-authoritative; not a live backend)",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text("Recorded at: ${probe.recordedAt}", style = MaterialTheme.typography.bodySmall)
                        Text("PROBE_COMPLETE", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }

    private fun canonicalTripId(plan: StartupRecoveryPlan): String? = when (plan) {
        is StartupRecoveryPlan.RiderActiveTrip -> plan.tripId
        else -> null
    }

    private data class ProbeRecord(
        val mode: String,
        val pid: Int,
        val launch: Int,
        val session: String,
        val markerBefore: String?,
        val markerAfter: String?,
        val plan: String,
        val canonicalTripId: String?,
        val fixtureTripId: String?,
        val fixtureState: String,
        val driverId: String? = null,
        val driverState: String? = null,
        val driverStateServed: String? = null,
        val driverReadCount: Int = 0,
        val sessionEpoch: Long? = null,
        val localTrackingState: String? = null,
        val fgsStarted: Boolean = false,
        val fgsStartFailure: String? = null,
        val sampleArrived: Boolean = false,
        val goOnlineCount: Int = 0,
        val goOfflineCount: Int = 0,
        val refetchedState: String?,
        val createCalls: Int,
        val cancelCalls: Int,
        val recordedAt: String
    ) {
        fun logLine(): String =
            "W09_PROCESS_KILL_PROBE mode=$mode pid=$pid launch=$launch " +
                "session=$session markerBefore=$markerBefore markerAfter=$markerAfter " +
                "plan=$plan canonical=$canonicalTripId fixture=$fixtureTripId " +
                "driverId=$driverId driverState=$driverState served=$driverStateServed " +
                "driverReads=$driverReadCount " +
                "epoch=$sessionEpoch " +
                "tracking=$localTrackingState " +
                "fgs=$fgsStarted fgsFailure=$fgsStartFailure lastSample=$sampleArrived " +
                "goOnline=$goOnlineCount goOffline=$goOfflineCount " +
                "state=$fixtureState refetched=$refetchedState " +
                "creates=$createCalls cancels=$cancelCalls " +
                "recordedAt=$recordedAt"
    }

    /**
     * DEBUG-ONLY simulated Driver session for the D-W13-04 scenarios.
     * Mirrors [FixtureRiderSessionProvider]: never wired into production.
     */
    private object FixtureDriverSessionProvider : SessionProvider {
        override suspend fun getSessionState(): SessionState =
            SessionState.Authenticated(UserRole.DRIVER)
    }

    /**
     * DEBUG-ONLY in-memory [DriverRepository] fixture, mirroring the
     * [FixtureTripRepository] pattern. The driver seeding path never issues
     * GoOnline/GoOffline/readvergence mutations from the recovery resolution
     * itself; counters prove the absence of illegal business commands.
     */
    private class FixtureDriverRepository(
        private val seed: DriverState,
        private val mutations: MutationCounters
    ) : DriverRepository {
        private var state: DriverState = seed
        private val driverReadCount = AtomicInteger()
        private val lastReturnedState = AtomicReference<DriverState?>(null)

        /**
         * State the last [getDriverState] invocation actually returned, unset
         * until a read executes. This is deliberately distinct from [state]:
         * the stored seed is what the scenario planted, while the returned
         * value is what a canonical refetch really served.
         */
        fun lastReturnedState(): DriverState? = lastReturnedState.get()

        /** Number of [getDriverState] invocations this fixture observed. */
        fun driverReadCount(): Int = driverReadCount.get()

        override suspend fun getDriverState(): Result<DriverState> {
            driverReadCount.incrementAndGet()
            return Result.success(state).also { lastReturnedState.set(state) }
        }

        override suspend fun goOnline(): Result<DriverState> {
            mutations.goOnlineCalls.incrementAndGet()
            return Result.failure(
                UnsupportedOperationException(
                    "D-W13-04 probe never issues GoOnline from recovery"
                )
            )
        }

        override suspend fun goOffline(): Result<DriverState> {
            mutations.goOfflineCalls.incrementAndGet()
            return Result.failure(
                UnsupportedOperationException(
                    "D-W13-04 probe never issues GoOffline from recovery"
                )
            )
        }
    }

    private class MutationCounters {
        val createCalls = AtomicInteger()
        val cancelCalls = AtomicInteger()
        val goOnlineCalls = AtomicInteger()
        val goOfflineCalls = AtomicInteger()
    }

    private class FixtureTripRepository(
        private val tripId: String?,
        private val state: String,
        private val mutations: MutationCounters
    ) : TripRepository {

        /**
         * State actually served by the last active-trip refetch this instance
         * performed (D-W13-02/03). Recorded only in [getActiveTrip] — the
         * canonical read the recovery resolution performs — so the proof
         * reflects the refetch itself, not the seeded preference string.
         */
        private val lastServedActiveState = AtomicReference<String?>(null)

        fun lastServedActiveState(): String? = lastServedActiveState.get()

        override suspend fun getActiveTrip(): Result<TripSnapshot?> =
            Result.success(snapshot()).also { result ->
                lastServedActiveState.set(result.getOrNull()?.state)
            }

        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> =
            Result.success(snapshot()?.takeIf { it.tripId == tripId })

        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> {
            mutations.createCalls.incrementAndGet()
            return Result.failure(UnsupportedOperationException("Probe never creates a Ride"))
        }

        override suspend fun cancelTrip(
            tripId: String,
            expectedVersion: Long
        ): Result<TripSnapshot> {
            mutations.cancelCalls.incrementAndGet()
            return Result.failure(UnsupportedOperationException("Probe never cancels a Ride"))
        }

        private fun snapshot(): TripSnapshot? = tripId?.let {
            TripSnapshot(
                tripId = it,
                state = state,
                statusVersion = 12L,
                pickup = GeoPoint(10.772, 106.698),
                dropoff = GeoPoint(10.818, 106.652),
                fareAmountMinor = 185_000L,
                fareCurrency = "VND",
                matchingRound = 1,
                createdAt = "2026-10-25T09:00:00Z",
                lastUpdatedAt = "2026-10-25T09:05:00Z"
            )
        }
    }

    private object FixtureRiderSessionProvider : SessionProvider {
        override suspend fun getSessionState(): SessionState =
            SessionState.Authenticated(UserRole.RIDER)
    }

    private companion object {
        const val TAG = "W09ProcessKillProbe"
        const val PROBE_PREFS = "w09_process_kill_probe"
        const val KEY_LAUNCH_COUNT = "launch_count"
        const val KEY_FIXTURE_TRIP = "fixture_trip"
        const val KEY_FIXTURE_STATE = "fixture_state"
        const val KEY_SEED_DRIVER_STATE = "seed_driver_state"
        const val KEY_SEED_DRIVER_ID = "seed_driver_id"
        const val KEY_LAST_RECORD = "last_record"
        const val KEY_LAST_PID = "last_pid"
        const val KEY_LAST_LAUNCH = "last_launch"

        /**
         * Rider states this probe accepts as explicit scenarios (D-W13-02/03).
         * The D-W13 scenario subset of the states `RiderActiveTripMapper`
         * maps for a rider Trip; other canonical values are rejected at
         * launch instead of silently degrading to IN_PROGRESS.
         */
        val KNOWN_RIDER_STATES = setOf("IN_PROGRESS", "MATCHING", "RECOVERING")

        /**
         * Driver statuses the W13 driver scenarios may seed (D-W13-04).
         * Strict: unknown seeds fail launch (same policy as rider states).
         */
        val KNOWN_DRIVER_STATES = setOf(
            "AVAILABLE",
            "RESERVED",
            "ON_TRIP",
            "OFFLINE"
        )

        const val MODE_FIXTURE = "fixture_session (DEBUG-ONLY simulated auth)"
        const val MODE_PRODUCTION = "production_session (fail-closed)"
        const val MODE_DRIVER = "driver_session (DEBUG-ONLY simulated driver auth)"

        const val EXTRA_SEED_MARKER = "seed_marker"
        const val EXTRA_SEED_FIXTURE_TRIP = "seed_fixture_trip"
        const val EXTRA_SEED_FIXTURE_STATE = "seed_fixture_state"
        const val EXTRA_SEED_DRIVER_STATE = "seed_driver_state"
        const val EXTRA_SEED_DRIVER_ID = "seed_driver_id"
        const val EXTRA_FIXTURE_SESSION = "fixture_session"
        const val EXTRA_START_TRACKING = "start_tracking"
        const val EXTRA_CLEAR = "clear"
    }
}
