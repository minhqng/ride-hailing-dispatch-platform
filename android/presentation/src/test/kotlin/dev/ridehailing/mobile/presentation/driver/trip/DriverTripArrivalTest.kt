package dev.ridehailing.mobile.presentation.driver.trip

import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DriverTripArrivalTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun trip(state: String = "DRIVER_ACCEPTED") = TripSnapshot(
        tripId = "trip-arrive",
        state = state,
        statusVersion = 5L,
        pickup = GeoPoint(10.772, 106.698),
        dropoff = GeoPoint(10.818, 106.652),
        fareAmountMinor = 101000L,
        fareCurrency = "VND",
        matchingRound = 2,
        assignedDriverId = "driver-a",
        reservationId = "res-1",
        createdAt = "2026-11-27T08:00:00Z",
        lastUpdatedAt = "2026-11-27T08:01:00Z"
    )

    private class FakeTripRepository(var snapshot: TripSnapshot) : TripRepository {
        var arriveResult: Result<TripSnapshot> = Result.failure(IllegalStateException("unset"))
        var arriveCalls = 0
        var arriveVersion: Long? = null

        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(snapshot)
        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> = Result.success(snapshot)
        override suspend fun getDriverTripById(tripId: String): Result<TripSnapshot?> = Result.success(snapshot)
        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> = Result.failure(UnsupportedOperationException())

        override suspend fun arriveAtPickup(
            tripId: String,
            expectedVersion: Long,
            driverId: String,
            reservationId: String
        ): Result<TripSnapshot> {
            arriveCalls++
            arriveVersion = expectedVersion
            return arriveResult
        }
    }

    @Test
    fun `arrival command posts once and renders the server-arrived snapshot`() = runTest {
        val repo = FakeTripRepository(trip())
        repo.arriveResult = Result.success(trip("DRIVER_ARRIVED").copy(statusVersion = 6L))
        val vm = DriverTripViewModel("trip-arrive", "driver-a", "res-1", repo)
        advanceUntilIdle()

        assertTrue(vm.canMarkArrived)
        vm.onAction(DriverTripUiAction.ConfirmArrival)
        advanceUntilIdle()

        val state = vm.uiState.value as DriverTripUiState.Accepted
        assertTrue(state.hasArrived)
        assertFalse(state.isArriving)
        assertEquals(1, repo.arriveCalls)
        assertEquals(5L, repo.arriveVersion)
    }

    @Test
    fun `arrival is offered on the settled ready to start assignment`() = runTest {
        // The authority settles from the transient DRIVER_ACCEPTED to
        // READY_TO_START within a few hundred milliseconds of the accept
        // commit, so guarding on the transient state alone left arrival
        // permanently disabled after every real acceptance.
        val repo = FakeTripRepository(trip("READY_TO_START"))
        val vm = DriverTripViewModel("trip-arrive", "driver-a", "res-1", repo)
        advanceUntilIdle()

        assertTrue(vm.canMarkArrived)
        vm.onAction(DriverTripUiAction.ConfirmArrival)
        advanceUntilIdle()

        assertEquals(1, repo.arriveCalls)
    }

    @Test
    fun `arrival is not offered once the ride is in progress`() = runTest {
        val repo = FakeTripRepository(trip("IN_PROGRESS"))
        val vm = DriverTripViewModel("trip-arrive", "driver-a", "res-1", repo)
        advanceUntilIdle()

        assertFalse(vm.canMarkArrived)
        vm.onAction(DriverTripUiAction.ConfirmArrival)
        advanceUntilIdle()

        assertEquals(0, repo.arriveCalls)
    }

    @Test
    fun `unknown arrival outcome is surfaced for reconciliation, never assumed`() = runTest {
        val repo = FakeTripRepository(trip())
        repo.arriveResult = Result.failure(AppErrorException(AppError.UnknownOutcome("Arrival outcome is unknown.")))
        val vm = DriverTripViewModel("trip-arrive", "driver-a", "res-1", repo)
        advanceUntilIdle()

        vm.onAction(DriverTripUiAction.ConfirmArrival)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state is DriverTripUiState.UnknownOutcome)
        assertEquals("ARRIVED", (state as DriverTripUiState.UnknownOutcome).pendingAction)
        assertEquals(1, repo.arriveCalls)
    }
}
