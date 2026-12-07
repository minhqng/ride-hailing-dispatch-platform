package dev.ridehailing.mobile.presentation.rider.booking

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
 * Convergence proofs for the created-Trip confirmation (docs/01 RHI-004).
 *
 * The failure these tests defend against is a screen frozen on the `MATCHING`
 * label captured at creation while the backend had already settled the Trip to
 * `MATCH_FAILED`: the confirmation must adopt the canonical server state, a late
 * read must not resurrect a Trip the user moved past, and a new booking may only
 * start for a settled Trip while keeping the retained journey input.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderBookingCreatedTripConvergenceTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private val pickup = GeoPoint(10.772, 106.698)
    private val dropoff = GeoPoint(10.818, 106.652)

    private fun snapshot(
        tripId: String = "trip-created",
        state: String = "MATCHING",
        statusVersion: Long = 1L
    ) = TripSnapshot(
        tripId = tripId,
        state = state,
        statusVersion = statusVersion,
        pickup = pickup,
        dropoff = dropoff,
        fareAmountMinor = 185000L,
        fareCurrency = "VND",
        matchingRound = 0,
        createdAt = "2026-10-05T09:00:00Z",
        lastUpdatedAt = "2026-10-05T09:00:00Z"
    )

    private class FakeTripRepository(
        val created: TripSnapshot,
        val reads: ArrayDeque<Result<TripSnapshot?>> = ArrayDeque()
    ) : TripRepository {
        var createCalls = 0
        val tripReadOrders = mutableListOf<String>()

        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(null)

        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> {
            tripReadOrders.add(tripId)
            return reads.removeFirstOrNull() ?: Result.success(null)
        }

        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> {
            createCalls++
            return Result.success(created)
        }
    }

    private fun viewModel(repo: FakeTripRepository): RiderBookingViewModel {
        var generated = 0
        return RiderBookingViewModel(repo, null) { "convergence-key-${++generated}" }
    }

    private fun fillValidInput(viewModel: RiderBookingViewModel) {
        viewModel.onAction(RiderBookingUiAction.PickupLatitudeChanged("10.772"))
        viewModel.onAction(RiderBookingUiAction.PickupLongitudeChanged("106.698"))
        viewModel.onAction(RiderBookingUiAction.DropoffLatitudeChanged("10.818"))
        viewModel.onAction(RiderBookingUiAction.DropoffLongitudeChanged("106.652"))
    }

    /** Books one ride and settles on the created-Trip confirmation. */
    private fun created(viewModel: RiderBookingViewModel): RiderBookingUiState.Created {
        fillValidInput(viewModel)
        viewModel.onAction(RiderBookingUiAction.SubmitRide)
        testDispatcher.scheduler.advanceUntilIdle()
        val state = viewModel.uiState.value
        assertTrue("expected Created but was $state", state is RiderBookingUiState.Created)
        return state as RiderBookingUiState.Created
    }

    private fun current(viewModel: RiderBookingViewModel): RiderBookingUiState {
        return viewModel.uiState.value
    }

    // --- terminal-state predicate --------------------------------------------

    @Test
    fun `only the three settled states are terminal`() = runTest {
        listOf("COMPLETED", "CANCELLED", "MATCH_FAILED").forEach { state ->
            assertTrue("$state must be terminal", isTerminalTripState(state))
        }
        listOf(
            "MATCHING",
            "DRIVER_RESERVED",
            "DRIVER_ACCEPTED",
            "DRIVER_ARRIVED",
            "READY_TO_START",
            "IN_PROGRESS",
            "",
            "UNKNOWN_STATE"
        ).forEach { state ->
            assertFalse("$state must not be terminal", isTerminalTripState(state))
        }
    }

    @Test
    fun `terminal-state detection ignores server casing`() = runTest {
        listOf("completed", "Cancelled", "match_failed").forEach { state ->
            assertTrue("$state must be terminal in any casing", isTerminalTripState(state))
        }
        assertFalse("in_progress must not be terminal", isTerminalTripState("in_progress"))
    }

    // --- corruption of the confirmation by a late read ------------------------

    @Test
    fun `refresh converges a matching trip on the server match failure`() = runTest {
        val repo = FakeTripRepository(
            created = snapshot(state = "MATCHING", statusVersion = 1L),
            reads = ArrayDeque(
                listOf(Result.success(snapshot(state = "MATCH_FAILED", statusVersion = 7L)))
            )
        )
        val viewModel = viewModel(repo)
        assertEquals("MATCHING", created(viewModel).tripState)

        viewModel.onAction(RiderBookingUiAction.RefreshCreatedTrip)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = current(viewModel) as RiderBookingUiState.Created
        assertEquals("MATCH_FAILED", state.tripState)
        assertEquals(7L, state.statusVersion)
        // The locked fare observation of the created Trip is never rewritten by a refresh.
        assertEquals(185000L, state.fareAmountMinor)
        assertEquals("trip-created", state.tripId)
        assertEquals(listOf("trip-created"), repo.tripReadOrders)
    }

    @Test
    fun `a late read for another trip does not resurrect the confirmation`() = runTest {
        val repo = FakeTripRepository(
            created = snapshot(tripId = "trip-created", state = "MATCHING", statusVersion = 1L),
            reads = ArrayDeque(
                listOf(
                    Result.success(
                        snapshot(tripId = "trip-other", state = "CANCELLED", statusVersion = 9L)
                    )
                )
            )
        )
        val viewModel = viewModel(repo)
        created(viewModel)

        viewModel.onAction(RiderBookingUiAction.RefreshCreatedTrip)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = current(viewModel) as RiderBookingUiState.Created
        assertEquals("trip-created", state.tripId)
        assertEquals("MATCHING", state.tripState)
        assertEquals(1L, state.statusVersion)
    }

    @Test
    fun `refresh outside the created state never reads the trip`() = runTest {
        val repo = FakeTripRepository(
            created = snapshot(),
            reads = ArrayDeque(listOf(Result.success(snapshot(state = "CANCELLED"))))
        )
        val viewModel = viewModel(repo)
        fillValidInput(viewModel)

        viewModel.onAction(RiderBookingUiAction.RefreshCreatedTrip)
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(current(viewModel) is RiderBookingUiState.Editing)
        assertTrue(
            "a non-created screen must not issue a trip read",
            repo.tripReadOrders.isEmpty()
        )
    }

    @Test
    fun `a failed refresh leaves the confirmation untouched for the next tick`() = runTest {
        val repo = FakeTripRepository(
            created = snapshot(state = "MATCHING", statusVersion = 3L),
            reads = ArrayDeque(listOf(Result.failure(Exception("offline"))))
        )
        val viewModel = viewModel(repo)
        created(viewModel)

        viewModel.onAction(RiderBookingUiAction.RefreshCreatedTrip)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = current(viewModel) as RiderBookingUiState.Created
        assertEquals("MATCHING", state.tripState)
        assertEquals(3L, state.statusVersion)
    }

    // --- new booking from a settled trip --------------------------------------

    @Test
    fun `new booking is refused while the trip is still live`() = runTest {
        val repo = FakeTripRepository(created = snapshot(state = "MATCHING"))
        val viewModel = viewModel(repo)
        created(viewModel)

        viewModel.onAction(RiderBookingUiAction.StartNewBooking)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = current(viewModel) as RiderBookingUiState.Created
        assertEquals("trip-created", state.tripId)
        assertEquals("MATCHING", state.tripState)
    }

    @Test
    fun `new booking from a settled trip retains the journey input`() = runTest {
        val repo = FakeTripRepository(
            created = snapshot(state = "MATCHING"),
            reads = ArrayDeque(
                listOf(Result.success(snapshot(state = "CANCELLED", statusVersion = 4L)))
            )
        )
        val viewModel = viewModel(repo)
        viewModel.onAction(RiderBookingUiAction.ServiceTierChanged(RiderBookingInput.CAR))
        created(viewModel)
        viewModel.onAction(RiderBookingUiAction.RefreshCreatedTrip)
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.onAction(RiderBookingUiAction.StartNewBooking)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = current(viewModel)
        assertTrue("expected Editing but was $state", state is RiderBookingUiState.Editing)
        val editing = state as RiderBookingUiState.Editing
        assertEquals("10.772", editing.input.pickupLatitude)
        assertEquals("106.698", editing.input.pickupLongitude)
        assertEquals("10.818", editing.input.dropoffLatitude)
        assertEquals("106.652", editing.input.dropoffLongitude)
        assertEquals(RiderBookingInput.CAR, editing.input.serviceTier)
        assertEquals(RiderBookingInput.CASH, editing.input.paymentMethod)
        assertTrue(editing.canSubmit)
    }

    @Test
    fun `a settled trip reaches the new-booking state through a match failure too`() = runTest {
        val repo = FakeTripRepository(
            created = snapshot(state = "MATCHING"),
            reads = ArrayDeque(
                listOf(Result.success(snapshot(state = "MATCH_FAILED", statusVersion = 2L)))
            )
        )
        val viewModel = viewModel(repo)
        created(viewModel)
        viewModel.onAction(RiderBookingUiAction.RefreshCreatedTrip)
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.onAction(RiderBookingUiAction.StartNewBooking)
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(current(viewModel) is RiderBookingUiState.Editing)
    }

    private class FakeQuoteRepository(private val quote: RideQuote) : QuoteRepository {
        override suspend fun getQuote(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            serviceTier: String,
            paymentMethod: String,
            promoCode: String?
        ): Result<RideQuote> = Result.success(quote)
    }

    private fun quote(expiresAt: Instant): RideQuote = RideQuote(
        quoteId = "6f1c8e4e-0000-0000-0000-0000000000aa",
        fareAmountMinor = 49_000L,
        currency = "VND",
        priceVersion = "p1-v1",
        frozenAt = Instant.parse("2026-11-27T08:00:00Z"),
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
            promoCode = null,
            promoDiscountMinor = 0L,
            taxMinor = 5_800L,
            taxMode = "INCLUDED",
            commissionMinor = 12_000L,
            driverNetMinor = 56_000L,
            totalMinor = 49_000L,
            distanceMeters = 4_300.0,
            durationSeconds = 660.0,
            distanceSource = "VALHALLA",
            membershipTier = "GOLD",
            membershipDiscountMinor = 0L
        ),
        promoCode = null,
        distanceSource = "VALHALLA"
    )

    @Test
    fun `a retained quote that expired cannot re-enable the new booking submit`() = runTest {
        // Production wiring: a QuoteRepository is bound, so the submit gate
        // requires a current quote. Re-booking after a settled Trip must not
        // show an enabled button that submitRide() would silently refuse.
        var now = Instant.parse("2026-11-27T08:00:00Z")
        val repo = FakeTripRepository(
            created = snapshot(state = "MATCHING"),
            reads = ArrayDeque(
                listOf(Result.success(snapshot(state = "MATCH_FAILED", statusVersion = 2L)))
            )
        )
        val viewModel = RiderBookingViewModel(
            tripRepository = repo,
            recoveryPreferencesRepository = null,
            quoteRepository = FakeQuoteRepository(quote(expiresAt = now.plusSeconds(120))),
            nowProvider = { now },
            keyGenerator = { "retained-quote-key" }
        )
        fillValidInput(viewModel)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(
            "the quote flow must settle before the trip is created",
            RiderQuoteUiState.Ready::class.java,
            (current(viewModel) as RiderBookingUiState.Editing).quote::class.java
        )
        viewModel.onAction(RiderBookingUiAction.SubmitRide)
        testDispatcher.scheduler.advanceUntilIdle()
        created(viewModel)
        viewModel.onAction(RiderBookingUiAction.RefreshCreatedTrip)
        testDispatcher.scheduler.advanceUntilIdle()

        // Time passes while the Rider reads the confirmation.
        now = now.plusSeconds(600)
        viewModel.onAction(RiderBookingUiAction.StartNewBooking)
        testDispatcher.scheduler.advanceUntilIdle()

        val editing = current(viewModel) as RiderBookingUiState.Editing
        assertEquals("10.772", editing.input.pickupLatitude)
        assertFalse(
            "an expired retained quote must not enable submit",
            editing.canSubmit
        )
    }
}
