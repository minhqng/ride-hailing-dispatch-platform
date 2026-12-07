package dev.ridehailing.mobile.presentation.rider.home

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.ScheduledRide
import dev.ridehailing.mobile.domain.trip.ScheduledRideRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Home scheduled-ride card reads only GET data and cancels through the server. */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderHomeScheduledTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeTripRepository : TripRepository {
        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(null)
        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> =
            Result.success(null)

        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> = Result.failure(UnsupportedOperationException())
    }

    private class FakeScheduledRepository : ScheduledRideRepository {
        var rides = listOf(
            ScheduledRide(
                scheduledRideId = "scheduled-home-1",
                scheduledAt = Instant.parse("2026-12-08T03:00:00Z"),
                status = "PENDING"
            )
        )
        val cancelled = mutableListOf<String>()

        override suspend fun createScheduledRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            stops: List<GeoPoint>,
            serviceTier: String,
            paymentMethod: String,
            promoCode: String?,
            scheduledAt: Instant
        ): Result<ScheduledRide> = Result.failure(UnsupportedOperationException())

        override suspend fun listScheduledRides(): Result<List<ScheduledRide>> =
            Result.success(rides)

        override suspend fun cancelScheduledRide(scheduledRideId: String): Result<Unit> {
            cancelled.add(scheduledRideId)
            rides = emptyList()
            return Result.success(Unit)
        }
    }

    @Test
    fun `home lists pending scheduled rides and cancels through the server`() = runTest {
        val scheduled = FakeScheduledRepository()
        val viewModel = RiderHomeViewModel(
            tripRepository = FakeTripRepository(),
            scheduledRideRepository = scheduled
        )
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, viewModel.scheduledState.value.pendingRides.size)
        assertEquals(
            "scheduled-home-1",
            viewModel.scheduledState.value.pendingRides.single().scheduledRideId
        )

        viewModel.onAction(RiderHomeUiAction.CancelScheduledRide("scheduled-home-1"))
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(listOf("scheduled-home-1"), scheduled.cancelled)
        assertTrue(viewModel.scheduledState.value.pendingRides.isEmpty())
    }
}
