package dev.ridehailing.mobile.presentation.rider.activetrip

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.DriverLocationSnapshot
import dev.ridehailing.mobile.domain.trip.RouteRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripRoute
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Active-trip map proofs: a route exists only after a successful routing read,
 * and the driver dot exists only while a real location read succeeds for an
 * IN_PROGRESS Trip. Terminal/other states stop location reads and hide the dot.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderActiveTripMapTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private val pickup = GeoPoint(10.776, 106.700)
    private val dropoff = GeoPoint(10.790, 106.710)

    private fun snapshot(
        state: String = "IN_PROGRESS",
        tripId: String = "trip-map-1",
    ) = TripSnapshot(
        tripId = tripId,
        state = state,
        statusVersion = 4L,
        pickup = pickup,
        dropoff = dropoff,
        fareAmountMinor = 150_000L,
        fareCurrency = "VND",
        matchingRound = 1,
        assignedDriverId = "driver-1",
        reservationId = "reservation-1",
        isPaymentAuthorized = true,
        createdAt = "2026-11-27T10:00:00Z",
        lastUpdatedAt = "2026-11-27T10:01:00Z",
    )

    private class FakeTripRepository : TripRepository {
        var snapshot: TripSnapshot? = null
        var driverLocationResult: Result<DriverLocationSnapshot?> = Result.success(null)
        var driverLocationCalls = 0
        var driverGate: CompletableDeferred<Unit>? = null

        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(snapshot)
        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> =
            Result.success(snapshot)

        override suspend fun getDriverLocation(tripId: String): Result<DriverLocationSnapshot?> {
            driverLocationCalls++
            driverGate?.await()
            return driverLocationResult
        }

        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> = throw UnsupportedOperationException()
    }

    private class FakeRouteRepository : RouteRepository {
        var result: Result<TripRoute> = Result.success(
            TripRoute(
                points = listOf(
                    GeoPoint(10.776, 106.700),
                    GeoPoint(10.783, 106.705),
                    GeoPoint(10.790, 106.710),
                ),
                distanceKm = 3.2,
                durationSeconds = 420.0,
            )
        )
        var calls = 0
        var lastPickup: GeoPoint? = null
        var lastDropoff: GeoPoint? = null

        override suspend fun getRoute(pickup: GeoPoint, dropoff: GeoPoint): Result<TripRoute> {
            calls++
            lastPickup = pickup
            lastDropoff = dropoff
            return result
        }
    }

    private class FakeRecovery : RecoveryPreferencesRepository {
        override val activeTripId: Flow<String?> = MutableStateFlow(null)
        override val lastRole: Flow<String?> = MutableStateFlow(null)
        override val safeUiPreference: Flow<String?> = MutableStateFlow(null)
        override suspend fun setActiveTripId(tripId: String?) = Unit
        override suspend fun setLastRole(role: String?) = Unit
        override suspend fun setSafeUiPreference(preference: String?) = Unit
        override suspend fun clearActiveTripId() = Unit
        override suspend fun clearAll() = Unit
    }

    @Test
    fun `successful route is exposed and not reloaded by trip polling`() = runTest(dispatcher) {
        val trips = FakeTripRepository().apply { snapshot = snapshot() }
        val routes = FakeRouteRepository()
        val viewModel = RiderActiveTripViewModel(
            tripId = "trip-map-1",
            tripRepository = trips,
            recoveryPreferencesRepository = FakeRecovery(),
            routeRepository = routes,
        )
        advanceUntilIdle()

        assertEquals(RiderTripRouteState.Loaded, viewModel.mapState.value.routeState)
        assertEquals(3, viewModel.mapState.value.routePoints.size)
        assertEquals(pickup, routes.lastPickup)
        assertEquals(dropoff, routes.lastDropoff)
        assertEquals(1, routes.calls)

        viewModel.onAction(RiderActiveTripUiAction.Poll)
        advanceUntilIdle()

        assertEquals("Polling must not refetch an already-loaded route.", 1, routes.calls)
    }

    @Test
    fun `failed route keeps markers only and retries on explicit refresh`() = runTest(dispatcher) {
        val trips = FakeTripRepository().apply { snapshot = snapshot() }
        val routes = FakeRouteRepository().apply { result = Result.failure(Exception("routing down")) }
        val viewModel = RiderActiveTripViewModel(
            tripId = "trip-map-1",
            tripRepository = trips,
            recoveryPreferencesRepository = FakeRecovery(),
            routeRepository = routes,
        )
        advanceUntilIdle()

        assertEquals(RiderTripRouteState.Unavailable, viewModel.mapState.value.routeState)
        assertTrue(viewModel.mapState.value.routePoints.isEmpty())

        viewModel.onAction(RiderActiveTripUiAction.Poll)
        advanceUntilIdle()
        assertEquals("Automatic polling must not spam a failed route read.", 1, routes.calls)

        routes.result = Result.success(
            TripRoute(
                points = listOf(pickup, dropoff),
                distanceKm = 2.0,
                durationSeconds = 300.0,
            )
        )
        viewModel.onAction(RiderActiveTripUiAction.Refresh)
        advanceUntilIdle()

        assertEquals(RiderTripRouteState.Loaded, viewModel.mapState.value.routeState)
        assertEquals(2, viewModel.mapState.value.routePoints.size)
        assertEquals(2, routes.calls)
    }

    @Test
    fun `driver dot appears only for a real 200 location while in progress`() = runTest(dispatcher) {
        val trips = FakeTripRepository().apply {
            snapshot = snapshot()
            driverLocationResult = Result.success(
                DriverLocationSnapshot(
                    driverId = "driver-1",
                    point = GeoPoint(10.780, 106.703),
                    capturedAt = "2026-11-27T10:02:00Z",
                    accuracyMeters = 5.0,
                    status = "IN_PROGRESS",
                )
            )
        }
        val viewModel = RiderActiveTripViewModel(
            tripId = "trip-map-1",
            tripRepository = trips,
            recoveryPreferencesRepository = FakeRecovery(),
            routeRepository = FakeRouteRepository(),
        )
        advanceUntilIdle()
        assertNull("No location read is issued before the lifecycle Poll.", viewModel.mapState.value.driverLocation)

        viewModel.onAction(RiderActiveTripUiAction.Poll)
        advanceUntilIdle()
        assertEquals(
            GeoPoint(10.780, 106.703),
            viewModel.mapState.value.driverLocation?.point
        )

        // 404 DRIVER_LOCATION_UNAVAILABLE -> success(null) must hide the dot.
        trips.driverLocationResult = Result.success(null)
        viewModel.onAction(RiderActiveTripUiAction.Poll)
        advanceUntilIdle()
        assertNull(viewModel.mapState.value.driverLocation)

        // Any error result also hides the dot.
        trips.driverLocationResult = Result.failure(Exception("network"))
        viewModel.onAction(RiderActiveTripUiAction.Poll)
        advanceUntilIdle()
        assertNull(viewModel.mapState.value.driverLocation)
    }

    @Test
    fun `terminal trip clears the dot and stops further location reads`() = runTest(dispatcher) {
        val trips = FakeTripRepository().apply {
            snapshot = snapshot()
            driverLocationResult = Result.success(
                DriverLocationSnapshot(
                    driverId = "driver-1",
                    point = GeoPoint(10.780, 106.703),
                )
            )
        }
        val viewModel = RiderActiveTripViewModel(
            tripId = "trip-map-1",
            tripRepository = trips,
            recoveryPreferencesRepository = FakeRecovery(),
            routeRepository = FakeRouteRepository(),
        )
        advanceUntilIdle()

        viewModel.onAction(RiderActiveTripUiAction.Poll)
        advanceUntilIdle()
        assertTrue(viewModel.mapState.value.driverLocation != null)

        trips.snapshot = snapshot(state = "COMPLETED")
        viewModel.onAction(RiderActiveTripUiAction.Refresh)
        advanceUntilIdle()
        assertNull(viewModel.mapState.value.driverLocation)
        val callsAfterTerminal = trips.driverLocationCalls

        viewModel.onAction(RiderActiveTripUiAction.Poll)
        advanceUntilIdle()
        assertEquals(callsAfterTerminal, trips.driverLocationCalls)
    }

    @Test
    fun `matching trip never polls the driver location endpoint`() = runTest(dispatcher) {
        val trips = FakeTripRepository().apply {
            snapshot = snapshot(state = "MATCHING").copy(
                assignedDriverId = null,
                reservationId = null,
            )
        }
        val viewModel = RiderActiveTripViewModel(
            tripId = "trip-map-1",
            tripRepository = trips,
            recoveryPreferencesRepository = FakeRecovery(),
            routeRepository = FakeRouteRepository(),
        )
        advanceUntilIdle()

        viewModel.onAction(RiderActiveTripUiAction.Poll)
        advanceUntilIdle()

        assertEquals(0, trips.driverLocationCalls)
        assertNull(viewModel.mapState.value.driverLocation)
    }

    @Test
    fun `late location after terminal is discarded`() = runTest(dispatcher) {
        val trips = FakeTripRepository().apply {
            snapshot = snapshot()
            driverGate = CompletableDeferred()
            driverLocationResult = Result.success(
                DriverLocationSnapshot(
                    driverId = "driver-1",
                    point = GeoPoint(10.780, 106.703),
                )
            )
        }
        val viewModel = RiderActiveTripViewModel(
            tripId = "trip-map-1",
            tripRepository = trips,
            recoveryPreferencesRepository = FakeRecovery(),
            routeRepository = FakeRouteRepository(),
        )
        advanceUntilIdle()
        viewModel.onAction(RiderActiveTripUiAction.Poll)
        advanceUntilIdle()
        assertNull("Gated read must not have produced a dot yet.", viewModel.mapState.value.driverLocation)

        trips.snapshot = snapshot(state = "COMPLETED")
        viewModel.onAction(RiderActiveTripUiAction.Refresh)
        advanceUntilIdle()

        trips.driverGate?.complete(Unit)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value is RiderActiveTripUiState.Completed)
        assertNull(viewModel.mapState.value.driverLocation)
    }
}
