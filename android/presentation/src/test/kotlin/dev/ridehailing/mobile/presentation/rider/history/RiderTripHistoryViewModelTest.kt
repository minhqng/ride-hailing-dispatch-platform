package dev.ridehailing.mobile.presentation.rider.history

import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import kotlinx.coroutines.CancellationException

/**
 * D-W09-S6 activity/history shell ViewModel oracle.
 *
 * The shell presents exactly what the canonical contracts confirm: per-Trip
 * readback (terminal-readable) and the active lookup. No history endpoint is
 * invented, no payment success or receipt is fabricated, the pointer is only
 * cleared through the atomic CAS of the exact observed identity, and every
 * load is generation-fenced.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderTripHistoryViewModelTest {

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

    private fun snapshot(
        tripId: String,
        state: String = "COMPLETED"
    ) = TripSnapshot(
        tripId = tripId,
        state = state,
        statusVersion = 9L,
        pickup = GeoPoint(10.772, 106.698),
        dropoff = GeoPoint(10.818, 106.652),
        fareAmountMinor = 185000L,
        fareCurrency = "VND",
        matchingRound = 1,
        createdAt = "2026-10-25T09:00:00Z",
        lastUpdatedAt = "2026-10-25T09:05:00Z"
    )

    private class GatedTripRepository : TripRepository {
        val byIdGates = mutableListOf<Pair<String, CompletableDeferred<Result<TripSnapshot?>>>>()
        val activeGates = mutableListOf<CompletableDeferred<Result<TripSnapshot?>>>()
        var createRideCalls = 0

        override suspend fun getActiveTrip(): Result<TripSnapshot?> {
            val gate = CompletableDeferred<Result<TripSnapshot?>>()
            activeGates.add(gate)
            return gate.await()
        }

        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> {
            val gate = CompletableDeferred<Result<TripSnapshot?>>()
            byIdGates.add(tripId to gate)
            return gate.await()
        }

        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> {
            createRideCalls++
            throw UnsupportedOperationException("History never creates a Ride")
        }
    }

    private class FakeRecoveryPreferencesRepository(
        initialTripId: String? = null
    ) : RecoveryPreferencesRepository {
        val tripIdFlow = MutableStateFlow(initialTripId)
        var clearCalls = 0
        var clearFailure: Exception? = null

        override val activeTripId: Flow<String?> = tripIdFlow
        override val lastRole: Flow<String?> = MutableStateFlow(null)
        override val safeUiPreference: Flow<String?> = MutableStateFlow(null)

        override suspend fun setActiveTripId(tripId: String?) {
            tripIdFlow.value = tripId
        }

        override suspend fun setLastRole(role: String?) {}
        override suspend fun setSafeUiPreference(preference: String?) {}

        override suspend fun clearActiveTripId() {
            clearCalls++
            tripIdFlow.value = null
        }

        override suspend fun clearActiveTripIdIfMatches(expectedTripId: String): Boolean {
            clearFailure?.let { throw it }
            if (tripIdFlow.value != expectedTripId) return false
            clearCalls++
            tripIdFlow.value = null
            return true
        }

        override suspend fun clearAll() {
            clearCalls++
            tripIdFlow.value = null
        }
    }

    private fun content(viewModel: RiderTripHistoryViewModel): RiderTripHistoryUiState.Content {
        val state = viewModel.uiState.value
        assertTrue("Expected Content but was $state", state is RiderTripHistoryUiState.Content)
        return state as RiderTripHistoryUiState.Content
    }

    @Test
    fun `empty history marker cleanup IO failure surfaces error and preserves pointer`() = runTest {
        val repository = GatedTripRepository()
        val recovery = FakeRecoveryPreferencesRepository("old-trip")
        recovery.clearFailure = IOException("disk unavailable")
        val viewModel = RiderTripHistoryViewModel(repository, recovery)
        runCurrent()
        repository.byIdGates.single().second.complete(Result.success(null))
        runCurrent()
        repository.activeGates.single().complete(Result.success(null))
        runCurrent()
        assertTrue(viewModel.uiState.value is RiderTripHistoryUiState.Error)
        assertEquals("old-trip", recovery.tripIdFlow.value)
        assertEquals(0, recovery.clearCalls)
    }

    @Test
    fun `live fallback marker cleanup IO failure surfaces error and preserves pointer`() = runTest {
        val repository = GatedTripRepository()
        val recovery = FakeRecoveryPreferencesRepository("old-trip")
        recovery.clearFailure = IOException("disk unavailable")
        val viewModel = RiderTripHistoryViewModel(repository, recovery)
        runCurrent()
        repository.byIdGates.single().second.complete(Result.success(null))
        runCurrent()
        repository.activeGates.single().complete(Result.success(snapshot("new-trip", "MATCHING")))
        runCurrent()
        assertTrue(viewModel.uiState.value is RiderTripHistoryUiState.Error)
        assertEquals("old-trip", recovery.tripIdFlow.value)
        assertEquals(0, recovery.clearCalls)
    }

    @Test
    fun `history cleanup cancellation does not publish empty history`() = runTest {
        val repository = GatedTripRepository()
        val recovery = FakeRecoveryPreferencesRepository("old-trip")
        recovery.clearFailure = CancellationException("screen closed")
        val viewModel = RiderTripHistoryViewModel(repository, recovery)
        runCurrent()
        repository.byIdGates.single().second.complete(Result.success(null))
        runCurrent()
        repository.activeGates.single().complete(Result.success(null))
        runCurrent()
        assertTrue(viewModel.uiState.value is RiderTripHistoryUiState.Loading)
        assertEquals("old-trip", recovery.tripIdFlow.value)
        assertEquals(0, recovery.clearCalls)
    }

    @Test
    fun `H-A confirmed terminal pointer trip renders and survives an empty active lookup`() = runTest {
        val repository = GatedTripRepository()
        val recovery = FakeRecoveryPreferencesRepository("trip-done")
        val viewModel = RiderTripHistoryViewModel(repository, recovery)

        runCurrent()
        assertEquals(1, repository.byIdGates.size)
        assertEquals("trip-done", repository.byIdGates[0].first)
        repository.byIdGates[0].second.complete(Result.success(snapshot("trip-done")))
        runCurrent()

        // Terminal pointer: the shell still checks the canonical active lookup
        // for a newer ride before presenting.
        assertEquals(1, repository.activeGates.size)
        repository.activeGates[0].complete(Result.success(null))
        runCurrent()

        val state = content(viewModel)
        assertEquals(1, state.trips.size)
        assertEquals("trip-done", state.trips[0].tripId)
        assertEquals("COMPLETED", state.trips[0].state)
        // Terminal: the receipt is available on demand, not withheld.
        assertEquals(ReceiptPresentation.OnDemand, state.trips[0].receiptState)
        // The pointer was canonically confirmed: it is never cleared.
        assertEquals("trip-done", recovery.tripIdFlow.value)
        assertEquals(0, recovery.clearCalls)
        assertEquals(0, repository.createRideCalls)
    }

    @Test
    fun `H-J confirmed live pointer trip renders without a redundant active lookup`() = runTest {
        val repository = GatedTripRepository()
        val recovery = FakeRecoveryPreferencesRepository("trip-live")
        val viewModel = RiderTripHistoryViewModel(repository, recovery)

        runCurrent()
        assertEquals(1, repository.byIdGates.size)
        repository.byIdGates[0].second.complete(
            Result.success(snapshot("trip-live", state = "IN_PROGRESS"))
        )
        runCurrent()

        val state = content(viewModel)
        assertEquals(1, state.trips.size)
        assertEquals("trip-live", state.trips[0].tripId)
        assertEquals(ReceiptPresentation.Pending, state.trips[0].receiptState)
        assertEquals(0, repository.activeGates.size)
        assertEquals(0, recovery.clearCalls)
        assertEquals(0, repository.createRideCalls)
    }

    @Test
    fun `H-K legacy confirmed trip notice is Vietnamese`() = runTest {
        val repository = GatedTripRepository()
        val recovery = FakeRecoveryPreferencesRepository("trip-live")
        val viewModel = RiderTripHistoryViewModel(repository, recovery)

        runCurrent()
        repository.byIdGates[0].second.complete(
            Result.success(snapshot("trip-live", state = "IN_PROGRESS"))
        )
        runCurrent()

        assertEquals(
            "Khi dịch vụ lịch sử chuyến đi chưa được kết nối, màn hình này chỉ " +
                "hiển thị những chuyến đi mà máy chủ xác nhận cho tài khoản của bạn.",
            content(viewModel).notice
        )
    }

    @Test
    fun `H-B stale pointer with a live active ride shows the live ride and clears the stale pointer`() = runTest {
        val repository = GatedTripRepository()
        val recovery = FakeRecoveryPreferencesRepository("trip-gone")
        val viewModel = RiderTripHistoryViewModel(repository, recovery)

        runCurrent()
        repository.byIdGates[0].second.complete(Result.success(null))
        runCurrent()
        assertEquals(1, repository.activeGates.size)
        repository.activeGates[0].complete(Result.success(snapshot("trip-live", state = "MATCHING")))
        runCurrent()

        val state = content(viewModel)
        assertEquals(1, state.trips.size)
        assertEquals("trip-live", state.trips[0].tripId)
        assertEquals(ReceiptPresentation.Pending, state.trips[0].receiptState)
        assertNull(recovery.tripIdFlow.value)
        assertEquals(1, recovery.clearCalls)
        assertEquals(0, repository.createRideCalls)
    }

    @Test
    fun `H-C pointer and active both canonical-empty converge to honest empty and clear the pointer`() = runTest {
        val repository = GatedTripRepository()
        val recovery = FakeRecoveryPreferencesRepository("trip-old")
        val viewModel = RiderTripHistoryViewModel(repository, recovery)

        runCurrent()
        repository.byIdGates[0].second.complete(Result.success(null))
        runCurrent()
        repository.activeGates[0].complete(Result.success(null))
        runCurrent()

        val state = viewModel.uiState.value
        assertTrue(state is RiderTripHistoryUiState.Empty)
        assertNull(recovery.tripIdFlow.value)
        assertEquals(1, recovery.clearCalls)
        assertEquals(0, repository.createRideCalls)
    }

    @Test
    fun `H-D CAS-refused stale clear preserves the newer pointer`() = runTest {
        val repository = GatedTripRepository()
        val recovery = FakeRecoveryPreferencesRepository("trip-v1")
        val viewModel = RiderTripHistoryViewModel(repository, recovery)

        runCurrent()
        repository.byIdGates[0].second.complete(Result.success(null))
        runCurrent()
        recovery.setActiveTripId("trip-v2")
        repository.activeGates[0].complete(Result.success(null))
        runCurrent()

        assertTrue(viewModel.uiState.value is RiderTripHistoryUiState.Empty)
        assertEquals("trip-v2", recovery.tripIdFlow.value)
        assertEquals(0, recovery.clearCalls)
        assertEquals(0, repository.createRideCalls)
    }

    @Test
    fun `H-E by-ID read failure fails honest and keeps the pointer`() = runTest {
        val repository = GatedTripRepository()
        val recovery = FakeRecoveryPreferencesRepository("trip-keep")
        val viewModel = RiderTripHistoryViewModel(repository, recovery)

        runCurrent()
        repository.byIdGates[0].second.complete(
            Result.failure(AppErrorException(AppError.NetworkUnavailable("Network unavailable")))
        )
        runCurrent()

        val state = viewModel.uiState.value
        assertTrue(state is RiderTripHistoryUiState.Error)
        assertEquals("trip-keep", recovery.tripIdFlow.value)
        assertEquals(0, recovery.clearCalls)
        assertEquals(0, repository.createRideCalls)
    }

    @Test
    fun `H-F active lookup failure without pointer fails honest`() = runTest {
        val repository = GatedTripRepository()
        val recovery = FakeRecoveryPreferencesRepository(null)
        val viewModel = RiderTripHistoryViewModel(repository, recovery)

        runCurrent()
        assertEquals(0, repository.byIdGates.size)
        assertEquals(1, repository.activeGates.size)
        repository.activeGates[0].complete(
            Result.failure(AppErrorException(AppError.UnknownOutcome("Outcome unknown")))
        )
        runCurrent()

        assertTrue(viewModel.uiState.value is RiderTripHistoryUiState.Error)
        assertEquals(0, recovery.clearCalls)
        assertEquals(0, repository.createRideCalls)
    }

    @Test
    fun `H-G distinct pointer and live rides both render from canonical reads`() = runTest {
        val repository = GatedTripRepository()
        val recovery = FakeRecoveryPreferencesRepository("trip-done")
        val viewModel = RiderTripHistoryViewModel(repository, recovery)

        runCurrent()
        assertEquals(1, repository.byIdGates.size)
        repository.byIdGates[0].second.complete(Result.success(snapshot("trip-done")))
        runCurrent()
        assertEquals(1, repository.activeGates.size)
        repository.activeGates[0].complete(Result.success(snapshot("trip-live", state = "IN_PROGRESS")))
        runCurrent()

        val state = content(viewModel)
        assertEquals(2, state.trips.size)
        assertEquals("trip-done", state.trips[0].tripId)
        assertEquals("trip-live", state.trips[1].tripId)
        // The pointer trip is canonically confirmed and never cleared.
        assertEquals("trip-done", recovery.tripIdFlow.value)
        assertEquals(0, recovery.clearCalls)
        assertEquals(0, repository.createRideCalls)
    }

    @Test
    fun `H-H stale refresh result is discarded by generation fencing`() = runTest {
        val repository = GatedTripRepository()
        val recovery = FakeRecoveryPreferencesRepository(null)
        val viewModel = RiderTripHistoryViewModel(repository, recovery)

        runCurrent()
        assertEquals(1, repository.activeGates.size)
        repository.activeGates[0].complete(Result.success(snapshot("trip-first")))
        runCurrent()
        assertEquals("trip-first", content(viewModel).trips[0].tripId)

        viewModel.onAction(RiderTripHistoryUiAction.Refresh)
        runCurrent()
        assertEquals(2, repository.activeGates.size)

        viewModel.onAction(RiderTripHistoryUiAction.Refresh)
        runCurrent()
        assertEquals(3, repository.activeGates.size)

        // The first (now superseded) refresh completes late: it must not render.
        // The latest refresh is still pending, so the honest state is Loading;
        // the superseded snapshot must never surface as Content.
        repository.activeGates[1].complete(Result.success(snapshot("trip-superseded")))
        runCurrent()
        assertTrue(viewModel.uiState.value is RiderTripHistoryUiState.Loading)

        repository.activeGates[2].complete(Result.success(snapshot("trip-newest")))
        runCurrent()

        val state = content(viewModel)
        assertEquals(1, state.trips.size)
        assertEquals("trip-newest", state.trips[0].tripId)
        assertEquals(0, recovery.clearCalls)
        assertEquals(0, repository.createRideCalls)
    }

    @Test
    fun `H-I standalone shell without repositories shows honest empty and never fabricates`() = runTest {
        val viewModel = RiderTripHistoryViewModel(null, null)

        runCurrent()

        val state = viewModel.uiState.value
        assertTrue(state is RiderTripHistoryUiState.Empty)
        assertEquals(0, FakeRecoveryPreferencesRepository(null).clearCalls)
    }
}
