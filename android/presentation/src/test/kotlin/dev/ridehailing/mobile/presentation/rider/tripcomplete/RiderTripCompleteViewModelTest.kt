package dev.ridehailing.mobile.presentation.rider.tripcomplete

import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.DriverProfileSnapshot
import dev.ridehailing.mobile.domain.trip.RideHistoryPage
import dev.ridehailing.mobile.domain.trip.RideProductRepository
import dev.ridehailing.mobile.domain.trip.RideRating
import dev.ridehailing.mobile.domain.trip.RideReceipt
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.presentation.rider.activetrip.DriverProfileUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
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
 * Post-trip destination proofs: the canonical receipt is loaded, the existing
 * rate write is reused once, and a failure stays an explicit error instead of a
 * fabricated rating.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderTripCompleteViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun receipt(
        tripId: String = "trip-complete-1",
        rating: RideRating? = null
    ) = RideReceipt(
        tripId = tripId,
        state = "COMPLETED",
        serviceTier = "CAR",
        paymentMethod = "CASH",
        pickup = GeoPoint(10.0, 106.0),
        dropoff = GeoPoint(10.1, 106.1),
        distanceKm = 4.3,
        fareMinor = 20_000L,
        tipMinor = 0L,
        discountMinor = 0L,
        totalMinor = 20_000L,
        chargedMinor = 20_000L,
        currency = "VND",
        paymentAuthorized = true,
        paymentStatus = "CASH_COLLECTED",
        driverId = "driver-a",
        requestedAt = "2026-12-09T08:00:00Z",
        completedAt = "2026-12-09T08:20:00Z",
        rating = rating
    )

    private class FakeTripRepository : TripRepository, RideProductRepository {
        var receiptResult: Result<RideReceipt> = Result.failure(IllegalStateException("unset"))
        var receiptDelayMs: Long = 0L
        var ratingResult: Result<RideRating> = Result.failure(IllegalStateException("unset"))
        var profileResult: Result<DriverProfileSnapshot?> = Result.success(null)
        val ratingCalls = mutableListOf<Triple<String, Int, Long>>()

        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(null)
        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> = Result.success(null)
        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> = Result.failure(IllegalStateException("not used"))

        override suspend fun getRideHistory(limit: Int, cursor: String?): Result<RideHistoryPage> =
            Result.failure(UnsupportedOperationException("not used"))

        override suspend fun getRideReceipt(tripId: String): Result<RideReceipt> {
            val answer = receiptResult
            if (receiptDelayMs > 0) delay(receiptDelayMs)
            return answer
        }

        override suspend fun rateRide(
            tripId: String,
            stars: Int,
            tipMinor: Long
        ): Result<RideRating> {
            ratingCalls += Triple(tripId, stars, tipMinor)
            return ratingResult
        }

        override suspend fun getDriverProfile(tripId: String): Result<DriverProfileSnapshot?> =
            profileResult
    }

    @Test
    fun `receipt and driver profile load from the canonical ports`() = runTest {
        val repository = FakeTripRepository()
        repository.receiptResult = Result.success(receipt())
        repository.profileResult = Result.success(
            DriverProfileSnapshot(
                driverId = "driver-a",
                displayName = "Nguyen Minh",
                ratingAverage = null,
                ratingCount = 0
            )
        )

        val viewModel = RiderTripCompleteViewModel("trip-complete-1", repository)
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("trip-complete-1", state.receipt!!.tripId)
        assertTrue(!state.receiptLoading)
        assertNull(state.receiptError)
        assertEquals("Nguyen Minh", (state.driverProfile as DriverProfileUiState.Loaded).profile.displayName)
    }

    @Test
    fun `a pending cash receipt converges once the driver confirms collection`() = runTest {
        val repository = FakeTripRepository()
        repository.receiptResult = Result.success(receipt().copy(paymentStatus = "CASH_PENDING_COLLECTION"))
        val viewModel = RiderTripCompleteViewModel("trip-complete-1", repository)
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals("CASH_PENDING_COLLECTION", viewModel.uiState.value.receipt!!.paymentStatus)

        repository.receiptResult = Result.success(receipt())
        viewModel.refreshPendingPayment()
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("CASH_COLLECTED", state.receipt!!.paymentStatus)
        assertTrue("the quiet re-read must not flip the screen to loading", !state.receiptLoading)
    }

    @Test
    fun `a slow collected answer is not discarded by the next refresh tick`() = runTest {
        val repository = FakeTripRepository()
        repository.receiptResult = Result.success(receipt().copy(paymentStatus = "CASH_PENDING_COLLECTION"))
        val viewModel = RiderTripCompleteViewModel("trip-complete-1", repository)
        dispatcher.scheduler.advanceUntilIdle()

        // Every read now takes 8 s while the screen ticks every 5 s.
        repository.receiptDelayMs = 8_000L
        repository.receiptResult = Result.success(receipt())
        repeat(3) {
            viewModel.refreshPendingPayment()
            dispatcher.scheduler.advanceTimeBy(5_000L)
            dispatcher.scheduler.runCurrent()
        }

        assertEquals(
            "the first collected answer (at 8 s) must land before later ticks finish",
            "CASH_COLLECTED",
            viewModel.uiState.value.receipt!!.paymentStatus
        )
    }

    @Test
    fun `absent receipt capability is an explicit error not a fake receipt`() = runTest {
        val viewModel = RiderTripCompleteViewModel("trip-complete-1", tripRepository = null)
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertNull(state.receipt)
        assertTrue(!state.receiptLoading)
        assertTrue(state.receiptError != null)
    }

    @Test
    fun `rate reuses the existing write and renders only the server rating`() = runTest {
        val repository = FakeTripRepository()
        repository.receiptResult = Result.success(receipt())
        repository.ratingResult = Result.success(
            RideRating(
                tripId = "trip-complete-1",
                stars = 5,
                tipMinor = 5_000L,
                driverId = "driver-a",
                createdAt = "2026-12-09T08:21:00Z"
            )
        )
        val viewModel = RiderTripCompleteViewModel("trip-complete-1", repository)
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onRate("trip-complete-1", stars = 5, tipMinor = 5_000L)
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            listOf(Triple("trip-complete-1", 5, 5_000L)),
            repository.ratingCalls
        )
        val state = viewModel.uiState.value
        assertEquals(5, state.receipt!!.rating!!.stars)
        assertTrue(!state.ratingSubmitting)
        assertNull(state.ratingError)
    }

    @Test
    fun `a rejected rating keeps the receipt and surfaces the error`() = runTest {
        val repository = FakeTripRepository()
        repository.receiptResult = Result.success(receipt())
        repository.ratingResult =
            Result.failure(AppErrorException(AppError.Transient("Rating unavailable.")))
        val viewModel = RiderTripCompleteViewModel("trip-complete-1", repository)
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onRate("trip-complete-1", stars = 4, tipMinor = 0L)
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertNull(state.receipt!!.rating)
        assertEquals("Rating unavailable.", state.ratingError)
        assertTrue(!state.ratingSubmitting)
    }
}
