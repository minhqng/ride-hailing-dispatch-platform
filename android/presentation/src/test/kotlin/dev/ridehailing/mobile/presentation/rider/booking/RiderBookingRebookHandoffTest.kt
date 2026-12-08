package dev.ridehailing.mobile.presentation.rider.booking

import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.QuoteRepository
import dev.ridehailing.mobile.domain.trip.RideQuote
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.presentation.map.MapCoordinates
import dev.ridehailing.mobile.presentation.rider.activetrip.RiderRebookDraft
import dev.ridehailing.mobile.presentation.rider.activetrip.RiderRebookHandoff
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
 * "Đặt lại" consumption proofs: the failed Trip's pickup/dropoff/stop and real
 * labels are restored into the booking form, a fresh quote is requested for the
 * restored points, and the one-shot handoff is cleared.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderBookingRebookHandoffTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        RiderRebookHandoff.offer(null)
    }

    @After
    fun tearDown() {
        RiderRebookHandoff.offer(null)
        Dispatchers.resetMain()
    }

    private data class QuoteRequest(
        val pickup: GeoPoint,
        val dropoff: GeoPoint,
        val stops: List<GeoPoint>
    )

    private class FakeQuoteRepository : QuoteRepository {
        val requests = mutableListOf<QuoteRequest>()

        override suspend fun getQuote(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            serviceTier: String,
            paymentMethod: String,
            promoCode: String?
        ): Result<RideQuote> = getQuoteWithStops(
            pickup = pickup,
            dropoff = dropoff,
            stops = emptyList(),
            serviceTier = serviceTier,
            paymentMethod = paymentMethod,
            promoCode = promoCode
        )

        override suspend fun getQuoteWithStops(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            stops: List<GeoPoint>,
            serviceTier: String,
            paymentMethod: String,
            promoCode: String?
        ): Result<RideQuote> {
            requests += QuoteRequest(pickup, dropoff, stops)
            return Result.failure(AppErrorException(AppError.Transient("offline")))
        }
    }

    private class FakeTripRepository : TripRepository {
        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(null)
        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> = Result.success(null)
        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> = Result.failure(IllegalStateException("not used"))
    }

    private fun draft() = RiderRebookDraft(
        pickup = GeoPoint(10.772, 106.698),
        dropoff = GeoPoint(10.818, 106.652),
        stops = listOf(GeoPoint(10.79, 106.68)),
        pickupLabel = "12 Nguyễn Huệ",
        dropoffLabel = "Chợ Bến Thành",
        stopLabels = listOf("Dinh Độc Lập")
    )

    @Test
    fun `consuming the handoff restores every point and label then re-quotes`() = runTest {
        RiderRebookHandoff.offer(draft())
        val quotes = FakeQuoteRepository()
        val viewModel = RiderBookingViewModel(
            tripRepository = FakeTripRepository(),
            quoteRepository = quotes
        )

        viewModel.onAction(RiderBookingUiAction.ConsumeRebookHandoff)
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state is RiderBookingUiState.Editing)
        val editing = state as RiderBookingUiState.Editing
        assertEquals(MapCoordinates.formatCoordinate(10.772), editing.input.pickupLatitude)
        assertEquals(MapCoordinates.formatCoordinate(106.698), editing.input.pickupLongitude)
        assertEquals("12 Nguyễn Huệ", editing.input.pickupLabel)
        assertEquals(MapCoordinates.formatCoordinate(10.818), editing.input.dropoffLatitude)
        assertEquals("Chợ Bến Thành", editing.input.dropoffLabel)
        assertEquals(MapCoordinates.formatCoordinate(10.79), editing.input.stopLatitude)
        assertEquals("Dinh Độc Lập", editing.input.stopLabel)
        assertEquals("Chợ Bến Thành", editing.destinationQuery)
        assertEquals("Dinh Độc Lập", editing.stopQuery)
        assertEquals("a restored journey must be re-quoted", 1, quotes.requests.size)
        assertEquals(10.772, quotes.requests.single().pickup.latitude, 1e-9)
        assertEquals(10.818, quotes.requests.single().dropoff.latitude, 1e-9)
        assertEquals(10.79, quotes.requests.single().stops.single().latitude, 1e-9)
        assertNull("the handoff is consumed exactly once", RiderRebookHandoff.peek())
    }

    @Test
    fun `a second consume does not replay the same journey`() = runTest {
        RiderRebookHandoff.offer(draft())
        val quotes = FakeQuoteRepository()
        val viewModel = RiderBookingViewModel(
            tripRepository = FakeTripRepository(),
            quoteRepository = quotes
        )

        viewModel.onAction(RiderBookingUiAction.ConsumeRebookHandoff)
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onAction(RiderBookingUiAction.ConsumeRebookHandoff)
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, quotes.requests.size)
    }

    @Test
    fun `no handoff leaves the form empty`() = runTest {
        val viewModel = RiderBookingViewModel(
            tripRepository = FakeTripRepository(),
            quoteRepository = FakeQuoteRepository()
        )

        viewModel.onAction(RiderBookingUiAction.ConsumeRebookHandoff)
        dispatcher.scheduler.advanceUntilIdle()

        val editing = viewModel.uiState.value as RiderBookingUiState.Editing
        assertEquals("", editing.input.pickupLatitude)
        assertEquals("", editing.input.dropoffLatitude)
        assertEquals(RiderQuoteUiState.Idle, editing.quote)
    }
}
