package dev.ridehailing.mobile.presentation.rider.history

import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.RideHistoryItem
import dev.ridehailing.mobile.domain.trip.RideHistoryPage
import dev.ridehailing.mobile.domain.trip.RideProductRepository
import dev.ridehailing.mobile.domain.trip.RideRating
import dev.ridehailing.mobile.domain.trip.RideReceipt
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class RiderTripHistoryProductTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun item(
        tripId: String,
        state: String = "COMPLETED",
        serviceTier: String = "CAR"
    ) = RideHistoryItem(
        tripId = tripId,
        state = state,
        statusVersion = 8L,
        serviceTier = serviceTier,
        paymentMethod = "CARD",
        pickup = GeoPoint(10.772, 106.698),
        dropoff = GeoPoint(10.818, 106.652),
        fareAmountMinor = 152000L,
        fareCurrency = "VND",
        createdAt = "2026-11-27T08:00:00Z",
        lastUpdatedAt = "2026-11-27T08:10:00Z",
        completedAt = "2026-11-27T08:10:00Z"
    )

    private fun receipt(tripId: String = "trip-1", rating: RideRating? = null) = RideReceipt(
        tripId = tripId,
        state = "COMPLETED",
        serviceTier = "CAR",
        paymentMethod = "CARD",
        pickup = GeoPoint(10.772, 106.698),
        dropoff = GeoPoint(10.818, 106.652),
        distanceKm = 7.17,
        fareMinor = 152000L,
        tipMinor = 10000L,
        discountMinor = 0L,
        totalMinor = 162000L,
        chargedMinor = 162000L,
        currency = "VND",
        paymentAuthorized = true,
        paymentStatus = "CAPTURED",
        driverId = "driver-a",
        requestedAt = "2026-11-27T08:00:00Z",
        completedAt = "2026-11-27T08:10:00Z",
        rating = rating
    )

    private val emptyPrefs = object : RecoveryPreferencesRepository {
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

    private class ProductTripRepository : TripRepository, RideProductRepository {
        var pages = ArrayDeque<Result<RideHistoryPage>>()
        var receiptResult: Result<RideReceipt> = Result.failure(IllegalStateException("unset"))
        var ratingResult: Result<RideRating> = Result.failure(IllegalStateException("unset"))
        val historyCalls = mutableListOf<Pair<Int, String?>>()
        var receiptCalls = 0
        var receiptDelayMs = 0L
        var ratingCalls = 0

        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(null)
        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> = Result.success(null)
        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> = Result.failure(UnsupportedOperationException())

        override suspend fun getRideHistory(limit: Int, cursor: String?): Result<RideHistoryPage> {
            historyCalls += limit to cursor
            return if (pages.isEmpty()) Result.success(RideHistoryPage(emptyList(), null)) else pages.removeFirst()
        }

        override suspend fun getRideReceipt(tripId: String): Result<RideReceipt> {
            receiptCalls++
            kotlinx.coroutines.delay(receiptDelayMs)
            return receiptResult
        }

        override suspend fun rateRide(tripId: String, stars: Int, tipMinor: Long): Result<RideRating> {
            ratingCalls++
            return ratingResult
        }
    }

    private fun content(vm: RiderTripHistoryViewModel): RiderTripHistoryUiState.Content {
        val state = vm.uiState.value
        assertTrue("Expected Content, was $state", state is RiderTripHistoryUiState.Content)
        return state as RiderTripHistoryUiState.Content
    }

    @Test
    fun `open cash receipt survives a failed tick and stops refreshing once collected`() = runTest {
        val repo = ProductTripRepository()
        val trip = item("trip-1").copy(paymentMethod = "CASH")
        repeat(4) { repo.pages.addLast(Result.success(RideHistoryPage(listOf(trip), null))) }
        val vm = RiderTripHistoryViewModel(repo, emptyPrefs)
        advanceUntilIdle()
        val pending = receipt().copy(paymentMethod = "CASH", paymentStatus = "CASH_PENDING_COLLECTION")
        repo.receiptResult = Result.success(pending)
        vm.onAction(RiderTripHistoryUiAction.LoadReceipt("trip-1"))
        advanceUntilIdle()
        repo.receiptResult = Result.failure(IOException())
        vm.onAction(RiderTripHistoryUiAction.AutoRefresh)
        advanceUntilIdle()
        assertEquals(pending, (content(vm).receipt as RiderReceiptUiState.Loaded).receipt)
        repo.receiptResult = Result.success(pending.copy(paymentStatus = "CASH_COLLECTED", cashCollected = true))
        repeat(2) {
            vm.onAction(RiderTripHistoryUiAction.AutoRefresh)
            advanceUntilIdle()
        }
        assertTrue((content(vm).receipt as RiderReceiptUiState.Loaded).receipt.cashCollected)
        assertEquals(3, repo.receiptCalls)
    }

    @Test
    fun `a late cash refresh cannot reopen a dismissed receipt or stack requests`() = runTest {
        val repo = ProductTripRepository()
        val trip = item("trip-1").copy(paymentMethod = "CASH")
        repeat(3) { repo.pages.addLast(Result.success(RideHistoryPage(listOf(trip), null))) }
        val vm = RiderTripHistoryViewModel(repo, emptyPrefs)
        advanceUntilIdle()
        val pending = receipt().copy(paymentMethod = "CASH", paymentStatus = "CASH_PENDING_COLLECTION")
        repo.receiptResult = Result.success(pending)
        vm.onAction(RiderTripHistoryUiAction.LoadReceipt("trip-1"))
        advanceUntilIdle()
        repo.receiptDelayMs = 1000
        repo.receiptResult = Result.success(pending.copy(paymentStatus = "CASH_COLLECTED", cashCollected = true))
        repeat(2) {
            vm.onAction(RiderTripHistoryUiAction.AutoRefresh)
            runCurrent()
        }
        vm.onAction(RiderTripHistoryUiAction.DismissReceipt)
        advanceUntilIdle()
        assertEquals(2, repo.receiptCalls)
        assertNull(content(vm).receipt)
    }

    @Test
    fun `backend history maps service tier and keeps the next cursor`() = runTest {
        val repo = ProductTripRepository()
        repo.pages.addLast(Result.success(RideHistoryPage(listOf(item("trip-1")), "cursor-1")))
        val vm = RiderTripHistoryViewModel(repo, emptyPrefs)
        advanceUntilIdle()

        val state = content(vm)
        assertEquals(1, state.trips.size)
        assertEquals("CAR", state.trips[0].serviceTier)
        assertEquals("CARD", state.trips[0].paymentMethod)
        assertEquals("cursor-1", state.nextCursor)
        assertEquals(ReceiptPresentation.OnDemand, state.trips[0].receiptState)
    }

    @Test
    fun `backend history empty is an honest empty state`() = runTest {
        val repo = ProductTripRepository()
        val vm = RiderTripHistoryViewModel(repo, emptyPrefs)
        advanceUntilIdle()

        assertTrue(vm.uiState.value is RiderTripHistoryUiState.Empty)
    }

    @Test
    fun `backend history failure is an error state`() = runTest {
        val repo = ProductTripRepository()
        repo.pages.addLast(Result.failure(AppErrorException(AppError.Transient("History unavailable."))))
        val vm = RiderTripHistoryViewModel(repo, emptyPrefs)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state is RiderTripHistoryUiState.Error)
        assertEquals("History unavailable.", (state as RiderTripHistoryUiState.Error).message)
    }

    @Test
    fun `unsupported history endpoint falls back to the v1 shell`() = runTest {
        val repo = ProductTripRepository()
        repo.pages.addLast(Result.failure(UnsupportedOperationException("old backend")))
        val vm = RiderTripHistoryViewModel(repo, emptyPrefs)
        advanceUntilIdle()

        // The fallback confirms nothing (empty pointer/active) and stays honest.
        assertTrue(vm.uiState.value is RiderTripHistoryUiState.Empty)
    }

    @Test
    fun `load more appends the next page without duplicates`() = runTest {
        val repo = ProductTripRepository()
        repo.pages.addLast(Result.success(RideHistoryPage(listOf(item("trip-1")), "cursor-1")))
        repo.pages.addLast(Result.success(RideHistoryPage(listOf(item("trip-1"), item("trip-2")), null)))
        val vm = RiderTripHistoryViewModel(repo, emptyPrefs)
        advanceUntilIdle()

        vm.onAction(RiderTripHistoryUiAction.LoadMore)
        advanceUntilIdle()

        val state = content(vm)
        assertEquals(listOf("trip-1", "trip-2"), state.trips.map { it.tripId })
        assertNull(state.nextCursor)
        assertEquals(20 to "cursor-1", repo.historyCalls.last())
    }

    @Test
    fun `receipt loads and rating submits into the content overlay`() = runTest {
        val repo = ProductTripRepository()
        repo.pages.addLast(Result.success(RideHistoryPage(listOf(item("trip-1")), null)))
        repo.receiptResult = Result.success(receipt())
        val rating = RideRating("trip-1", 5, 10000L, "driver-a", "2026-11-27T08:11:00Z")
        repo.ratingResult = Result.success(rating)
        val vm = RiderTripHistoryViewModel(repo, emptyPrefs)
        advanceUntilIdle()

        vm.onAction(RiderTripHistoryUiAction.LoadReceipt("trip-1"))
        advanceUntilIdle()
        val loaded = content(vm).receipt as RiderReceiptUiState.Loaded
        assertEquals(162000L, loaded.receipt.totalMinor)

        vm.onAction(RiderTripHistoryUiAction.SubmitRating("trip-1", 5, 10000L))
        advanceUntilIdle()
        val submitted = content(vm).receipt as RiderReceiptUiState.RatingSubmitted
        assertEquals(5, submitted.rating.stars)
        assertEquals(10000L, submitted.receipt.tipMinor)
        assertEquals(1, repo.ratingCalls)
    }

    @Test
    fun `receipt failure stays visible and never fabricates a receipt`() = runTest {
        val repo = ProductTripRepository()
        repo.pages.addLast(Result.success(RideHistoryPage(listOf(item("trip-1")), null)))
        repo.receiptResult = Result.failure(AppErrorException(AppError.Conflict("Receipt is not available yet.")))
        val vm = RiderTripHistoryViewModel(repo, emptyPrefs)
        advanceUntilIdle()

        vm.onAction(RiderTripHistoryUiAction.LoadReceipt("trip-1"))
        advanceUntilIdle()

        val state = content(vm).receipt
        assertTrue(state is RiderReceiptUiState.Error)
        assertEquals("Receipt is not available yet.", (state as RiderReceiptUiState.Error).message)
    }

    @Test
    fun `receipt failure demotes only the requested trip to unavailable`() = runTest {
        val repo = ProductTripRepository()
        repo.pages.addLast(
            Result.success(RideHistoryPage(listOf(item("trip-1"), item("trip-2")), null))
        )
        repo.receiptResult = Result.failure(IllegalStateException("offline"))
        val vm = RiderTripHistoryViewModel(repo, emptyPrefs)
        advanceUntilIdle()
        // Terminal trips start neutral: a receipt exists and is fetched on demand.
        assertEquals(
            listOf(ReceiptPresentation.OnDemand, ReceiptPresentation.OnDemand),
            content(vm).trips.map { it.receiptState }
        )

        vm.onAction(RiderTripHistoryUiAction.LoadReceipt("trip-1"))
        advanceUntilIdle()

        val state = content(vm)
        assertEquals(ReceiptPresentation.ReceiptUnavailable, state.trips[0].receiptState)
        // One Trip's settled failure never speaks for another Trip.
        assertEquals(ReceiptPresentation.OnDemand, state.trips[1].receiptState)
    }

    @Test
    fun `successful receipt load never marks the trip unavailable`() = runTest {
        val repo = ProductTripRepository()
        repo.pages.addLast(Result.success(RideHistoryPage(listOf(item("trip-1")), null)))
        repo.receiptResult = Result.success(receipt())
        val vm = RiderTripHistoryViewModel(repo, emptyPrefs)
        advanceUntilIdle()

        vm.onAction(RiderTripHistoryUiAction.LoadReceipt("trip-1"))
        advanceUntilIdle()

        val state = content(vm)
        assertTrue(state.receipt is RiderReceiptUiState.Loaded)
        assertEquals(ReceiptPresentation.OnDemand, state.trips[0].receiptState)
    }

    @Test
    fun `receipt loading carries the requested trip id`() = runTest {
        val repo = ProductTripRepository()
        repo.pages.addLast(
            Result.success(RideHistoryPage(listOf(item("trip-1"), item("trip-2")), null))
        )
        repo.receiptResult = Result.success(receipt("trip-2"))
        val vm = RiderTripHistoryViewModel(repo, emptyPrefs)
        advanceUntilIdle()

        vm.onAction(RiderTripHistoryUiAction.LoadReceipt("trip-2"))

        // Read before the load settles: Loading must name the row it belongs to
        // so only that card shows the in-flight copy.
        val loading = content(vm).receipt as RiderReceiptUiState.Loading
        assertEquals("trip-2", loading.tripId)
        advanceUntilIdle()
    }

    @Test
    fun `backend history content notice is Vietnamese`() = runTest {
        val repo = ProductTripRepository()
        repo.pages.addLast(Result.success(RideHistoryPage(listOf(item("trip-1")), null)))
        val vm = RiderTripHistoryViewModel(repo, emptyPrefs)
        advanceUntilIdle()

        assertEquals(
            "Đang hiển thị các chuyến đi gần đây nhất từ máy chủ. " +
                "Các chuyến cũ hơn sẽ tải khi bạn cuộn xuống.",
            content(vm).notice
        )
    }

    @Test
    fun `backend history empty message is Vietnamese`() = runTest {
        val repo = ProductTripRepository()
        val vm = RiderTripHistoryViewModel(repo, emptyPrefs)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state is RiderTripHistoryUiState.Empty)
        assertEquals(
            "Tài khoản này chưa có chuyến đi nào.",
            (state as RiderTripHistoryUiState.Empty).message
        )
    }

    @Test
    fun `standalone history shell empty message is Vietnamese`() = runTest {
        val vm = RiderTripHistoryViewModel(null, null)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state is RiderTripHistoryUiState.Empty)
        assertEquals(
            "Lịch sử chuyến đi chưa khả dụng trong môi trường này.",
            (state as RiderTripHistoryUiState.Empty).message
        )
    }

    @Test
    fun `pagination failure fallback is Vietnamese`() = runTest {
        val repo = ProductTripRepository()
        repo.pages.addLast(Result.success(RideHistoryPage(listOf(item("trip-1")), "cursor-1")))
        repo.pages.addLast(Result.failure(IllegalStateException()))
        val vm = RiderTripHistoryViewModel(repo, emptyPrefs)
        advanceUntilIdle()

        vm.onAction(RiderTripHistoryUiAction.LoadMore)
        advanceUntilIdle()

        assertEquals("Không thể tải thêm chuyến đi.", content(vm).paginationError)
    }

    @Test
    fun `receipt failure fallback is Vietnamese`() = runTest {
        val repo = ProductTripRepository()
        repo.pages.addLast(Result.success(RideHistoryPage(listOf(item("trip-1")), null)))
        repo.receiptResult = Result.failure(IllegalStateException())
        val vm = RiderTripHistoryViewModel(repo, emptyPrefs)
        advanceUntilIdle()

        vm.onAction(RiderTripHistoryUiAction.LoadReceipt("trip-1"))
        advanceUntilIdle()

        val state = content(vm).receipt
        assertTrue(state is RiderReceiptUiState.Error)
        assertEquals("Không thể tải hoá đơn.", (state as RiderReceiptUiState.Error).message)
        assertEquals("trip-1", state.tripId)
    }

    @Test
    fun `out-of-range rating fails with Vietnamese copy and never writes`() = runTest {
        val repo = ProductTripRepository()
        repo.pages.addLast(Result.success(RideHistoryPage(listOf(item("trip-1")), null)))
        repo.receiptResult = Result.success(receipt())
        val vm = RiderTripHistoryViewModel(repo, emptyPrefs)
        advanceUntilIdle()

        vm.onAction(RiderTripHistoryUiAction.LoadReceipt("trip-1"))
        advanceUntilIdle()
        vm.onAction(RiderTripHistoryUiAction.SubmitRating("trip-1", 0, 0L))
        advanceUntilIdle()

        val state = content(vm).receipt
        assertTrue(state is RiderReceiptUiState.RatingFailed)
        assertEquals(
            "Hãy chọn số sao từ 1 đến 5.",
            (state as RiderReceiptUiState.RatingFailed).message
        )
        assertEquals(0, repo.ratingCalls)
    }

    @Test
    fun `rating failure fallback is Vietnamese`() = runTest {
        val repo = ProductTripRepository()
        repo.pages.addLast(Result.success(RideHistoryPage(listOf(item("trip-1")), null)))
        repo.receiptResult = Result.success(receipt())
        repo.ratingResult = Result.failure(IllegalStateException())
        val vm = RiderTripHistoryViewModel(repo, emptyPrefs)
        advanceUntilIdle()

        vm.onAction(RiderTripHistoryUiAction.LoadReceipt("trip-1"))
        advanceUntilIdle()
        vm.onAction(RiderTripHistoryUiAction.SubmitRating("trip-1", 5, 0L))
        advanceUntilIdle()

        val state = content(vm).receipt
        assertTrue(state is RiderReceiptUiState.RatingFailed)
        assertEquals(
            "Không thể gửi đánh giá.",
            (state as RiderReceiptUiState.RatingFailed).message
        )
    }

    @Test
    fun `non-capability repository does not call history and keeps v1 behavior`() = runTest {
        val legacy = object : TripRepository {
            override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.failure(IOException("offline"))
            override suspend fun getTripById(tripId: String): Result<TripSnapshot?> = Result.success(null)
            override suspend fun createRide(
                pickup: GeoPoint,
                dropoff: GeoPoint,
                idempotencyKey: String
            ): Result<TripSnapshot> = Result.failure(UnsupportedOperationException())
        }
        val vm = RiderTripHistoryViewModel(legacy, emptyPrefs)
        advanceUntilIdle()

        assertTrue(vm.uiState.value is RiderTripHistoryUiState.Error)
    }
}
