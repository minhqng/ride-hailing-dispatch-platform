package dev.ridehailing.mobile.presentation.rider

import dev.ridehailing.mobile.domain.auth.AuthRepository
import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.domain.auth.UserRole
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * N18: Rider Home must expose a logout/account-switch entry that delegates to
 * the single auth owner. The screen never clears credentials or invents a
 * session; navigation happens only after the owner confirms sign-out.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderHomeLogoutTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeTripRepository : TripRepository {
        var activeTripCalls = 0
        override suspend fun getActiveTrip(): Result<TripSnapshot?> {
            activeTripCalls++
            return Result.success(null)
        }
        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> = Result.success(null)
        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> = throw UnsupportedOperationException("RiderHome never issues CreateRide")
    }

    private class FakeRecoveryPreferencesRepository : RecoveryPreferencesRepository {
        val tripIdFlow = MutableStateFlow<String?>("trip-old-account")
        override val activeTripId: Flow<String?> = tripIdFlow
        override val lastRole: Flow<String?> = MutableStateFlow("RIDER")
        override val safeUiPreference: Flow<String?> = MutableStateFlow("HOME")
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

    private class FakeAuthRepository(
        private val events: MutableList<String>,
        var gate: CompletableDeferred<Unit>? = null,
        var failure: Throwable? = null
    ) : AuthRepository {
        override suspend fun getSessionState(): SessionState = SessionState.Authenticated(UserRole.RIDER)
        override suspend fun login(accountIdentifier: String): Result<UserRole> = Result.success(UserRole.RIDER)
        override suspend fun logout() {
            events.add("logout")
            gate?.await()
            failure?.let { throw it }
        }
    }

    private fun content(viewModel: RiderHomeViewModel): RiderHomeUiState.Content =
        viewModel.uiState.value as RiderHomeUiState.Content

    @Test
    fun `sign out delegates to auth owner and signals navigation only after completion`() = runTest {
        val events = mutableListOf<String>()
        val auth = FakeAuthRepository(events).apply { gate = CompletableDeferred() }
        val trips = FakeTripRepository()
        val viewModel = RiderHomeViewModel(trips, FakeRecoveryPreferencesRepository(), auth)
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.onAction(RiderHomeUiAction.EndSession)
        testDispatcher.scheduler.runCurrent()

        assertEquals(listOf("logout"), events)
        assertFalse(
            "Navigation may not fire while the auth owner is still signing out",
            viewModel.sessionEnded.value
        )
        assertTrue("Sign-out progress must be visible", content(viewModel).isSigningOut)
        assertEquals("Sign-out must not issue a Trip command", 1, trips.activeTripCalls)

        auth.gate!!.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue("Confirmed sign-out signals Auth navigation", viewModel.sessionEnded.value)
    }

    @Test
    fun `repeated sign out taps while in flight invoke the auth owner once`() = runTest {
        val events = mutableListOf<String>()
        val auth = FakeAuthRepository(events).apply { gate = CompletableDeferred() }
        val viewModel = RiderHomeViewModel(FakeTripRepository(), FakeRecoveryPreferencesRepository(), auth)
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.onAction(RiderHomeUiAction.EndSession)
        viewModel.onAction(RiderHomeUiAction.EndSession)
        testDispatcher.scheduler.runCurrent()
        viewModel.onAction(RiderHomeUiAction.EndSession)
        testDispatcher.scheduler.runCurrent()

        assertEquals(listOf("logout"), events)
        auth.gate!!.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(viewModel.sessionEnded.value)
    }

    @Test
    fun `failed sign out stays visible and retry succeeds`() = runTest {
        val events = mutableListOf<String>()
        val auth = FakeAuthRepository(events).apply { failure = java.io.IOException("storage unavailable") }
        val viewModel = RiderHomeViewModel(FakeTripRepository(), FakeRecoveryPreferencesRepository(), auth)
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.onAction(RiderHomeUiAction.EndSession)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(listOf("logout"), events)
        assertFalse("A failed sign-out must never look successful", viewModel.sessionEnded.value)
        assertEquals("Sign-out could not finish. Retry Sign Out.", content(viewModel).statusMessage)

        auth.failure = null
        viewModel.onAction(RiderHomeUiAction.EndSession)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(listOf("logout", "logout"), events)
        assertTrue("Retry must converge through the same auth owner", viewModel.sessionEnded.value)
    }

    @Test
    fun `refresh during sign out cannot repaint the old account`() = runTest {
        val auth = FakeAuthRepository(mutableListOf()).apply { gate = CompletableDeferred() }
        val trips = FakeTripRepository()
        val viewModel = RiderHomeViewModel(trips, FakeRecoveryPreferencesRepository(), auth)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, trips.activeTripCalls)

        viewModel.onAction(RiderHomeUiAction.EndSession)
        testDispatcher.scheduler.runCurrent()
        viewModel.onAction(RiderHomeUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("Sign-out fences further account reads", 1, trips.activeTripCalls)
        auth.gate!!.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(viewModel.sessionEnded.value)
    }

    @Test
    fun `sign out without a bound auth owner is a complete no-op`() = runTest {
        val viewModel = RiderHomeViewModel(FakeTripRepository(), FakeRecoveryPreferencesRepository())
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.onAction(RiderHomeUiAction.EndSession)
        testDispatcher.scheduler.advanceUntilIdle()

        assertFalse(viewModel.sessionEnded.value)
        assertNull(content(viewModel).statusMessage)
    }
}
