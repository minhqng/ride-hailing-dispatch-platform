package dev.ridehailing.mobile.presentation.rider.booking

import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.QuoteRepository
import dev.ridehailing.mobile.domain.trip.RideQuote
import dev.ridehailing.mobile.domain.trip.RideQuotePricing
import dev.ridehailing.mobile.domain.trip.ScheduledRide
import dev.ridehailing.mobile.domain.trip.ScheduledRideRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.presentation.rider.booking.search.RiderPlaceSuggestion
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Multi-stop and scheduled-ride proofs for the production booking state holder. */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderBookingStopsScheduledTest {

    private val testDispatcher = StandardTestDispatcher()
    private val now: Instant = Instant.parse("2026-12-08T02:00:00Z")

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeQuoteRepository : QuoteRepository {
        val stopRequests = mutableListOf<List<GeoPoint>>()
        var failWhenStopPresent = false

        override suspend fun getQuote(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            serviceTier: String,
            paymentMethod: String,
            promoCode: String?
        ): Result<RideQuote> = getQuoteWithStops(
            pickup, dropoff, emptyList(), serviceTier, paymentMethod, promoCode
        )

        override suspend fun getQuoteWithStops(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            stops: List<GeoPoint>,
            serviceTier: String,
            paymentMethod: String,
            promoCode: String?
        ): Result<RideQuote> {
            stopRequests.add(stops)
            return if (failWhenStopPresent && stops.isNotEmpty()) {
                Result.failure(
                    AppErrorException(
                        AppError.Validation("Stop is outside the route."),
                        wireCode = "STOP_UNAVAILABLE"
                    )
                )
            } else {
                Result.success(quote(withStop = stops.isNotEmpty()))
            }
        }

        private fun quote(withStop: Boolean = false): RideQuote = RideQuote(
            quoteId = "quote-stop-1",
            fareAmountMinor = if (withStop) 52_000L else 49_000L,
            currency = "VND",
            priceVersion = "p1-v1",
            frozenAt = Instant.parse("2026-12-08T02:00:00Z"),
            distanceKm = 5.1,
            etaMinutes = 13,
            expiresAt = Instant.parse("2026-12-08T02:05:00Z"),
            quoteVersion = "quote-v2",
            pricing = RideQuotePricing(
                priceVersion = "p1-v1",
                currency = "VND",
                baseMinor = 20_000L,
                distanceMinor = 35_000L,
                timeMinor = 8_000L,
                bookingMinor = 5_000L,
                tollMinor = 0L,
                parkingMinor = 0L,
                waitingMinor = 0L,
                subtotalMinor = 68_000L,
                minFareAdjustmentMinor = 0L,
                surgeMinor = 0L,
                surgeMultiplier = 1.0,
                promoCode = null,
                promoDiscountMinor = 0L,
                taxMinor = 5_800L,
                taxMode = "INCLUDED",
                commissionMinor = 12_000L,
                driverNetMinor = 56_000L,
                totalMinor = if (withStop) 52_000L else 49_000L,
                distanceMeters = 5_100.0,
                durationSeconds = 780.0,
                distanceSource = "VALHALLA",
                membershipTier = null,
                membershipDiscountMinor = 0L
            ),
            promoCode = null,
            distanceSource = "VALHALLA"
        )
    }

    private class FakeTripRepository : TripRepository {
        var createdStops: List<GeoPoint>? = null

        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(null)

        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> =
            Result.success(null)

        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> = Result.success(snapshot(pickup, dropoff))

        override suspend fun createRideWithStops(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String,
            stops: List<GeoPoint>,
            serviceTier: String?,
            paymentMethod: String?,
            quoteId: String?,
            promoCode: String?
        ): Result<TripSnapshot> {
            createdStops = stops
            return Result.success(snapshot(pickup, dropoff))
        }

        private fun snapshot(pickup: GeoPoint, dropoff: GeoPoint) = TripSnapshot(
            tripId = "trip-stop-1",
            state = "MATCHING",
            statusVersion = 1L,
            pickup = pickup,
            dropoff = dropoff,
            fareAmountMinor = 52_000L,
            fareCurrency = "VND",
            matchingRound = 0,
            createdAt = "2026-12-08T02:00:00Z",
            lastUpdatedAt = "2026-12-08T02:00:00Z"
        )
    }

    private class FakeScheduledRepository : ScheduledRideRepository {
        var requestedAt: Instant? = null
        var requestedStops: List<GeoPoint> = emptyList()
        var failure: Throwable? = null

        override suspend fun createScheduledRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            stops: List<GeoPoint>,
            serviceTier: String,
            paymentMethod: String,
            promoCode: String?,
            scheduledAt: Instant
        ): Result<ScheduledRide> {
            requestedAt = scheduledAt
            requestedStops = stops
            failure?.let { return Result.failure(it) }
            return Result.success(
                ScheduledRide(
                    scheduledRideId = "scheduled-1",
                    scheduledAt = scheduledAt,
                    status = "PENDING"
                )
            )
        }

        override suspend fun listScheduledRides(): Result<List<ScheduledRide>> =
            Result.success(emptyList())

        override suspend fun cancelScheduledRide(scheduledRideId: String): Result<Unit> =
            Result.success(Unit)
    }

    private fun viewModel(
        quotes: FakeQuoteRepository,
        trips: FakeTripRepository,
        scheduled: FakeScheduledRepository? = null
    ) = RiderBookingViewModel(
        tripRepository = trips,
        quoteRepository = quotes,
        scheduledRideRepository = scheduled,
        nowProvider = { now },
        keyGenerator = { "stop-key-${quotes.stopRequests.size}" }
    )

    private fun fillValidInput(viewModel: RiderBookingViewModel) {
        viewModel.onAction(RiderBookingUiAction.PickupLatitudeChanged("10.772"))
        viewModel.onAction(RiderBookingUiAction.PickupLongitudeChanged("106.698"))
        viewModel.onAction(RiderBookingUiAction.DropoffLatitudeChanged("10.818"))
        viewModel.onAction(RiderBookingUiAction.DropoffLongitudeChanged("106.652"))
    }

    private fun editing(viewModel: RiderBookingViewModel): RiderBookingUiState.Editing =
        viewModel.uiState.value as RiderBookingUiState.Editing

    private val stop = RiderPlaceSuggestion(
        displayName = "Chợ Bến Thành, Quận 1",
        latitude = 10.7725,
        longitude = 106.6980
    )

    @Test
    fun `selected stop travels to the quote and create ride`() = runTest {
        val quotes = FakeQuoteRepository()
        val trips = FakeTripRepository()
        val vm = viewModel(quotes, trips)
        fillValidInput(vm)
        testDispatcher.scheduler.advanceUntilIdle()
        val fareBeforeStop = (editing(vm).quote as RiderQuoteUiState.Ready)
            .quote.fareAmountMinor
        assertEquals(49_000L, fareBeforeStop)

        vm.onAction(RiderBookingUiAction.StopSelected(stop))
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, quotes.stopRequests.last().size)
        assertEquals(10.7725, quotes.stopRequests.last().single().latitude, 0.00001)
        val fareAfterStop = (editing(vm).quote as RiderQuoteUiState.Ready)
            .quote.fareAmountMinor
        assertEquals(52_000L, fareAfterStop)
        assertTrue(editing(vm).canSubmit)

        vm.onAction(RiderBookingUiAction.SubmitRide)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, trips.createdStops?.size)
        assertTrue(vm.uiState.value is RiderBookingUiState.Created)
    }

    @Test
    fun `rejected stop keeps the previous fare and blocks submit`() = runTest {
        val quotes = FakeQuoteRepository()
        val trips = FakeTripRepository()
        val vm = viewModel(quotes, trips)
        fillValidInput(vm)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(editing(vm).quote is RiderQuoteUiState.Ready)

        quotes.failWhenStopPresent = true
        vm.onAction(RiderBookingUiAction.StopSelected(stop))
        testDispatcher.scheduler.advanceUntilIdle()

        val failed = editing(vm).quote as RiderQuoteUiState.Failed
        assertEquals("STOP_UNAVAILABLE", failed.code)
        assertNotNull(failed.previousQuote)
        assertFalse(editing(vm).canSubmit)
    }

    @Test
    fun `future timing calls scheduled endpoint with server window and shows confirmation`() =
        runTest {
            val quotes = FakeQuoteRepository()
            val trips = FakeTripRepository()
            val scheduled = FakeScheduledRepository()
            val vm = viewModel(quotes, trips, scheduled)
            fillValidInput(vm)
            testDispatcher.scheduler.advanceUntilIdle()

            vm.onAction(RiderBookingUiAction.ScheduledTimingChanged(RiderScheduledTiming.MINUTES_15))
            testDispatcher.scheduler.advanceUntilIdle()
            assertTrue(editing(vm).canSubmit)

            vm.onAction(RiderBookingUiAction.SubmitRide)
            testDispatcher.scheduler.advanceUntilIdle()

            assertEquals(now.plusSeconds(15 * 60), scheduled.requestedAt)
            val confirmation = editing(vm).scheduledConfirmation
            assertNotNull(confirmation)
            assertEquals("scheduled-1", confirmation!!.scheduledRideId)
            assertEquals(RiderScheduledTiming.NOW, editing(vm).scheduledTiming)
            assertTrue(trips.createdStops == null)
        }

    @Test
    fun `scheduled rejection stays inline without crashing`() = runTest {
        val quotes = FakeQuoteRepository()
        val trips = FakeTripRepository()
        val scheduled = FakeScheduledRepository().apply {
            failure = AppErrorException(
                AppError.Conflict(
                    message = "Rider already has an active trip.",
                    retryDirective = dev.ridehailing.mobile.domain.error.RetryDirective.DO_NOT_RETRY
                )
            )
        }
        val vm = viewModel(quotes, trips, scheduled)
        fillValidInput(vm)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.onAction(RiderBookingUiAction.ScheduledTimingChanged(RiderScheduledTiming.MINUTES_30))
        vm.onAction(RiderBookingUiAction.SubmitRide)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = editing(vm)
        assertEquals("Rider already has an active trip.", state.scheduleError)
        assertEquals(null, state.scheduledConfirmation)
        assertFalse(state.isScheduling)
    }
}
