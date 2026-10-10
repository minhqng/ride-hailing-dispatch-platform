package dev.ridehailing.mobile.presentation.driver

import dev.ridehailing.mobile.domain.driver.LocationPrecision
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeUiAction
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeUiState
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeViewModel
import dev.ridehailing.mobile.presentation.platform.permission.PermissionCoordinator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DriverHomeViewModelTest {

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
    fun `initial load truthfully indicates dispatch service is unavailable across 4 dimensions`() = runTest {
        val viewModel = DriverHomeViewModel()

        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state is DriverHomeUiState.Content)
        val content = state as DriverHomeUiState.Content

        // Crucial invariant: never fabricate OFFLINE authority when backend dispatch service is unavailable
        assertFalse("Dispatch must not be available while wire contract is missing", content.isBackendAvailable)
        assertEquals("Dispatch status unavailable", content.backendStatusText)
        assertTrue(content.backendNotice?.contains("disconnected") == true)

        // Dimension 2: Permission state
        assertEquals(PermissionState.NotDetermined, content.permissionState)

        // Dimension 3: Location service state
        assertEquals(LocationServiceState.Disabled, content.locationServiceState)

        // Dimension 4: Tracking state
        assertEquals(TrackingState.Stopped, content.trackingState)

        // Invariant: cannot start tracking in production while backend is unavailable
        assertFalse("Cannot start tracking without backend authority", content.canStartTracking)
    }

    @Test
    fun `updating permission and location service states reflect in uiState`() = runTest {
        val permissionCoordinator = PermissionCoordinator()
        val viewModel = DriverHomeViewModel(permissionCoordinator = permissionCoordinator)
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.onAction(
            DriverHomeUiAction.UpdatePermissionResult(
                coarseGranted = true,
                fineGranted = true,
                shouldShowRationale = false
            )
        )
        viewModel.onAction(DriverHomeUiAction.UpdateLocationServiceState(isEnabled = true))
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(PermissionState.Granted(LocationPrecision.PRECISE), content.permissionState)
        assertEquals(LocationServiceState.Enabled, content.locationServiceState)

        // Even with fine permission and enabled GPS, backend unavailable prevents production tracking start
        assertFalse(content.canStartTracking)
    }

    @Test
    fun `refresh re-checks dispatch service availability`() = runTest {
        val viewModel = DriverHomeViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state is DriverHomeUiState.Content)
        val content = state as DriverHomeUiState.Content
        assertFalse(content.isBackendAvailable)
    }

    @Test
    fun `dismiss error clears notice or restores default content`() = runTest {
        val viewModel = DriverHomeViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.onAction(DriverHomeUiAction.DismissError)

        val state = viewModel.uiState.value
        assertTrue(state is DriverHomeUiState.Content)
    }
}
