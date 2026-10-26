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
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import dev.ridehailing.mobile.presentation.startup.StartupRecoveryCoordinator
import dev.ridehailing.mobile.presentation.startup.StartupRecoveryPlan
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * DEBUG-ONLY process-kill recovery probe (D-W09-09).
 *
 * The harness proves the durable half of the W09 recovery model across an
 * actual force-stop: DataStore survives, the canonical refetch re-runs in a
 * new PID, and no CreateRide/CancelRide mutation is issued. It deliberately
 * does not claim production authenticated recovery:
 *
 * - Default mode uses the real production [SessionProvider]. Production
 *   Identity is fail-closed, so the plan is RequireAuthentication.
 * - `--ez fixture_session true` uses a DEBUG-ONLY simulated Rider session so
 *   the startup coordinator's recovery path can be exercised end to end.
 * - The "backend" is a local SharedPreferences fixture, never a live service;
 *   it is labelled as such in the UI and log.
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
        val clear = intent.getBooleanExtra(EXTRA_CLEAR, false)
        val fixtureSession = intent.getBooleanExtra(EXTRA_FIXTURE_SESSION, false)

        lifecycleScope.launch {
            val container = (application as RideHailingApp).container
            val recovery = container.recoveryPreferencesRepository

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

            val launch = prefs.getInt(KEY_LAUNCH_COUNT, 0) + 1
            prefs.edit().putInt(KEY_LAUNCH_COUNT, launch).commit()

            val markerBefore = recovery.activeTripId.first()
            val fixtureTripId = prefs.getString(KEY_FIXTURE_TRIP, null)
            val fixtureState = prefs.getString(KEY_FIXTURE_STATE, "IN_PROGRESS") ?: "IN_PROGRESS"
            val mutations = MutationCounters()
            val fixtureTrips = FixtureTripRepository(fixtureTripId, fixtureState, mutations)
            val sessionProvider: SessionProvider =
                if (fixtureSession) FixtureRiderSessionProvider else container.sessionProvider
            val session = sessionProvider.getSessionState()
            val plan = StartupRecoveryCoordinator(
                sessionProvider = sessionProvider,
                recoveryPreferencesRepository = recovery,
                tripRepository = fixtureTrips,
                driverRepository = null
            ).resolveStartupDestination()
            val markerAfter = recovery.activeTripId.first()

            val probe = ProbeRecord(
                mode = if (fixtureSession) MODE_FIXTURE else MODE_PRODUCTION,
                pid = Process.myPid(),
                launch = launch,
                session = session.toString(),
                markerBefore = markerBefore,
                markerAfter = markerAfter,
                plan = plan.toString(),
                canonicalTripId = canonicalTripId(plan),
                fixtureTripId = fixtureTripId,
                fixtureState = fixtureState,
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
                        Text(
                            "Mutation calls: create=${probe.createCalls} cancel=${probe.cancelCalls}",
                            style = MaterialTheme.typography.bodyMedium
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
        val createCalls: Int,
        val cancelCalls: Int,
        val recordedAt: String
    ) {
        fun logLine(): String =
            "W09_PROCESS_KILL_PROBE mode=$mode pid=$pid launch=$launch " +
                "session=$session markerBefore=$markerBefore markerAfter=$markerAfter " +
                "plan=$plan canonical=$canonicalTripId fixture=$fixtureTripId " +
                "state=$fixtureState creates=$createCalls cancels=$cancelCalls " +
                "recordedAt=$recordedAt"
    }

    private class MutationCounters {
        val createCalls = AtomicInteger()
        val cancelCalls = AtomicInteger()
    }

    private class FixtureTripRepository(
        private val tripId: String?,
        private val state: String,
        private val mutations: MutationCounters
    ) : TripRepository {

        override suspend fun getActiveTrip(): Result<TripSnapshot?> =
            Result.success(snapshot())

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
        const val KEY_LAST_RECORD = "last_record"
        const val KEY_LAST_PID = "last_pid"
        const val KEY_LAST_LAUNCH = "last_launch"

        const val MODE_FIXTURE = "fixture_session (DEBUG-ONLY simulated auth)"
        const val MODE_PRODUCTION = "production_session (fail-closed)"

        const val EXTRA_SEED_MARKER = "seed_marker"
        const val EXTRA_SEED_FIXTURE_TRIP = "seed_fixture_trip"
        const val EXTRA_SEED_FIXTURE_STATE = "seed_fixture_state"
        const val EXTRA_FIXTURE_SESSION = "fixture_session"
        const val EXTRA_CLEAR = "clear"
    }
}
