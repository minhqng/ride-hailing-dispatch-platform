package dev.ridehailing.mobile.presentation.rider.history

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.RideHistoryItem
import dev.ridehailing.mobile.domain.trip.RideHistoryPage
import dev.ridehailing.mobile.domain.trip.RideProductRepository
import dev.ridehailing.mobile.domain.trip.RideRating
import dev.ridehailing.mobile.domain.trip.RideReceipt
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

/**
 * History refreshes itself while visible. The automatic read must not flash the
 * full-page loader, close the receipt/rating overlay, drop appended pages, or
 * stack on an in-flight read.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderTripHistoryAutoRefreshTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun runCurrent() {
        testDispatcher.scheduler.runCurrent()
    }

    private fun item(tripId: String, state: String = "COMPLETED") = RideHistoryItem(
        tripId = tripId,
        state = state,
        statusVersion = 8L,
        serviceTier = "CAR",
        paymentMethod = "CARD",
        pickup = GeoPoint(10.772, 106.698),
        dropoff = GeoPoint(10.818, 106.652),
        fareAmountMinor = 152000L,
        fareCurrency = "VND",
        createdAt = "2026-11-27T08:00:00Z",
        lastUpdatedAt = "2026-11-27T08:10:00Z",
        completedAt = "2026-11-27T08:10:00Z"
    )

    private fun receipt(tripId: String = "trip-1") = RideReceipt(
        tripId = tripId,
        state = "COMPLETED",
        serviceTier = "CAR",
        paymentMethod = "CARD",
        pickup = GeoPoint(10.772, 106.698),
        dropoff = GeoPoint(10.818, 106.652),
        distanceKm = 7.17,
        fareMinor = 152000L,
        tipMinor = 0L,
        discountMinor = 0L,
        totalMinor = 152000L,
        chargedMinor = 152000L,
        currency = "VND",
        paymentAuthorized = true,
        paymentStatus = "CAPTURED",
        driverId = "driver-a",
        requestedAt = "2026-11-27T08:00:00Z",
        completedAt = "2026-11-27T08:10:00Z"
    )

    private val prefs = object : RecoveryPreferencesRepository {
        override val activeTripId: Flow<String?> = MutableStateFlow(null)
        override val lastRole: Flow<String?> = MutableStateFlow(null)
        override val safeUiPreference: Flow<String?> = MutableStateFlow(null)
        override suspend fun setActiveTripId(tripId: String?) {}
        override suspend fun setLastRole(role: String?) {}
        override suspend fun setSafeUiPreference(preference: String?) {}
        override suspend fun clearActiveTripId() {}
        override suspend fun clearActiveTripIdIfMatches(expectedTripId: String): Boolean = false
        override suspend fun clearAll() {}
    }

    private class ProductRepository : TripRepository, RideProductRepository {
        val historyGates = mutableListOf<CompletableDeferred<Result<RideHistoryPage>>>()
        var receiptResult: Result<RideReceipt> = Result.failure(IllegalStateException("unset"))
        var historyCalls = 0

        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(null)
        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> = Result.success(null)
        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> = Result.failure(UnsupportedOperationException())

        override suspend fun getRideHistory(
            limit: Int,
            cursor: String?
        ): Result<RideHistoryPage> {
            historyCalls++
            val gate = CompletableDeferred<Result<RideHistoryPage>>()
            historyGates.add(gate)
            return gate.await()
        }

        override suspend fun getRideReceipt(tripId: String): Result<RideReceipt> = receiptResult
        override suspend fun rateRide(
            tripId: String,
            stars: Int,
            tipMinor: Long
        ): Result<RideRating> = Result.failure(UnsupportedOperationException())
    }

    private fun content(viewModel: RiderTripHistoryViewModel): RiderTripHistoryUiState.Content {
        val state = viewModel.uiState.value
        assertTrue("Expected Content but was $state", state is RiderTripHistoryUiState.Content)
        return state as RiderTripHistoryUiState.Content
    }

    @Test
    fun `history polls every thirty seconds`() {
        assertEquals(30.seconds, RiderTripHistoryRefreshInterval)
    }

    @Test
    fun `automatic refresh keeps the list and open receipt while staying off the loader`() = runTest {
        val repository = ProductRepository()
        repository.receiptResult = Result.success(receipt())
        val viewModel = RiderTripHistoryViewModel(repository, prefs)
        runCurrent()
        repository.historyGates[0].complete(
            Result.success(RideHistoryPage(listOf(item("trip-1")), null))
        )
        runCurrent()
        viewModel.onAction(RiderTripHistoryUiAction.LoadReceipt("trip-1"))
        runCurrent()
        val loadedReceipt = content(viewModel).receipt as RiderReceiptUiState.Loaded
        assertSame(loadedReceipt, content(viewModel).receipt)

        viewModel.onAction(RiderTripHistoryUiAction.AutoRefresh)
        runCurrent()

        assertEquals(2, repository.historyGates.size)
        assertTrue(
            "automatic refresh must keep the settled list, not a loader",
            viewModel.uiState.value is RiderTripHistoryUiState.Content
        )

        repository.historyGates[1].complete(
            Result.success(RideHistoryPage(listOf(item("trip-1"), item("trip-2")), "cursor-2"))
        )
        runCurrent()

        val state = content(viewModel)
        assertEquals(listOf("trip-1", "trip-2"), state.trips.map { it.tripId })
        assertEquals("cursor-2", state.nextCursor)
        assertSame("the open receipt must survive the automatic refresh", loadedReceipt, state.receipt)
    }

    @Test
    fun `automatic refresh preserves appended pages and their cursor`() = runTest {
        val repository = ProductRepository()
        val viewModel = RiderTripHistoryViewModel(repository, prefs)
        runCurrent()
        repository.historyGates[0].complete(
            Result.success(RideHistoryPage(listOf(item("trip-1")), "cursor-1"))
        )
        runCurrent()
        viewModel.onAction(RiderTripHistoryUiAction.LoadMore)
        runCurrent()
        repository.historyGates[1].complete(
            Result.success(RideHistoryPage(listOf(item("trip-2")), null))
        )
        runCurrent()
        assertEquals(2, content(viewModel).trips.size)

        viewModel.onAction(RiderTripHistoryUiAction.AutoRefresh)
        runCurrent()
        repository.historyGates[2].complete(
            Result.success(RideHistoryPage(listOf(item("trip-1")), "cursor-1"))
        )
        runCurrent()

        val state = content(viewModel)
        assertEquals(
            "an automatic first-page read must not discard already loaded pages",
            listOf("trip-1", "trip-2"),
            state.trips.map { it.tripId }
        )
        assertEquals("the retained page cursor must not regress", null, state.nextCursor)
    }

    @Test
    fun `automatic refresh never overlaps an in-flight read`() = runTest {
        val repository = ProductRepository()
        val viewModel = RiderTripHistoryViewModel(repository, prefs)
        runCurrent()

        viewModel.onAction(RiderTripHistoryUiAction.AutoRefresh)
        runCurrent()

        assertEquals("a pending initial read must not be duplicated", 1, repository.historyGates.size)
    }

    @Test
    fun `automatic failure keeps the settled list instead of an error page`() = runTest {
        val repository = ProductRepository()
        val viewModel = RiderTripHistoryViewModel(repository, prefs)
        runCurrent()
        repository.historyGates[0].complete(
            Result.success(RideHistoryPage(listOf(item("trip-1")), null))
        )
        runCurrent()

        viewModel.onAction(RiderTripHistoryUiAction.AutoRefresh)
        runCurrent()
        repository.historyGates[1].complete(Result.failure(java.io.IOException("offline")))
        runCurrent()

        val state = content(viewModel)
        assertEquals(listOf("trip-1"), state.trips.map { it.tripId })
    }
}
