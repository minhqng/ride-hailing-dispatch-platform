package dev.ridehailing.mobile.presentation.driver.trip

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.TripEventSource
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.domain.trip.TripStreamEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DriverTripEventStreamTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun snapshot(state: String, version: Long) = TripSnapshot(
        tripId = "trip-stream",
        state = state,
        statusVersion = version,
        pickup = GeoPoint(10.772, 106.698),
        dropoff = GeoPoint(10.818, 106.652),
        fareAmountMinor = 101000L,
        fareCurrency = "VND",
        matchingRound = 1,
        assignedDriverId = "driver-a",
        reservationId = "res-1",
        createdAt = "2026-11-27T08:00:00Z",
        lastUpdatedAt = "2026-11-27T08:05:00Z"
    )

    private class EventTripRepository(var initial: TripSnapshot) : TripRepository, TripEventSource {
        val eventRequests = mutableListOf<Pair<String, Boolean>>()

        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(initial)
        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> = Result.success(initial)
        override suspend fun getDriverTripById(tripId: String): Result<TripSnapshot?> = Result.success(initial)
        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> = Result.failure(UnsupportedOperationException())

        override fun events(tripId: String, asDriver: Boolean): Flow<TripStreamEvent> {
            eventRequests += tripId to asDriver
            return flow {
                emit(TripStreamEvent.Heartbeat)
                emit(TripStreamEvent.Snapshot(initial.copy(state = "DRIVER_ARRIVED", statusVersion = 6L)))
                kotlinx.coroutines.awaitCancellation()
            }
        }
    }

    @Test
    fun `driver subscribes and keeps arrival despite an older PIN refresh`() = runTest {
        val repo = EventTripRepository(snapshot("DRIVER_ACCEPTED", 5L))
        val vm = DriverTripViewModel("trip-stream", "driver-a", "res-1", repo)
        advanceUntilIdle()

        val state = vm.uiState.value as DriverTripUiState.Accepted
        assertTrue(state.hasArrived)
        assertEquals("trip-stream" to true, repo.eventRequests.first())
    }
}
