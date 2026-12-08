package dev.ridehailing.mobile.presentation.rider.booking

import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.QuoteRepository
import dev.ridehailing.mobile.domain.trip.RideQuote
import dev.ridehailing.mobile.domain.trip.RideQuotePricing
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Rider booking quote integration proofs with deterministic fakes.
 *
 * No HTTP is opened. The fake ports stand in for /quotes and /rides so these
 * tests pin the debounce, server-only fare rendering, promo rejection,
 * expiry/refresh, payment policy, quoteId redemption and the hard rule that a
 * ride is never submitted without a current quote.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderBookingQuoteViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private var now: Instant = Instant.parse("2026-11-27T08:00:00Z")

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private data class QuoteRequest(
        val pickup: GeoPoint,
        val dropoff: GeoPoint,
        val serviceTier: String,
        val paymentMethod: String,
        val promoCode: String?
    )

    private class FakeQuoteRepository : QuoteRepository {
        val requests = mutableListOf<QuoteRequest>()
        var nextResult: (QuoteRequest) -> Result<RideQuote> = {
            Result.failure(AppErrorException(AppError.Transient("No scripted quote.")))
        }

        override suspend fun getQuote(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            serviceTier: String,
            paymentMethod: String,
            promoCode: String?
        ): Result<RideQuote> {
            val request = QuoteRequest(pickup, dropoff, serviceTier, paymentMethod, promoCode)
            requests.add(request)
            return nextResult(request)
        }
    }

    private data class CreateCall(
        val idempotencyKey: String,
        val pickup: GeoPoint,
        val dropoff: GeoPoint,
        val serviceTier: String?,
        val paymentMethod: String?,
        val quoteId: String?,
        val promoCode: String?
    )

    private class FakeTripRepository : TripRepository {
        val createCalls = mutableListOf<CreateCall>()

        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(null)

        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> =
            Result.success(null)

        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> = createRide(
            pickup, dropoff, idempotencyKey, null, null, null, null
        )

        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String,
            serviceTier: String?,
            paymentMethod: String?,
            quoteId: String?,
            promoCode: String?
        ): Result<TripSnapshot> {
            createCalls.add(
                CreateCall(
                    idempotencyKey = idempotencyKey,
                    pickup = pickup,
                    dropoff = dropoff,
                    serviceTier = serviceTier,
                    paymentMethod = paymentMethod,
                    quoteId = quoteId,
                    promoCode = promoCode
                )
            )
            return Result.success(
                TripSnapshot(
                    tripId = "trip-quote-1",
                    state = "MATCHING",
                    statusVersion = 1L,
                    pickup = pickup,
                    dropoff = dropoff,
                    fareAmountMinor = 49_000L,
                    fareCurrency = "VND",
                    matchingRound = 0,
                    createdAt = "2026-11-27T08:00:00Z",
                    lastUpdatedAt = "2026-11-27T08:00:00Z"
                )
            )
        }
    }

    private fun quote(
        quoteId: String = "quote-1",
        expiresAt: Instant = now.plusSeconds(300),
        promoCode: String? = null,
        membershipTier: String? = "GOLD",
        membershipDiscountMinor: Long = 0L
    ) = RideQuote(
        quoteId = quoteId,
        fareAmountMinor = 49_000L,
        currency = "VND",
        priceVersion = "p1-v1",
        frozenAt = now,
        distanceKm = 4.3,
        etaMinutes = 11,
        expiresAt = expiresAt,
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
            surgeMinor = 6_000L,
            surgeMultiplier = 1.1,
            promoCode = promoCode,
            promoDiscountMinor = if (promoCode == null) 0L else 10_000L,
            taxMinor = 5_800L,
            taxMode = "INCLUDED",
            commissionMinor = 12_000L,
            driverNetMinor = 56_000L,
            totalMinor = 49_000L,
            distanceMeters = 4_300.0,
            durationSeconds = 660.0,
            distanceSource = "VALHALLA",
            membershipTier = membershipTier,
            membershipDiscountMinor = membershipDiscountMinor
        ),
        promoCode = promoCode,
        distanceSource = "VALHALLA"
    )

    private fun viewModel(
        quotes: FakeQuoteRepository,
        trips: FakeTripRepository = FakeTripRepository(),
        keys: MutableList<String> = mutableListOf()
    ): RiderBookingViewModel {
        var generated = 0
        return RiderBookingViewModel(
            tripRepository = trips,
            recoveryPreferencesRepository = null,
            quoteRepository = quotes,
            nowProvider = { now },
            keyGenerator = { "quote-key-${++generated}".also { keys.add(it) } }
        )
    }

    private fun fillValidInput(viewModel: RiderBookingViewModel) {
        viewModel.onAction(RiderBookingUiAction.PickupLatitudeChanged("10.772"))
        viewModel.onAction(RiderBookingUiAction.PickupLongitudeChanged("106.698"))
        viewModel.onAction(RiderBookingUiAction.DropoffLatitudeChanged("10.818"))
        viewModel.onAction(RiderBookingUiAction.DropoffLongitudeChanged("106.652"))
    }

    private fun editing(viewModel: RiderBookingViewModel): RiderBookingUiState.Editing =
        viewModel.uiState.value as RiderBookingUiState.Editing

    @Test
    fun `successful quote renders server fare and enables submit`() = runTest {
        val quotes = FakeQuoteRepository().apply {
            nextResult = { Result.success(quote(membershipDiscountMinor = 3_000L)) }
        }
        val vm = viewModel(quotes)
        fillValidInput(vm)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = editing(vm)
        val ready = state.quote as RiderQuoteUiState.Ready
        assertEquals("quote-1", ready.quote.quoteId)
        assertEquals(49_000L, ready.quote.fareAmountMinor)
        assertEquals(4.3, ready.quote.distanceKm, 0.0001)
        assertEquals(11, ready.quote.etaMinutes)
        assertEquals(3_000L, ready.quote.pricing.membershipDiscountMinor)
        assertEquals("GOLD", ready.quote.pricing.membershipTier)
        assertEquals(1, quotes.requests.size)
        assertTrue(state.canSubmit)
    }

    @Test
    fun `route failure blocks submission and preserves the wire code`() = runTest {
        val trips = FakeTripRepository()
        val quotes = FakeQuoteRepository().apply {
            nextResult = {
                Result.failure(
                    AppErrorException(
                        AppError.Transient("Route unavailable."),
                        wireCode = "ROUTE_UNAVAILABLE"
                    )
                )
            }
        }
        val vm = viewModel(quotes, trips)
        fillValidInput(vm)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = editing(vm)
        val failed = state.quote as RiderQuoteUiState.Failed
        assertEquals("ROUTE_UNAVAILABLE", failed.code)
        assertTrue(failed.message.contains("ROUTE_UNAVAILABLE"))
        assertFalse(state.canSubmit)

        vm.onAction(RiderBookingUiAction.SubmitRide)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(trips.createCalls.isEmpty())
    }

    @Test
    fun `promo invalid is shown and never submits`() = runTest {
        val quotes = FakeQuoteRepository().apply {
            nextResult = { Result.success(quote()) }
        }
        val trips = FakeTripRepository()
        val vm = viewModel(quotes, trips)
        fillValidInput(vm)
        testDispatcher.scheduler.advanceUntilIdle()

        quotes.nextResult = {
            Result.failure(
                AppErrorException(
                    AppError.Validation("The promo code is not valid."),
                    wireCode = "PROMO_INVALID"
                )
            )
        }
        vm.onAction(RiderBookingUiAction.PromoCodeChanged("BADCODE"))
        vm.onAction(RiderBookingUiAction.ApplyPromo("BADCODE"))
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("BADCODE", quotes.requests.last().promoCode)
        val failed = editing(vm).quote as RiderQuoteUiState.Failed
        assertEquals("PROMO_INVALID", failed.code)
        assertTrue(failed.message.contains("PROMO_INVALID"))
        assertFalse(editing(vm).canSubmit)

        vm.onAction(RiderBookingUiAction.SubmitRide)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(trips.createCalls.isEmpty())
    }

    @Test
    fun `expired quote blocks submit and refresh obtains a redeemable quote`() = runTest {
        val quotes = FakeQuoteRepository().apply {
            nextResult = { Result.success(quote(quoteId = "quote-expiring")) }
        }
        val trips = FakeTripRepository()
        val vm = viewModel(quotes, trips)
        fillValidInput(vm)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(editing(vm).canSubmit)

        now = now.plusSeconds(301)
        vm.onAction(RiderBookingUiAction.QuoteExpired)

        val stale = editing(vm).quote as RiderQuoteUiState.Ready
        assertTrue(stale.stale)
        assertFalse(editing(vm).canSubmit)

        vm.onAction(RiderBookingUiAction.SubmitRide)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(trips.createCalls.isEmpty())

        quotes.nextResult = { Result.success(quote(quoteId = "quote-refreshed")) }
        vm.onAction(RiderBookingUiAction.RefreshQuote)
        testDispatcher.scheduler.advanceUntilIdle()

        val refreshed = editing(vm).quote as RiderQuoteUiState.Ready
        assertEquals("quote-refreshed", refreshed.quote.quoteId)
        assertFalse(refreshed.stale)
        assertTrue(editing(vm).canSubmit)
        assertEquals(2, quotes.requests.size)
    }

    @Test
    fun `tier and promo changes debounce into one fresh quote`() = runTest {
        val quotes = FakeQuoteRepository().apply {
            nextResult = { request -> Result.success(quote(quoteId = "quote-${request.serviceTier}")) }
        }
        val vm = viewModel(quotes)
        fillValidInput(vm)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, quotes.requests.size)
        assertEquals("MOTORBIKE", quotes.requests.last().serviceTier)

        vm.onAction(RiderBookingUiAction.ServiceTierChanged("CAR"))
        vm.onAction(RiderBookingUiAction.ServiceTierChanged("LARGE_CAR"))
        vm.onAction(RiderBookingUiAction.PromoCodeChanged("RIDE20"))
        vm.onAction(RiderBookingUiAction.ApplyPromo("RIDE20"))
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(2, quotes.requests.size)
        val latest = quotes.requests.last()
        assertEquals("LARGE_CAR", latest.serviceTier)
        assertEquals("RIDE20", latest.promoCode)
        assertEquals("CASH", latest.paymentMethod)
        assertTrue(editing(vm).quote is RiderQuoteUiState.Ready)
    }

    @Test
    fun `unsupported card and wallet payments are ignored`() = runTest {
        val quotes = FakeQuoteRepository().apply {
            nextResult = { Result.success(quote()) }
        }
        val vm = viewModel(quotes)
        fillValidInput(vm)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.onAction(RiderBookingUiAction.PaymentMethodChanged("CARD"))
        vm.onAction(RiderBookingUiAction.PaymentMethodChanged("WALLET"))
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("CASH", editing(vm).input.paymentMethod)
        assertEquals(1, quotes.requests.size)
    }

    @Test
    fun `create ride sends the current quote id and promo code`() = runTest {
        val quotes = FakeQuoteRepository().apply {
            nextResult = { Result.success(quote(quoteId = "quote-redeem", promoCode = "RIDE20")) }
        }
        val trips = FakeTripRepository()
        val vm = viewModel(quotes, trips)
        fillValidInput(vm)
        vm.onAction(RiderBookingUiAction.PromoCodeChanged("RIDE20"))
        vm.onAction(RiderBookingUiAction.ApplyPromo("RIDE20"))
        testDispatcher.scheduler.advanceUntilIdle()

        vm.onAction(RiderBookingUiAction.SubmitRide)
        testDispatcher.scheduler.advanceUntilIdle()

        val call = trips.createCalls.single()
        assertEquals("quote-redeem", call.quoteId)
        assertEquals("RIDE20", call.promoCode)
        assertEquals("MOTORBIKE", call.serviceTier)
        assertEquals("CASH", call.paymentMethod)
        assertTrue(vm.uiState.value is RiderBookingUiState.Created)
    }

    @Test
    fun `applied promo is redeemed when the quote echoes it only in pricing`() = runTest {
        // The server may return the discount in `pricing` without echoing the
        // top-level code. CreateRide must still redeem the applied promo, never
        // silently re-price the ride without it.
        val quotes = FakeQuoteRepository().apply {
            nextResult = {
                Result.success(
                    quote(quoteId = "quote-pricing-only").copy(
                        promoCode = null,
                        pricing = quote(promoCode = "TOI20").pricing
                    )
                )
            }
        }
        val trips = FakeTripRepository()
        val vm = viewModel(quotes, trips)
        fillValidInput(vm)
        vm.onAction(RiderBookingUiAction.PromoCodeChanged("TOI20"))
        vm.onAction(RiderBookingUiAction.ApplyPromo("TOI20"))
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals("TOI20", quotes.requests.last().promoCode)

        vm.onAction(RiderBookingUiAction.SubmitRide)
        testDispatcher.scheduler.advanceUntilIdle()

        val call = trips.createCalls.single()
        assertEquals("quote-pricing-only", call.quoteId)
        assertEquals("TOI20", call.promoCode)
    }

    @Test
    fun `no current quote means no submit even with complete coordinates`() = runTest {
        val trips = FakeTripRepository()
        val quotes = FakeQuoteRepository()
        val vm = viewModel(quotes, trips)
        fillValidInput(vm)

        // Debounce has not elapsed: the quote is Loading, not redeemable.
        assertFalse(editing(vm).canSubmit)
        vm.onAction(RiderBookingUiAction.SubmitRide)
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(trips.createCalls.isEmpty())
        assertEquals(1, quotes.requests.size)
    }

    @Test
    fun `removing the promo requests an un-discounted quote`() = runTest {
        val quotes = FakeQuoteRepository().apply {
            nextResult = { Result.success(quote(promoCode = "RIDE20")) }
        }
        val vm = viewModel(quotes)
        fillValidInput(vm)
        vm.onAction(RiderBookingUiAction.PromoCodeChanged("RIDE20"))
        vm.onAction(RiderBookingUiAction.ApplyPromo("RIDE20"))
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals("RIDE20", quotes.requests.last().promoCode)

        vm.onAction(RiderBookingUiAction.ClearPromo)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(null, quotes.requests.last().promoCode)
        assertEquals("", editing(vm).input.promoCodeInput)
        assertEquals(null, editing(vm).input.appliedPromoCode)
    }
}
