package dev.ridehailing.mobile.navigation

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import dev.ridehailing.mobile.domain.auth.SessionProvider
import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.domain.auth.UserRole
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.presentation.navigation.AuthGraph
import dev.ridehailing.mobile.presentation.navigation.DriverGraph
import dev.ridehailing.mobile.presentation.navigation.RiderGraph
import dev.ridehailing.mobile.presentation.navigation.RiderTrip
import dev.ridehailing.mobile.presentation.startup.StartupRecoveryPlan
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StartupRecoveryIntegrationTest {
    private val dispatcher = StandardTestDispatcher()
    private val stores = mutableListOf<ViewModelStore>()
    private var session: SessionState = SessionState.Authenticated(UserRole.RIDER)
    private val preferences = object : RecoveryPreferencesRepository {
        override val activeTripId = MutableStateFlow<String?>("local-pointer")
        override val lastRole = MutableStateFlow<String?>("DRIVER")
        override val safeUiPreference = MutableStateFlow<String?>(null)
        override suspend fun setActiveTripId(tripId: String?) { activeTripId.value = tripId }
        override suspend fun setLastRole(role: String?) { lastRole.value = role }
        override suspend fun setSafeUiPreference(preference: String?) {}
        override suspend fun clearActiveTripId() { error("Unconditional clear forbidden") }
        override suspend fun clearAll() { error("Startup cannot clear all preferences") }
    }
    private var tripReads = 0
    private val tripResult = CompletableDeferred<Result<TripSnapshot?>>()
    private val trips = object : TripRepository {
        override suspend fun getActiveTrip(): Result<TripSnapshot?> {
            tripReads++
            return tripResult.await()
        }
        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> =
            error("Startup uses canonical active lookup")
        override suspend fun createRide(pickup: GeoPoint, dropoff: GeoPoint, idempotencyKey: String): Result<TripSnapshot> =
            error("Startup cannot create a ride")
    }
    private var driverReads = 0
    private val drivers = object : DriverRepository {
        override suspend fun getDriverState(): Result<DriverState> {
            driverReads++
            return Result.success(DriverState("driver", DriverStatus.RESERVED, 1, currentTripId = "server-assignment"))
        }
        override suspend fun goOnline(): Result<DriverState> = error("Startup cannot go online")
        override suspend fun goOffline(): Result<DriverState> = error("Startup cannot go offline")
        override suspend fun recoverSession(): Result<DriverState> = error("Startup cannot adopt tracking grants")
    }
    private val factory get() = StartupRecoveryViewModel.Factory(
        object : SessionProvider {
            override suspend fun getSessionState() = session
        }, preferences, trips, drivers
    )

    @Before fun setup() { Dispatchers.setMain(dispatcher) }
    @After fun cleanup() {
        stores.forEach { it.clear() }
        Dispatchers.resetMain()
    }

    private fun store() = ViewModelStore().also { stores += it }
    private fun resolve(store: ViewModelStore) =
        ViewModelProvider(store, factory)[StartupRecoveryViewModel::class.java]

    private fun snapshot() = TripSnapshot(
        tripId = "server-trip", state = "MATCHING", statusVersion = 1,
        pickup = GeoPoint(10.7, 106.6), dropoff = GeoPoint(10.8, 106.7),
        fareAmountMinor = 100000, fareCurrency = "VND", matchingRound = 0,
        createdAt = "2026-10-26T00:00:00Z", lastUpdatedAt = "2026-10-26T00:00:00Z"
    )

    @Test fun `cold start waits for canonical trip and routes using server identity`() = runTest {
        val vm = resolve(store())
        dispatcher.scheduler.runCurrent()
        assertNull(vm.plan.value)
        assertEquals(1, tripReads)
        tripResult.complete(Result.success(snapshot()))
        dispatcher.scheduler.runCurrent()

        val plan = vm.plan.value!!
        assertEquals(StartupRecoveryPlan.RiderActiveTrip("server-trip"), plan)
        assertEquals(listOf(RiderGraph, RiderTrip("server-trip")), startupNavigationTargets(plan, false, AuthGraph))
        assertEquals("local-pointer", preferences.activeTripId.value)
        assertEquals(0, driverReads)
    }

    @Test fun `activity recreation reuses pending and resolved startup without another read`() = runTest {
        val retainedStore = store()
        val first = resolve(retainedStore)
        dispatcher.scheduler.runCurrent()
        assertSame(first, resolve(retainedStore))
        assertEquals(1, tripReads)
        tripResult.complete(Result.success(snapshot()))
        dispatcher.scheduler.runCurrent()
        first.markNavigationApplied()
        val recreated = resolve(retainedStore)
        assertSame(first, recreated)
        assertEquals(1, tripReads)
        assertTrue(recreated.navigationApplied.value)
        // The saved applied flag preserves a restored history/detail screen in
        // the same role graph instead of pushing the active ride over it.
        assertTrue(startupNavigationTargets(recreated.plan.value!!, recreated.navigationApplied.value, RiderGraph).isEmpty())
    }

    @Test fun `new process lifetime resolves again with new viewmodel store`() = runTest {
        tripResult.complete(Result.success(snapshot()))
        val firstStore = store()
        val first = resolve(firstStore)
        dispatcher.scheduler.runCurrent()
        first.markNavigationApplied()
        firstStore.clear()
        val nextProcess = resolve(store())
        dispatcher.scheduler.runCurrent()
        assertEquals(2, tripReads)
        assertFalse(nextProcess.navigationApplied.value)
        assertEquals(
            listOf(RiderTrip("server-trip")),
            startupNavigationTargets(nextProcess.plan.value!!, nextProcess.navigationApplied.value, RiderGraph)
        )
    }

    @Test fun `missing trusted session does not trust role hint or marker`() = runTest {
        session = SessionState.Unauthenticated
        val vm = resolve(store())
        dispatcher.scheduler.runCurrent()
        assertEquals(StartupRecoveryPlan.RequireAuthentication, vm.plan.value)
        assertEquals(0, tripReads)
        assertEquals(0, driverReads)
        assertEquals(listOf(AuthGraph), startupNavigationTargets(vm.plan.value!!, true, RiderGraph))
    }

    @Test fun `driver cold start validates state and enters graph without tracking commands`() = runTest {
        session = SessionState.Authenticated(UserRole.DRIVER)
        val vm = resolve(store())
        dispatcher.scheduler.runCurrent()
        assertEquals(StartupRecoveryPlan.DriverDefault(true, "server-assignment"), vm.plan.value)
        assertEquals(listOf(DriverGraph), startupNavigationTargets(vm.plan.value!!, false, AuthGraph))
        assertEquals(1, driverReads)
        assertEquals(0, tripReads)
    }

    @Test fun `logout after resolution invalidates plan at navigation apply`() = runTest {
        tripResult.complete(Result.success(snapshot()))
        val vm = resolve(store())
        dispatcher.scheduler.runCurrent()
        val plan = vm.plan.value!!
        session = SessionState.Unauthenticated
        val checked = vm.validateForNavigation(plan)
        assertEquals(StartupRecoveryPlan.RequireAuthentication, checked)
        assertEquals(listOf(AuthGraph), startupNavigationTargets(checked, false, RiderGraph))
        assertEquals(1, tripReads)
    }

    @Test fun `restored driver graph is replaced when startup authority is Rider`() = runTest {
        assertEquals(listOf(RiderGraph), startupNavigationTargets(StartupRecoveryPlan.RiderDefault, true, DriverGraph))
    }

    @Test fun `recreation after login validates restored graph instead of replaying initial authentication`() = runTest {
        session = SessionState.Unauthenticated
        val vm = resolve(store())
        dispatcher.scheduler.runCurrent()
        val initial = vm.plan.value!!
        assertEquals(StartupRecoveryPlan.RequireAuthentication, initial)

        session = SessionState.Authenticated(UserRole.DRIVER)
        val candidate = startupPlanForNavigation(initial, true, DriverGraph)
        val checked = vm.validateForNavigation(candidate)
        assertEquals(StartupRecoveryPlan.DriverDefault(false), checked)
        assertTrue(startupNavigationTargets(checked, true, DriverGraph).isEmpty())
        assertEquals(0, driverReads)
    }

    @Test fun `restored graph hint cannot authorize a role rejected by current session`() = runTest {
        tripResult.complete(Result.success(snapshot()))
        val vm = resolve(store())
        dispatcher.scheduler.runCurrent()
        val candidate = startupPlanForNavigation(vm.plan.value!!, true, DriverGraph)
        val checked = vm.validateForNavigation(candidate)
        assertEquals(StartupRecoveryPlan.RequireAuthentication, checked)
        assertEquals(listOf(AuthGraph), startupNavigationTargets(checked, true, DriverGraph))
    }
}
