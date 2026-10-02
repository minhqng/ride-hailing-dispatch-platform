package dev.ridehailing.mobile.presentation.auth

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
class AuthViewModelTest {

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
    fun `initial state is content with empty identifier and disabled submit`() {
        val viewModel = AuthViewModel()
        val state = viewModel.uiState.value
        assertTrue(state is AuthUiState.Content)
        val content = state as AuthUiState.Content
        assertEquals("", content.accountIdentifier)
        assertFalse(content.isSubmitEnabled)
    }

    @Test
    fun `entering valid identifier enables submit button`() {
        val viewModel = AuthViewModel()
        viewModel.onAction(AuthUiAction.IdentifierChanged("rider-42"))

        val state = viewModel.uiState.value
        assertTrue(state is AuthUiState.Content)
        val content = state as AuthUiState.Content
        assertEquals("rider-42", content.accountIdentifier)
        assertTrue(content.isSubmitEnabled)
    }

    @Test
    fun `entering blank identifier keeps submit button disabled`() {
        val viewModel = AuthViewModel()
        viewModel.onAction(AuthUiAction.IdentifierChanged("   "))

        val state = viewModel.uiState.value
        assertTrue(state is AuthUiState.Content)
        val content = state as AuthUiState.Content
        assertFalse(content.isSubmitEnabled)
    }

    @Test
    fun `submitLogin transitions to error state reflecting pending team contract`() = runTest {
        val viewModel = AuthViewModel()
        viewModel.onAction(AuthUiAction.IdentifierChanged("test-user"))
        viewModel.onAction(AuthUiAction.SubmitLogin)

        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state is AuthUiState.Error)
        val error = state as AuthUiState.Error
        assertTrue(error.canRetry)
        assertTrue(error.message.contains("wire contract pending delivery"))
    }

    @Test
    fun `dismiss error restores content state`() = runTest {
        val viewModel = AuthViewModel()
        viewModel.onAction(AuthUiAction.IdentifierChanged("test-user"))
        viewModel.onAction(AuthUiAction.SubmitLogin)
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.onAction(AuthUiAction.DismissError)

        val state = viewModel.uiState.value
        assertTrue(state is AuthUiState.Content)
    }
}
