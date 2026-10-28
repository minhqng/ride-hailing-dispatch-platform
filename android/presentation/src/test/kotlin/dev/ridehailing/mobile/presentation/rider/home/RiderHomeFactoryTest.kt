package dev.ridehailing.mobile.presentation.rider.home

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.domain.auth.AuthRepository
import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.domain.auth.UserRole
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
 * F-04 production factory reachability. Proves the real Factory (as wired in
 * MainActivity → RideHailingNavHost → RiderGraph → RiderHome) delivers
 * canonical dependencies, not null defaults.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderHomeFactoryTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun snapshot(tripId: String = "trip-canonical-1") = TripSnapshot(
        tripId = tripId,
        state = "MATCHING",
        statusVersion = 1L,
        pickup = GeoPoint(10.772, 106.698),
        dropoff = GeoPoint(10.818, 106.652),
        fareAmountMinor = 150000L,
        fareCurrency = "VND",
        matchingRound = 0,
        createdAt = "2026-10-03T10:00:00Z",
        lastUpdatedAt = "2026-10-03T10:01:00Z"
    )

    private class FakeTrip(var active: Result<TripSnapshot?>) : TripRepository {
        override suspend fun getActiveTrip(): Result<TripSnapshot?> = active
        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> = Result.success(null)
        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> = throw UnsupportedOperationException()
    }

    private class FakeRecovery(initial: String? = null) : RecoveryPreferencesRepository {
        val flow = MutableStateFlow(initial)
        var cleared = false
        override val activeTripId: Flow<String?> = flow
        override val lastRole: Flow<String?> = MutableStateFlow(null)
        override val safeUiPreference: Flow<String?> = MutableStateFlow(null)
        override suspend fun setActiveTripId(tripId: String?) { flow.value = tripId }
        override suspend fun setLastRole(role: String?) {}
        override suspend fun setSafeUiPreference(preference: String?) {}
        override suspend fun clearActiveTripId() {
            cleared = true
            flow.value = null
        }
        override suspend fun clearAll() {
            cleared = true
            flow.value = null
        }
    }

    private class FakeAuth(private val events: MutableList<String>) : AuthRepository {
        override suspend fun getSessionState(): SessionState = SessionState.Authenticated(UserRole.RIDER)
        override suspend fun login(accountIdentifier: String): Result<UserRole> = Result.success(UserRole.RIDER)
        override suspend fun logout() { events.add("logout") }
    }

    @Test
    fun `factory delivers canonical active trip for RiderTrip navigation`() = runTest {
        val repo = FakeTrip(Result.success(snapshot("trip-canonical-1")))
        val recovery = FakeRecovery()
        val factory = RiderHomeViewModel.Factory(repo, recovery)
        val vm = factory.create(RiderHomeViewModel::class.java)
        testDispatcher.scheduler.advanceUntilIdle()
        val state = vm.uiState.value
        assertTrue(state is RiderHomeUiState.Content)
        val content = state as RiderHomeUiState.Content
        // Production Home refetch → RiderTrip navigation with canonical TripId.
        assertEquals("trip-canonical-1", content.activeTripId)
    }

    @Test
    fun `factory with no active trip never fabricates RiderTrip`() = runTest {
        val repo = FakeTrip(Result.success(null))
        val recovery = FakeRecovery()
        val factory = RiderHomeViewModel.Factory(repo, recovery)
        val vm = factory.create(RiderHomeViewModel::class.java)
        testDispatcher.scheduler.advanceUntilIdle()
        val content = vm.uiState.value as RiderHomeUiState.Content
        assertNull(content.activeTripId)
    }

    @Test
    fun `factory transport failure surfaces honest retry not fabricated trip`() = runTest {
        val repo = FakeTrip(Result.failure(Exception("Network connection unavailable")))
        val recovery = FakeRecovery()
        val factory = RiderHomeViewModel.Factory(repo, recovery)
        val vm = factory.create(RiderHomeViewModel::class.java)
        testDispatcher.scheduler.advanceUntilIdle()
        val content = vm.uiState.value as RiderHomeUiState.Content
        // No fabricated TripId; honest message for retry.
        assertNull(content.activeTripId)
        assertTrue(content.statusMessage?.isNotBlank() == true)
    }

    @Test
    fun `factory process recovery marker reads back canonical trip`() = runTest {
        val repo = FakeTrip(Result.success(snapshot("trip-recovered-9")))
        val recovery = FakeRecovery(initial = "trip-recovered-9")
        val factory = RiderHomeViewModel.Factory(repo, recovery)
        val vm = factory.create(RiderHomeViewModel::class.java)
        testDispatcher.scheduler.advanceUntilIdle()
        val content = vm.uiState.value as RiderHomeUiState.Content
        assertEquals("trip-recovered-9", content.activeTripId)
    }

    @Test
    fun `factory delivers the auth owner required for sign out navigation`() = runTest {
        val events = mutableListOf<String>()
        val factory = RiderHomeViewModel.Factory(
            FakeTrip(Result.success(null)),
            FakeRecovery(),
            FakeAuth(events)
        )
        val vm = factory.create(RiderHomeViewModel::class.java)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.onAction(RiderHomeUiAction.EndSession)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(listOf("logout"), events)
        assertTrue("Factory-wired sign-out must signal Auth navigation", vm.sessionEnded.value)
    }
}
