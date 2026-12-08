package dev.ridehailing.mobile.presentation.driver.trip

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.RouteRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripRoute
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Driver map route proofs: the polyline exists only after a successful routing
 * read, failure/timeout keeps markers without a fabricated straight line, and
 * a canonical Trip state change or manual refresh retries the read.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DriverTripRouteTest {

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
    private val routePoints = listOf(
        GeoPoint(10.776, 106.700),
        GeoPoint(10.783, 106.705),
        GeoPoint(10.790, 106.710),
    )

    private fun snapshot(state: String = "READY_TO_START", version: Long = 4L) = TripSnapshot(
        tripId = "trip-route-1",
        state = state,
        statusVersion = version,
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

    private class FakeTripRepo(var snapshot: TripSnapshot) : TripRepository {
        var arriveCalls = 0

        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(snapshot)

        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> =
            Result.success(snapshot)

        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String,
        ): Result<TripSnapshot> = throw UnsupportedOperationException()

        override suspend fun arriveAtPickup(
            tripId: String,
            expectedVersion: Long,
            driverId: String,
            reservationId: String,
        ): Result<TripSnapshot> {
            arriveCalls++
            snapshot = snapshot.copy(
                state = "DRIVER_ARRIVED",
                statusVersion = snapshot.statusVersion + 1L,
            )
            return Result.success(snapshot)
        }
    }

    private class FakeRouteRepository : RouteRepository {
        var result: Result<TripRoute> = Result.success(
            TripRoute(points = emptyList(), distanceKm = 3.2, durationSeconds = 420.0)
        )
        var calls = 0
        var lastPickup: GeoPoint? = null
        var lastDropoff: GeoPoint? = null
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun getRoute(pickup: GeoPoint, dropoff: GeoPoint): Result<TripRoute> {
            calls++
            lastPickup = pickup
            lastDropoff = dropoff
            gate?.await()
            return result
        }
    }

    private fun viewModel(
        trips: FakeTripRepo,
        routes: RouteRepository,
    ) = DriverTripViewModel(
        tripId = "trip-route-1",
        driverId = "driver-1",
        reservationId = "reservation-1",
        tripRepository = trips,
        routeRepository = routes,
    )

    @Test
    fun `successful route is exposed from the trip pickup to the pickup target before start`() = runTest(dispatcher) {
        val trips = FakeTripRepo(snapshot())
        val routes = FakeRouteRepository().apply {
            result = Result.success(TripRoute(routePoints, 3.2, 420.0))
        }
        val viewModel = viewModel(trips, routes)
        advanceUntilIdle()

        val state = viewModel.uiState.value as DriverTripUiState.ReadyToStart
        assertEquals(DriverTripUiState.DriverTripRouteState.Loaded, state.routeState)
        assertEquals(routePoints, state.routePoints)
        // Without a local tracking fix the origin falls back to the pickup;
        // guidance targets the pickup until the trip is IN_PROGRESS.
        assertEquals(pickup, routes.lastPickup)
        assertEquals(pickup, routes.lastDropoff)
        assertEquals(1, routes.calls)
    }

    @Test
    fun `failed route keeps markers only and never fabricates a straight line`() = runTest(dispatcher) {
        val trips = FakeTripRepo(snapshot())
        val routes = FakeRouteRepository().apply {
            result = Result.failure(Exception("routing unavailable"))
        }
        val viewModel = viewModel(trips, routes)
        advanceUntilIdle()

        val state = viewModel.uiState.value as DriverTripUiState.ReadyToStart
        assertEquals(DriverTripUiState.DriverTripRouteState.Unavailable, state.routeState)
        assertTrue(state.routePoints.isEmpty())
        assertNotEquals(listOf(pickup, dropoff), state.routePoints)
        assertEquals(1, routes.calls)
    }

    @Test
    fun `route is loading until the routing read completes`() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        val trips = FakeTripRepo(snapshot())
        val routes = FakeRouteRepository().apply {
            this.gate = gate
            result = Result.success(TripRoute(routePoints, 3.2, 420.0))
        }
        val viewModel = viewModel(trips, routes)
        advanceUntilIdle()

        val loading = viewModel.uiState.value as DriverTripUiState.ReadyToStart
        assertEquals(DriverTripUiState.DriverTripRouteState.Loading, loading.routeState)
        assertTrue(loading.routePoints.isEmpty())

        gate.complete(Unit)
        advanceUntilIdle()

        val loaded = viewModel.uiState.value as DriverTripUiState.ReadyToStart
        assertEquals(DriverTripUiState.DriverTripRouteState.Loaded, loaded.routeState)
        assertEquals(routePoints, loaded.routePoints)
    }

    @Test
    fun `trip state change refetches the route without a manual refresh`() = runTest(dispatcher) {
        val trips = FakeTripRepo(snapshot(state = "DRIVER_ACCEPTED"))
        val routes = FakeRouteRepository().apply {
            result = Result.success(TripRoute(routePoints, 3.2, 420.0))
        }
        val viewModel = viewModel(trips, routes)
        advanceUntilIdle()
        assertEquals(1, routes.calls)

        viewModel.markArrived()
        advanceUntilIdle()

        assertEquals(1, trips.arriveCalls)
        val arrived = viewModel.uiState.value as DriverTripUiState.Accepted
        assertTrue(arrived.hasArrived)
        assertEquals(DriverTripUiState.DriverTripRouteState.Loaded, arrived.routeState)
        assertEquals(routePoints, arrived.routePoints)
        assertEquals(2, routes.calls)
    }

    @Test
    fun `manual refresh retries a failed route and manual retry stays available`() = runTest(dispatcher) {
        val trips = FakeTripRepo(snapshot())
        val routes = FakeRouteRepository().apply {
            result = Result.failure(Exception("timeout"))
        }
        val viewModel = viewModel(trips, routes)
        advanceUntilIdle()
        assertEquals(
            DriverTripUiState.DriverTripRouteState.Unavailable,
            (viewModel.uiState.value as DriverTripUiState.ReadyToStart).routeState
        )

        routes.result = Result.success(TripRoute(routePoints, 3.2, 420.0))
        viewModel.onAction(DriverTripUiAction.RetryRoute)
        advanceUntilIdle()

        val retried = viewModel.uiState.value as DriverTripUiState.ReadyToStart
        assertEquals(DriverTripUiState.DriverTripRouteState.Loaded, retried.routeState)
        assertEquals(routePoints, retried.routePoints)
        assertEquals(2, routes.calls)

        viewModel.onAction(DriverTripUiAction.Refresh)
        advanceUntilIdle()

        assertEquals("Manual Refresh must force a fresh route read.", 3, routes.calls)
        assertEquals(
            DriverTripUiState.DriverTripRouteState.Loaded,
            (viewModel.uiState.value as DriverTripUiState.ReadyToStart).routeState
        )
    }
}
