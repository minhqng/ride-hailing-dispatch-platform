package dev.ridehailing.mobile.debug

import android.content.Context
import android.os.Bundle
import android.os.Process
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavController
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import dev.ridehailing.mobile.RideHailingApp
import dev.ridehailing.mobile.di.AppContainer
import dev.ridehailing.mobile.domain.auth.*
import dev.ridehailing.mobile.domain.driver.*
import dev.ridehailing.mobile.domain.driver.offer.*
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.*
import dev.ridehailing.mobile.navigation.RideHailingNavHost
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import dev.ridehailing.mobile.presentation.navigation.*
import dev.ridehailing.mobile.presentation.startup.StartupRecoveryCoordinator
import dev.ridehailing.mobile.presentation.startup.StartupRecoveryPlan
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

/** Debug-only canonical fixtures; all rendered navigation and ViewModels are production composition. */
class DriverRecoveryProbeActivity : ComponentActivity() {
    private val prefs by lazy { getSharedPreferences("driver_navigation_fixture", Context.MODE_PRIVATE) }
    private var phase = "startup"
    private var launch = 0
    private lateinit var source: JSONObject
    private var driverReads = 0
    private var tripReads = 0
    private var offerReads = 0
    private val mutations = mutableMapOf("start" to 0, "complete" to 0, "unable" to 0, "online" to 0, "offline" to 0)
    private lateinit var fixture: AppContainer

    private fun event(kind: String, vararg fields: Pair<String, Any?>) {
        val record = JSONObject().put("kind", kind).put("launch", launch).put("pid", Process.myPid())
            .put("phase", phase).put("fixtureAuthority", true)
        fields.forEach { record.put(it.first, it.second ?: JSONObject.NULL) }
        Log.i(TAG, record.toString())
    }
    private fun mutate(name: String): Result<Nothing> {
        mutations[name] = (mutations[name] ?: 0) + 1
        event("mutation", "operation" to name, "count" to mutations[name])
        return Result.failure(UnsupportedOperationException("Recovery must not dispatch a business command"))
    }
    private fun id(name: String) = source.getString(name)
    private fun assigned(scenario: String): Boolean = scenario !in setOf("OFFER", "OFFER_UNAVAILABLE", "MISSING_MARKER") &&
        !(launch > 1 && scenario in setOf("SUPERSEDED", "TERMINAL"))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            val production = (application as RideHailingApp).container
            if (intent.getBooleanExtra("seed", false)) {
                val scenario = requireNotNull(intent.getStringExtra("scenario"))
                require(scenario in SCENARIOS)
                val generated = JSONObject().put("scenario", scenario).put("driverId", "fixture-" + UUID.randomUUID())
                    .put("tripId", UUID.randomUUID().toString()).put("reservationId", UUID.randomUUID().toString())
                    .put("sessionId", UUID.randomUUID().toString()).put("round", 3).put("driverVersion", 4)
                    .put("tripVersion", 12).put("role", if (scenario == "WRONG_ROLE") "RIDER" else "DRIVER")
                prefs.edit().clear().putString("canonical", generated.toString()).commit()
                production.recoveryPreferencesRepository.clearAll()
                if (scenario !in setOf("MISSING_MARKER", "MARKERLESS_ASSIGNMENT")) {
                    production.recoveryPreferencesRepository.setActiveTripId(generated.getString("tripId"))
                }
                val store = production.driverLifecycleSessionStore
                val generation = store.bindAuthenticatedDriver(generated.getString("driverId"))
                val recovery = store.pendingRecovery(0, 4, generation)
                store.adoptGrant(recovery.requestId, generated.getString("sessionId"), 2, generation)
            }
            source = JSONObject(requireNotNull(prefs.getString("canonical", null)))
            launch = prefs.getInt("launch", 0) + 1
            prefs.edit().putInt("launch", launch).commit()
            val scenario = id("scenario")
            if (launch > 1 && scenario == "CANONICAL_CHANGE") {
                source.put("tripId", UUID.randomUUID().toString()).put("reservationId", UUID.randomUUID().toString())
                    .put("round", 4).put("tripVersion", 15)
            }
            val auth = object : AuthRepository {
                override suspend fun getSessionState() = SessionState.Authenticated(UserRole.valueOf(id("role")))
                override suspend fun login(accountIdentifier: String) = Result.failure<UserRole>(UnsupportedOperationException())
                override suspend fun logout() { production.authRepository.logout() }
            }
            val driverRepository = object : DriverRepository {
                override suspend fun getDriverState(): Result<DriverState> {
                    driverReads++
                    if (launch > 1 && scenario == "UNKNOWN_READ") {
                        event("driverRead", "outcome" to "unavailable")
                        return Result.failure(IOException("Controlled canonical read unavailable"))
                    }
                    val active = assigned(scenario)
                    val state = DriverState(id("driverId"), when {
                        !active -> DriverStatus.AVAILABLE
                        scenario == "IN_PROGRESS" -> DriverStatus.ON_TRIP
                        else -> DriverStatus.RESERVED
                    }, source.getInt("driverVersion"), if (active) id("tripId") else null,
                        if (active) id("reservationId") else null, 2)
                    val grant = production.driverLifecycleSessionStore.snapshot()
                    event("driverRead", "driverId" to state.driverId, "tripId" to state.currentTripId,
                        "reservationId" to state.currentReservationId, "version" to state.version,
                        "sessionId" to grant?.sessionId, "epoch" to state.sessionEpoch, "role" to id("role"))
                    return Result.success(state)
                }
                override suspend fun goOnline(): Result<DriverState> = mutate("online")
                override suspend fun goOffline(): Result<DriverState> = mutate("offline")
            }
            val tripRepository = object : TripRepository {
                private fun read(requested: String?): Result<TripSnapshot?> {
                    tripReads++
                    if (launch > 1 && scenario == "UNKNOWN_READ") return Result.failure(IOException("Unavailable"))
                    val state = when {
                        scenario == "IN_PROGRESS" -> "IN_PROGRESS"
                        scenario == "READY_TO_START" -> "READY_TO_START"
                        launch > 1 && scenario == "TERMINAL" -> "COMPLETED"
                        else -> "DRIVER_ACCEPTED"
                    }
                    val returnedId = if (launch > 1 && scenario == "CHANGED_IDENTITY") UUID.randomUUID().toString() else id("tripId")
                    val trip = TripSnapshot(returnedId, state, source.getLong("tripVersion"), GeoPoint(0.0, 0.0),
                        GeoPoint(0.0, 0.0), 100, "VND", source.getInt("round"), id("driverId"), id("reservationId"),
                        scenario in setOf("READY_TO_START", "IN_PROGRESS"), "2026-11-25T00:00:00Z", "2026-11-25T00:00:00Z")
                    event("tripRead", "requestedTripId" to requested, "tripId" to trip.tripId,
                        "driverId" to trip.assignedDriverId, "reservationId" to trip.reservationId,
                        "round" to trip.matchingRound, "version" to trip.statusVersion, "state" to trip.state)
                    return Result.success(trip)
                }
                override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(null)
                override suspend fun getTripById(tripId: String) = read(tripId)
                override suspend fun getDriverTripById(tripId: String) = read(tripId)
                override suspend fun createRide(pickup: GeoPoint, dropoff: GeoPoint, idempotencyKey: String): Result<TripSnapshot> = mutate("create")
                override suspend fun cancelTrip(tripId: String, expectedVersion: Long): Result<TripSnapshot> = mutate("cancel")
                override suspend fun startTrip(tripId: String, expectedVersion: Long, driverId: String, reservationId: String, pickupChallengeId: String?): Result<TripSnapshot> = mutate("start")
                override suspend fun completeTrip(tripId: String, expectedVersion: Long, driverId: String, reservationId: String): Result<TripSnapshot> = mutate("complete")
                override suspend fun reportUnableToPickup(tripId: String, expectedVersion: Long, driverId: String, reservationId: String, matchingRound: Int): Result<TripSnapshot> = mutate("unable")
            }
            fixture = object : AppContainer by production {
                override val sessionProvider = auth
                override val authRepository = auth
                override val driverRepository = driverRepository
                override val tripRepository = tripRepository
                override val driverOfferRepository = object : DriverOfferRepository {
                    override suspend fun getCurrentOffer(): Result<DriverOfferRef?> {
                    offerReads++
                    event("offerRead", "count" to offerReads)
                    return if (scenario == "OFFER_UNAVAILABLE") Result.failure(IOException("Current Offer unavailable"))
                    else Result.success(DriverOfferRef(id("tripId")))
                    }
                }
                // These are reference-only Offer fixtures. They never grant an actionable Accept context.
                override val driverAcceptContextRepository = DriverAcceptContextRepository { null }
            }
            lifecycleScope.launch {
                fixture.driverAcceptCommands!!.dispatchCount.collect { event("acceptDispatch", "count" to it) }
            }
            val coordinator = StartupRecoveryCoordinator(auth, production.recoveryPreferencesRepository, tripRepository, driverRepository)
            val plan = if (launch > 1 && scenario == "REFETCH_SKIPPED") StartupRecoveryPlan.DriverDefault(true, id("tripId"))
                else coordinator.resolveStartupDestination()
            event("startup", "plan" to plan.toString(), "driverReads" to driverReads,
                "tripReads" to tripReads, "role" to id("role"),
                "sessionId" to production.driverLifecycleSessionStore.snapshot()?.sessionId)
            phase = "navigation"
            setContent {
                RideHailingTheme {
                    val nav = rememberNavController()
                    DisposableEffect(nav) {
                        val listener = NavController.OnDestinationChangedListener { controller, destination, _ ->
                            val route = when {
                                destination.hasRoute<DriverHome>() -> "DriverHome"
                                destination.hasRoute<DriverTrip>() -> "DriverTrip"
                                destination.hasRoute<DriverOffer>() -> "DriverOffer"
                                else -> destination.route ?: "none"
                            }
                            val argument = if (destination.hasRoute<DriverTrip>()) controller.currentBackStackEntry?.toRoute<DriverTrip>()?.tripId else null
                            event("navigation", "route" to route, "tripArgument" to argument,
                                "acceptDispatches" to fixture.driverAcceptCommands?.dispatchCount?.value,
                                "mutations" to JSONObject(mutations),
                                "tracking" to fixture.driverTrackingSession.coordinator.trackingState.value.toString())
                        }
                        nav.addOnDestinationChangedListener(listener)
                        onDispose { nav.removeOnDestinationChangedListener(listener) }
                    }
                    Column(Modifier.fillMaxSize()) {
                        Text("Contract fixture ? production navigation; not authenticated backend")
                        if (scenario in setOf("OFFER", "OFFER_UNAVAILABLE")) {
                            TextButton(onClick = { nav.navigate(DriverOffer(id("tripId"))) }) { Text("Contract fixture: open offer") }
                        }
                        RideHailingNavHost(Modifier.weight(1f), navController = nav,
                            sessionState = SessionState.Authenticated(UserRole.valueOf(id("role"))),
                            appContainer = fixture, startupPlan = plan, validateStartupPlan = coordinator::validateForNavigation)
                    }
                }
            }
        }
    }
    companion object {
        const val TAG = "DriverNavigationProof"
        val SCENARIOS = setOf("OFFER", "OFFER_UNAVAILABLE", "ACCEPTED", "READY_TO_START", "IN_PROGRESS",
            "MISSING_MARKER", "MARKERLESS_ASSIGNMENT", "SUPERSEDED", "UNKNOWN_READ", "WRONG_ROLE",
            "CHANGED_IDENTITY", "REFETCH_SKIPPED", "TERMINAL", "CANONICAL_CHANGE")
    }
}
