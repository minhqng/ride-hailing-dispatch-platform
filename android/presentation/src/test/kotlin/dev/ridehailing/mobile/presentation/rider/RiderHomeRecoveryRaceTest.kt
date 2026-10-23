package dev.ridehailing.mobile.presentation.rider

import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.presentation.rider.home.RiderHomeUiAction
import dev.ridehailing.mobile.presentation.rider.home.RiderHomeUiState
import dev.ridehailing.mobile.presentation.rider.home.RiderHomeViewModel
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

/**
 * D-W09-S1 Rider Home recovery re-entry and stale-result fencing.
 *
 * Every test releases deferred repository results in an explicit order, so the
 * race schedule is deterministic and has no sleeps. A stale read must not
 * overwrite a newer canonical read, must not clear a newer recovery identity,
 * and must never create a Ride.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderHomeRecoveryRaceTest {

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
        state: String = "MATCHING"
    ) = TripSnapshot(
        tripId = tripId,
        state = state,
        statusVersion = 1L,
        pickup = GeoPoint(10.772, 106.698),
        dropoff = GeoPoint(10.818, 106.652),
        fareAmountMinor = 150000L,
        fareCurrency = "VND",
        matchingRound = 0,
        createdAt = "2026-10-23T10:00:00Z",
        lastUpdatedAt = "2026-10-23T10:01:00Z"
    )

    private class GatedTripRepository : TripRepository {
        val activeGates = mutableListOf<CompletableDeferred<Result<TripSnapshot?>>>()
        var createRideCalls = 0

        override suspend fun getActiveTrip(): Result<TripSnapshot?> {
            val gate = CompletableDeferred<Result<TripSnapshot?>>()
            activeGates.add(gate)
            return gate.await()
        }

        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> =
            Result.success(null)

        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> {
            createRideCalls++
            throw UnsupportedOperationException("Rider Home recovery never creates a Ride")
        }
    }

    private class FakeRecoveryPreferencesRepository(
        initialTripId: String? = null
    ) : RecoveryPreferencesRepository {
        val tripIdFlow = MutableStateFlow(initialTripId)
        var clearCalls = 0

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

    private fun content(viewModel: RiderHomeViewModel): RiderHomeUiState.Content {
        val state = viewModel.uiState.value
        assertTrue("Expected Content but was $state", state is RiderHomeUiState.Content)
        return state as RiderHomeUiState.Content
    }

    private fun startOlderAndNewerRead(
        repository: GatedTripRepository,
        recovery: FakeRecoveryPreferencesRepository
    ): RiderHomeViewModel {
        val viewModel = RiderHomeViewModel(repository, recovery)
        runCurrent()
        assertEquals(1, repository.activeGates.size)

        viewModel.onAction(RiderHomeUiAction.Refresh)
        runCurrent()
        assertEquals(2, repository.activeGates.size)
        return viewModel
    }

    @Test
    fun `S1-A stale null after newer active trip keeps Trip B and newer marker`() = runTest {
        val repository = GatedTripRepository()
        val recovery = FakeRecoveryPreferencesRepository("trip-A")
        val viewModel = startOlderAndNewerRead(repository, recovery)

        repository.activeGates[1].complete(Result.success(snapshot("trip-B")))
        runCurrent()
        assertEquals("trip-B", content(viewModel).activeTripId)

        // A newer operation has persisted the newer recovery identity while the
        // original read is still allowed to return.
        recovery.setActiveTripId("trip-B")
        repository.activeGates[0].complete(Result.success(null))
        runCurrent()

        assertEquals("trip-B", content(viewModel).activeTripId)
        assertEquals("trip-B", recovery.tripIdFlow.value)
        assertEquals(0, recovery.clearCalls)
        assertEquals(0, repository.createRideCalls)
    }

    @Test
    fun `S1-B stale failure after newer active trip cannot overwrite Trip B`() = runTest {
        val repository = GatedTripRepository()
        val recovery = FakeRecoveryPreferencesRepository("trip-A")
        val viewModel = startOlderAndNewerRead(repository, recovery)

        repository.activeGates[1].complete(Result.success(snapshot("trip-B")))
        runCurrent()
        assertEquals("trip-B", content(viewModel).activeTripId)

        repository.activeGates[0].complete(
            Result.failure(
                AppErrorException(AppError.NetworkUnavailable("Network unavailable"))
            )
        )
        runCurrent()

        val state = content(viewModel)
        assertEquals("trip-B", state.activeTripId)
        assertEquals("MATCHING", state.activeTripState)
        assertEquals(false, state.isCheckingActiveTrip)
        assertEquals("trip-A", recovery.tripIdFlow.value)
        assertEquals(0, recovery.clearCalls)
        assertEquals(0, repository.createRideCalls)
    }

    @Test
    fun `S1-C stale Trip A cannot reappear after newer no-active confirmation`() = runTest {
        val repository = GatedTripRepository()
        val recovery = FakeRecoveryPreferencesRepository("trip-A")
        val viewModel = startOlderAndNewerRead(repository, recovery)

        repository.activeGates[1].complete(Result.success(null))
        runCurrent()
        assertNull(content(viewModel).activeTripId)
        assertNull(recovery.tripIdFlow.value)

        repository.activeGates[0].complete(Result.success(snapshot("trip-A")))
        runCurrent()

        assertNull(content(viewModel).activeTripId)
        assertNull(recovery.tripIdFlow.value)
        assertEquals(1, recovery.clearCalls)
        assertEquals(0, repository.createRideCalls)
    }

    @Test
    fun `S1-D current authoritative no-active clears stale recovery pointer`() = runTest {
        val repository = GatedTripRepository()
        val recovery = FakeRecoveryPreferencesRepository("trip-stale")
        val viewModel = RiderHomeViewModel(repository, recovery)

        runCurrent()
        repository.activeGates[0].complete(Result.success(null))
        runCurrent()

        assertNull(content(viewModel).activeTripId)
        assertNull(recovery.tripIdFlow.value)
        assertEquals(1, recovery.clearCalls)
        assertEquals(0, repository.createRideCalls)
    }

    @Test
    fun `S1-E network timeout and UNKNOWN never clear the recovery pointer`() = runTest {
        val failures = listOf(
            AppError.NetworkUnavailable("Network connection unavailable"),
            AppError.Transient("Request timed out"),
            AppError.UnknownOutcome("Active Trip outcome is unknown")
        )

        failures.forEach { failure ->
            val repository = GatedTripRepository()
            val recovery = FakeRecoveryPreferencesRepository("trip-recovering")
            val viewModel = RiderHomeViewModel(repository, recovery)

            runCurrent()
            repository.activeGates[0].complete(
                Result.failure(AppErrorException(failure))
            )
            runCurrent()

            val state = content(viewModel)
            assertEquals("trip-recovering", state.activeTripId)
            assertTrue(state.isCheckingActiveTrip)
            assertEquals("trip-recovering", recovery.tripIdFlow.value)
            assertEquals(0, recovery.clearCalls)
            assertEquals(0, repository.createRideCalls)
        }
    }

    @Test
    fun `S1-F recovery and refresh never invoke CreateRide`() = runTest {
        val repository = GatedTripRepository()
        val recovery = FakeRecoveryPreferencesRepository("trip-recovering")
        val viewModel = RiderHomeViewModel(repository, recovery)

        runCurrent()
        repository.activeGates[0].complete(Result.success(snapshot("trip-canonical")))
        runCurrent()
        viewModel.onAction(RiderHomeUiAction.Refresh)
        runCurrent()
        repository.activeGates[1].complete(Result.success(null))
        runCurrent()

        assertEquals(0, repository.createRideCalls)
    }

    @Test
    fun `S1-G stale null cannot erase a recovery identity written during the read`() = runTest {
        val repository = GatedTripRepository()
        val recovery = FakeRecoveryPreferencesRepository("trip-A")
        val viewModel = RiderHomeViewModel(repository, recovery)

        runCurrent()
        assertEquals(1, repository.activeGates.size)

        // An unrelated newer operation changes identity while the read is in flight.
        recovery.setActiveTripId("trip-newer")
        repository.activeGates[0].complete(Result.success(null))
        runCurrent()

        assertEquals("trip-newer", recovery.tripIdFlow.value)
        assertEquals(0, recovery.clearCalls)
        assertEquals(0, repository.createRideCalls)
    }
}
