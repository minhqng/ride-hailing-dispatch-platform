package dev.ridehailing.mobile.presentation.rider.home

import dev.ridehailing.mobile.domain.auth.AuthRepository
import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.domain.auth.UserRole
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

/**
 * Rider Home refreshes the canonical active-trip/home state automatically while
 * STARTED. The automatic tick must keep settled content visible, not stack on a
 * pending read, and stop at the sign-out boundary.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderHomeAutoRefreshTest {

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

    private fun snapshot(tripId: String, state: String) = TripSnapshot(
        tripId = tripId,
        state = state,
        statusVersion = 1L,
        pickup = GeoPoint(10.772, 106.698),
        dropoff = GeoPoint(10.818, 106.652),
        fareAmountMinor = 150000L,
        fareCurrency = "VND",
        matchingRound = 0,
        createdAt = "2026-11-27T08:00:00Z",
        lastUpdatedAt = "2026-11-27T08:01:00Z"
    )

    private class GatedTripRepository : TripRepository {
        val gates = mutableListOf<CompletableDeferred<Result<TripSnapshot?>>>()
        var calls = 0

        override suspend fun getActiveTrip(): Result<TripSnapshot?> {
            calls++
            val gate = CompletableDeferred<Result<TripSnapshot?>>()
            gates.add(gate)
            return gate.await()
        }

        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> =
            Result.success(null)

        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> {
            throw UnsupportedOperationException("Home never creates a Ride")
        }
    }

    private class FakeRecovery : RecoveryPreferencesRepository {
        val tripIdFlow = MutableStateFlow<String?>(null)
        override val activeTripId: Flow<String?> = tripIdFlow
        override val lastRole: Flow<String?> = MutableStateFlow(null)
        override val safeUiPreference: Flow<String?> = MutableStateFlow(null)
        override suspend fun setActiveTripId(tripId: String?) { tripIdFlow.value = tripId }
        override suspend fun setLastRole(role: String?) {}
        override suspend fun setSafeUiPreference(preference: String?) {}
        override suspend fun clearActiveTripId() { tripIdFlow.value = null }
        override suspend fun clearActiveTripIdIfMatches(expectedTripId: String): Boolean {
            if (tripIdFlow.value != expectedTripId) return false
            tripIdFlow.value = null
            return true
        }
        override suspend fun clearAll() { tripIdFlow.value = null }
    }

    private class GatedAuth(private val gate: CompletableDeferred<Unit>) : AuthRepository {
        override suspend fun getSessionState(): SessionState =
            SessionState.Authenticated(UserRole.RIDER)
        override suspend fun login(accountIdentifier: String): Result<UserRole> =
            Result.success(UserRole.RIDER)
        override suspend fun logout() {
            gate.await()
        }
    }

    @Test
    fun `home polls every ten seconds`() {
        assertEquals(10.seconds, RiderHomeRefreshInterval)
    }

    @Test
    fun `automatic refresh keeps settled content and applies the newer snapshot`() = runTest {
        val repository = GatedTripRepository()
        val viewModel = RiderHomeViewModel(repository, FakeRecovery())
        runCurrent()
        repository.gates[0].complete(Result.success(snapshot("trip-1", "MATCHING")))
        runCurrent()

        viewModel.onAction(RiderHomeUiAction.AutoRefresh)
        runCurrent()

        assertEquals(2, repository.gates.size)
        val inFlight = viewModel.uiState.value
        assertTrue("automatic refresh must not show the full-page loader", inFlight is RiderHomeUiState.Content)
        assertEquals("trip-1", (inFlight as RiderHomeUiState.Content).activeTripId)

        repository.gates[1].complete(Result.success(snapshot("trip-1", "IN_PROGRESS")))
        runCurrent()

        val settled = viewModel.uiState.value as RiderHomeUiState.Content
        assertEquals("trip-1", settled.activeTripId)
        assertEquals("IN_PROGRESS", settled.activeTripState)
    }

    @Test
    fun `automatic refresh skips while the initial read is in flight`() = runTest {
        val repository = GatedTripRepository()
        val viewModel = RiderHomeViewModel(repository, FakeRecovery())
        runCurrent()

        viewModel.onAction(RiderHomeUiAction.AutoRefresh)
        runCurrent()

        assertEquals("a pending read must not be duplicated", 1, repository.gates.size)
    }

    @Test
    fun `automatic failure keeps the settled content and retry state honest`() = runTest {
        val repository = GatedTripRepository()
        val viewModel = RiderHomeViewModel(repository, FakeRecovery())
        runCurrent()
        repository.gates[0].complete(Result.success(snapshot("trip-1", "MATCHING")))
        runCurrent()

        viewModel.onAction(RiderHomeUiAction.AutoRefresh)
        runCurrent()
        repository.gates[1].complete(Result.failure(java.io.IOException("offline")))
        runCurrent()

        val state = viewModel.uiState.value
        assertTrue("automatic failure must not replace content with an error page", state is RiderHomeUiState.Content)
        assertEquals("trip-1", (state as RiderHomeUiState.Content).activeTripId)
    }

    @Test
    fun `automatic refresh stops at the sign-out boundary`() = runTest {
        val repository = GatedTripRepository()
        val auth = GatedAuth(CompletableDeferred())
        val viewModel = RiderHomeViewModel(repository, FakeRecovery(), auth)
        runCurrent()
        repository.gates[0].complete(Result.success(snapshot("trip-1", "MATCHING")))
        runCurrent()

        viewModel.onAction(RiderHomeUiAction.EndSession)
        runCurrent()
        viewModel.onAction(RiderHomeUiAction.AutoRefresh)
        runCurrent()

        assertEquals("automatic refresh must not repaint the old account", 1, repository.gates.size)
    }
}
