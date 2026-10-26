package dev.ridehailing.mobile.presentation.platform.notification

import dev.ridehailing.mobile.presentation.rider.activetrip.RiderActiveTripUiAction
import dev.ridehailing.mobile.presentation.rider.activetrip.RiderActiveTripUiState
import dev.ridehailing.mobile.presentation.rider.activetrip.RiderActiveTripViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * T10 / D-W08-07: no notification is required for canonical convergence.
 * This reuses the existing Rider active-trip ViewModel and repository GET path;
 * no notification coordinator, polling coordinator or duplicate cache exists.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NotificationAbsenceRecoveryTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `T10 rider canonical refresh converges with no notification signal`() = runTest {
        val repo = RecordingTripRepository().apply {
            byIdHandler = { id -> Result.success(tripSnapshot(id)) }
        }

        val viewModel = RiderActiveTripViewModel(
            tripId = "trip-1",
            tripRepository = repo,
            recoveryPreferencesRepository = null
        )
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(viewModel.uiState.value is RiderActiveTripUiState.Matching)
        assertEquals(listOf("trip-1"), repo.byIdCalls)
        assertEquals(0, repo.activeCalls)

        // Simulates a missed notification: the screen's existing manual/poll
        // refresh still converges on the canonical Trip without any signal.
        viewModel.onAction(RiderActiveTripUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(listOf("trip-1", "trip-1"), repo.byIdCalls)
        assertTrue(viewModel.uiState.value is RiderActiveTripUiState.Matching)
        assertEquals(0, repo.commandCalls)
    }
}
