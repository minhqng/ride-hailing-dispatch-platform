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
import java.io.IOException
import kotlinx.coroutines.CancellationException

/**
 * D-W09-S4 Rider Home recovery convergence after mid-read marker replacement.
 *
 * Scenario under test: a recovery read observes marker v1, a canonical GET is
 * in flight, a newer operation replaces the marker with v2, and the older GET
 * then returns "no active Trip". The older result must not converge the UI to
 * an obsolete empty state: the newer identity gets a bounded reconciliation
 * opportunity, and the atomic marker identity (CAS) is never violated.
 *
 * Every test releases deferred repository results in an explicit order, so the
 * race schedule is deterministic and has no sleeps. No test may ever observe a
 * CreateRide call or a cleared newer marker.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderHomeRecoveryConvergenceTest {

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
        createdAt = "2026-10-25T10:00:00Z",
        lastUpdatedAt = "2026-10-25T10:01:00Z"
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

    private fun content(viewModel: RiderHomeViewModel): RiderHomeUiState.Content {
        val state = viewModel.uiState.value
        assertTrue("Expected Content but was $state", state is RiderHomeUiState.Content)
        return state as RiderHomeUiState.Content
    }

    @Test
    fun `initially absent pointer replaced during empty GET reconciles newer ride`() = runTest {
        val repository = GatedTripRepository()
        val recovery = FakeRecoveryPreferencesRepository(null)
        val viewModel = RiderHomeViewModel(repository, recovery)
        runCurrent()
        recovery.setActiveTripId("new-trip")
        repository.activeGates.single().complete(Result.success(null))
        runCurrent()
        assertEquals(2, repository.activeGates.size)
        assertTrue(viewModel.uiState.value is RiderHomeUiState.Loading)
        repository.activeGates[1].complete(Result.success(snapshot("new-trip")))
        runCurrent()
        assertEquals("new-trip", content(viewModel).activeTripId)
        assertEquals("new-trip", recovery.tripIdFlow.value)
        assertEquals(0, recovery.clearCalls)
        assertEquals(0, repository.createRideCalls)
    }

    @Test
    fun `initially absent pointer churn remains bounded and honest`() = runTest {
        val repository = GatedTripRepository()
        val recovery = FakeRecoveryPreferencesRepository(null)
        val viewModel = RiderHomeViewModel(repository, recovery)
        runCurrent()
        repeat(3) { index ->
            recovery.setActiveTripId("new-trip-$index")
            repository.activeGates[index].complete(Result.success(null))
            runCurrent()
        }
        assertEquals(3, repository.activeGates.size)
        assertEquals("new-trip-2", content(viewModel).activeTripId)
        assertTrue(content(viewModel).isCheckingActiveTrip)
        assertEquals(0, recovery.clearCalls)
    }

    @Test
    fun `marker clear IO failure produces error and preserves pointer`() = runTest {
        val repository = GatedTripRepository()
        val recovery = FakeRecoveryPreferencesRepository("old-trip")
        recovery.clearFailure = IOException("disk unavailable")
        val viewModel = RiderHomeViewModel(repository, recovery)
        runCurrent()
        repository.activeGates.single().complete(Result.success(null))
        runCurrent()
        assertTrue(viewModel.uiState.value is RiderHomeUiState.Error)
        assertEquals("old-trip", recovery.tripIdFlow.value)
        assertEquals(0, recovery.clearCalls)
    }

    @Test
    fun `marker clear cancellation does not complete an empty home state`() = runTest {
        val repository = GatedTripRepository()
        val recovery = FakeRecoveryPreferencesRepository("old-trip")
        recovery.clearFailure = CancellationException("screen closed")
        val viewModel = RiderHomeViewModel(repository, recovery)
        runCurrent()
        repository.activeGates.single().complete(Result.success(null))
        runCurrent()
        assertTrue(viewModel.uiState.value is RiderHomeUiState.Loading)
        assertEquals("old-trip", recovery.tripIdFlow.value)
        assertEquals(0, recovery.clearCalls)
    }

    @Test
    fun `S4-A stale null after marker replacement reconciles to the newer identity`() = runTest {
        val repository = GatedTripRepository()
        val recovery = FakeRecoveryPreferencesRepository("trip-v1")
        val viewModel = RiderHomeViewModel(repository, recovery)

        runCurrent()
        assertEquals(1, repository.activeGates.size)

        // A newer booking persists marker v2 while the v1 read is still pending.
        recovery.setActiveTripId("trip-v2")
        repository.activeGates[0].complete(Result.success(null))
        runCurrent()

        // The identity-stale empty result must NOT converge the UI: exactly one
        // bounded reconciliation read is issued from the newer marker.
        assertEquals(2, repository.activeGates.size)
        assertTrue(
            "UI must not permanently converge to an obsolete empty state while reconciling",
            viewModel.uiState.value is RiderHomeUiState.Loading ||
                (viewModel.uiState.value as? RiderHomeUiState.Content)?.activeTripId != null
        )

        repository.activeGates[1].complete(Result.success(snapshot("trip-v2")))
        runCurrent()

        val state = content(viewModel)
        assertEquals("trip-v2", state.activeTripId)
        assertEquals("MATCHING", state.activeTripState)
        assertEquals("trip-v2", recovery.tripIdFlow.value)
        assertEquals(0, recovery.clearCalls)
        assertEquals(0, repository.createRideCalls)
    }

    @Test
    fun `S4-B reconciliation is bounded under an adversarial marker writer`() = runTest {
        val repository = GatedTripRepository()
        val recovery = FakeRecoveryPreferencesRepository("trip-v1")
        val viewModel = RiderHomeViewModel(repository, recovery)

        runCurrent()
        assertEquals(1, repository.activeGates.size)

        // Adversarial writer: replace the marker after every stale empty read.
        recovery.setActiveTripId("trip-v2")
        repository.activeGates[0].complete(Result.success(null))
        runCurrent()
        assertEquals(2, repository.activeGates.size)

        recovery.setActiveTripId("trip-v3")
        repository.activeGates[1].complete(Result.success(null))
        runCurrent()
        assertEquals(3, repository.activeGates.size)

        recovery.setActiveTripId("trip-v4")
        repository.activeGates[2].complete(Result.success(null))
        runCurrent()

        // Automatic reconciliation budget is exhausted: no fourth GET is issued
        // and the UI holds an honest checking state for the current identity.
        assertEquals(3, repository.activeGates.size)
        val state = content(viewModel)
        assertEquals("trip-v4", state.activeTripId)
        assertTrue(state.isCheckingActiveTrip)
        assertEquals("trip-v4", recovery.tripIdFlow.value)
        assertEquals(0, recovery.clearCalls)
        assertEquals(0, repository.createRideCalls)
    }

    @Test
    fun `S4-C manual refresh resets the reconciliation budget`() = runTest {
        val repository = GatedTripRepository()
        val recovery = FakeRecoveryPreferencesRepository("trip-v1")
        val viewModel = RiderHomeViewModel(repository, recovery)

        runCurrent()
        recovery.setActiveTripId("trip-v2")
        repository.activeGates[0].complete(Result.success(null))
        runCurrent()
        assertEquals(2, repository.activeGates.size)

        recovery.setActiveTripId("trip-v3")
        repository.activeGates[1].complete(Result.success(null))
        runCurrent()
        assertEquals(3, repository.activeGates.size)

        recovery.setActiveTripId("trip-v4")
        repository.activeGates[2].complete(Result.success(null))
        runCurrent()
        assertEquals(3, repository.activeGates.size)

        // A user-initiated refresh always earns a fresh reconciliation budget.
        viewModel.onAction(RiderHomeUiAction.Refresh)
        runCurrent()
        assertEquals(4, repository.activeGates.size)

        repository.activeGates[3].complete(Result.success(snapshot("trip-fresh")))
        runCurrent()

        assertEquals("trip-fresh", content(viewModel).activeTripId)
        assertEquals("trip-v4", recovery.tripIdFlow.value)
        assertEquals(0, recovery.clearCalls)
        assertEquals(0, repository.createRideCalls)
    }

    @Test
    fun `S4-D unchanged marker with canonical no-active still converges and clears`() = runTest {
        val repository = GatedTripRepository()
        val recovery = FakeRecoveryPreferencesRepository("trip-stable")
        val viewModel = RiderHomeViewModel(repository, recovery)

        runCurrent()
        repository.activeGates[0].complete(Result.success(null))
        runCurrent()

        assertNull(content(viewModel).activeTripId)
        assertNull(recovery.tripIdFlow.value)
        assertEquals(1, recovery.clearCalls)
        assertEquals(1, repository.activeGates.size)
        assertEquals(0, repository.createRideCalls)
    }

    @Test
    fun `S4-E reconciliation superseded by refresh is discarded by generation fencing`() = runTest {
        val repository = GatedTripRepository()
        val recovery = FakeRecoveryPreferencesRepository("trip-v1")
        val viewModel = RiderHomeViewModel(repository, recovery)

        runCurrent()
        assertEquals(1, repository.activeGates.size)

        recovery.setActiveTripId("trip-v2")
        repository.activeGates[0].complete(Result.success(null))
        runCurrent()
        assertEquals(2, repository.activeGates.size)

        // The user refreshes while the automatic reconciliation GET is pending.
        viewModel.onAction(RiderHomeUiAction.Refresh)
        runCurrent()
        assertEquals(3, repository.activeGates.size)

        // The reconciliation read (gate 1) completes after the refresh started:
        // its result must never reach the UI. The refresh load may legitimately
        // hold Loading while its own GET (gate 2) is still pending.
        repository.activeGates[1].complete(Result.success(snapshot("trip-stale")))
        runCurrent()
        val midState = viewModel.uiState.value
        assertTrue(
            "Superseded reconciliation result must not render",
            midState is RiderHomeUiState.Loading ||
                (midState as? RiderHomeUiState.Content)?.activeTripId != "trip-stale"
        )

        repository.activeGates[2].complete(Result.success(snapshot("trip-fresh")))
        runCurrent()

        assertEquals("trip-fresh", content(viewModel).activeTripId)
        assertEquals("trip-v2", recovery.tripIdFlow.value)
        assertEquals(0, recovery.clearCalls)
        assertEquals(0, repository.createRideCalls)
    }

    @Test
    fun `S4-F reconciliation GET failure stays honest and unconfirmed`() = runTest {
        val repository = GatedTripRepository()
        val recovery = FakeRecoveryPreferencesRepository("trip-v1")
        val viewModel = RiderHomeViewModel(repository, recovery)

        runCurrent()
        recovery.setActiveTripId("trip-v2")
        repository.activeGates[0].complete(Result.success(null))
        runCurrent()
        assertEquals(2, repository.activeGates.size)

        repository.activeGates[1].complete(
            Result.failure(
                AppErrorException(AppError.NetworkUnavailable("Network unavailable"))
            )
        )
        runCurrent()

        val state = content(viewModel)
        assertEquals("trip-v2", state.activeTripId)
        assertTrue(state.isCheckingActiveTrip)
        assertEquals("trip-v2", recovery.tripIdFlow.value)
        assertEquals(2, repository.activeGates.size)
        assertEquals(0, recovery.clearCalls)
        assertEquals(0, repository.createRideCalls)
    }
}
