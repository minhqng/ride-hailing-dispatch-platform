package dev.ridehailing.mobile.presentation.rider

import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.presentation.rider.home.RiderHomeUiAction
import dev.ridehailing.mobile.presentation.rider.home.RiderHomeUiState
import dev.ridehailing.mobile.presentation.rider.home.RiderHomeViewModel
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

@OptIn(ExperimentalCoroutinesApi::class)
class RiderHomeViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeTripRepository(
        var activeTripResult: Result<TripSnapshot?> = Result.success(null)
    ) : TripRepository {
        var getActiveTripCalls = 0
        override suspend fun getActiveTrip(): Result<TripSnapshot?> {
            getActiveTripCalls++
            return activeTripResult
        }

        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> = Result.success(null)

        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> {
            // RiderHome never issues CreateRide; the A-W04 member is required only
            // because TripRepository gained the Rider booking command.
            throw UnsupportedOperationException("RiderHome never issues CreateRide")
        }
    }

    private class FakeRecoveryPreferencesRepository(
        initialTripId: String? = null
    ) : RecoveryPreferencesRepository {
        val tripIdFlow = MutableStateFlow(initialTripId)
        var cleared = false

        override val activeTripId: Flow<String?> = tripIdFlow
        override val lastRole: Flow<String?> = MutableStateFlow(null)
        override val safeUiPreference: Flow<String?> = MutableStateFlow(null)

        override suspend fun setActiveTripId(tripId: String?) {
            tripIdFlow.value = tripId
        }

        override suspend fun setLastRole(role: String?) {}
        override suspend fun setSafeUiPreference(preference: String?) {}

        override suspend fun clearActiveTripId() {
            cleared = true
            tripIdFlow.value = null
        }

        override suspend fun clearAll() {
            cleared = true
            tripIdFlow.value = null
        }
    }

    @Test
    fun `initial load with no active trip produces empty content state`() = runTest {
        val fakeRepo = FakeTripRepository(Result.success(null))
        val fakeRecovery = FakeRecoveryPreferencesRepository()
        val viewModel = RiderHomeViewModel(fakeRepo, fakeRecovery)

        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state is RiderHomeUiState.Content)
        val content = state as RiderHomeUiState.Content
        assertNull(content.activeTripId)
        assertNull(content.activeTripState)
        assertFalse(content.isCheckingActiveTrip)
    }

    @Test
    fun `initial load with active trip populates trip id and state`() = runTest {
        val snapshot = TripSnapshot(
            tripId = "trip-active-123",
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
        val fakeRepo = FakeTripRepository(Result.success(snapshot))
        val fakeRecovery = FakeRecoveryPreferencesRepository()
        val viewModel = RiderHomeViewModel(fakeRepo, fakeRecovery)

        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state is RiderHomeUiState.Content)
        val content = state as RiderHomeUiState.Content
        assertEquals("trip-active-123", content.activeTripId)
        assertEquals("MATCHING", content.activeTripState)
        assertFalse(content.isCheckingActiveTrip)
    }

    @Test
    fun `initial load network failure retains recovery trip id with checking flag`() = runTest {
        val fakeRepo = FakeTripRepository(Result.failure(Exception("Network connection unavailable")))
        val fakeRecovery = FakeRecoveryPreferencesRepository(initialTripId = "trip-recovered-456")
        val viewModel = RiderHomeViewModel(fakeRepo, fakeRecovery)

        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state is RiderHomeUiState.Content)
        val content = state as RiderHomeUiState.Content
        assertEquals("trip-recovered-456", content.activeTripId)
        assertTrue(content.isCheckingActiveTrip)
    }

    @Test
    fun `refresh action reloads active trip`() = runTest {
        val fakeRepo = FakeTripRepository(Result.success(null))
        val fakeRecovery = FakeRecoveryPreferencesRepository()
        val viewModel = RiderHomeViewModel(fakeRepo, fakeRecovery)

        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, fakeRepo.getActiveTripCalls)

        viewModel.onAction(RiderHomeUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(2, fakeRepo.getActiveTripCalls)
    }
}
