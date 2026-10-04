package dev.ridehailing.mobile.presentation.driver

import dev.ridehailing.mobile.presentation.driver.home.DriverHomeUiAction
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeUiState
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeViewModel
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
    fun `initial load truthfully indicates dispatch service is unavailable`() = runTest {
        val viewModel = DriverHomeViewModel()

        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state is DriverHomeUiState.Content)
        val content = state as DriverHomeUiState.Content

        // Crucial invariant: never fabricate OFFLINE authority when backend dispatch service is unavailable
        assertFalse("Dispatch must not be available while wire contract is missing", content.isDispatchAvailable)
        assertEquals("Dispatch Service Unavailable", content.dispatchStatus)
        assertTrue(content.statusNotice?.contains("disconnected from backend") == true)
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
        assertFalse(content.isDispatchAvailable)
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
