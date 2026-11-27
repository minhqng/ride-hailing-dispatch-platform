package dev.ridehailing.mobile.presentation.auth

import dev.ridehailing.mobile.domain.auth.AuthException
import dev.ridehailing.mobile.domain.auth.AuthRepository
import dev.ridehailing.mobile.domain.auth.AuthSession
import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.domain.auth.UserRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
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
        assertEquals(AuthMode.LOGIN, content.mode)
        assertFalse(content.isSubmitEnabled)
    }

    @Test
    fun `login requires both identifier and password`() {
        val viewModel = AuthViewModel()
        viewModel.onAction(AuthUiAction.IdentifierChanged("rider-42"))
        assertFalse((viewModel.uiState.value as AuthUiState.Content).isSubmitEnabled)

        viewModel.onAction(AuthUiAction.PasswordChanged("correct-horse"))
        assertTrue((viewModel.uiState.value as AuthUiState.Content).isSubmitEnabled)
    }

    @Test
    fun `submitLogin emits the server role on success`() = runTest {
        val repository = FakeAuthRepository(
            loginResult = Result.success(
                AuthSession("rider-42", UserRole.RIDER, driverApproved = true)
            )
        )
        val viewModel = AuthViewModel(authRepository = repository)
        viewModel.onAction(AuthUiAction.IdentifierChanged("rider-42"))
        viewModel.onAction(AuthUiAction.PasswordChanged("correct-horse"))
        viewModel.onAction(AuthUiAction.SubmitLogin)
        advanceUntilIdle()

        assertEquals(UserRole.RIDER, viewModel.authenticatedRole.value)
        assertEquals("rider-42", repository.lastIdentifier)
        assertEquals("correct-horse", repository.lastPassword)
    }

    @Test
    fun `pending driver never emits an authenticated role`() = runTest {
        val repository = FakeAuthRepository(
            loginResult = Result.success(
                AuthSession("driver-1", UserRole.DRIVER, driverApproved = false, displayName = "Anh")
            )
        )
        val viewModel = AuthViewModel(authRepository = repository)
        viewModel.onAction(AuthUiAction.IdentifierChanged("driver-1"))
        viewModel.onAction(AuthUiAction.PasswordChanged("correct-horse"))
        viewModel.onAction(AuthUiAction.SubmitLogin)
        advanceUntilIdle()

        assertNull(viewModel.authenticatedRole.value)
        val state = viewModel.uiState.value
        assertTrue(state is AuthUiState.DriverPendingApproval)
        assertEquals("Anh", (state as AuthUiState.DriverPendingApproval).displayName)
    }

    @Test
    fun `registration sends role and optional display name`() = runTest {
        val repository = FakeAuthRepository(
            registerResult = Result.success(AuthSession("new@example.test", UserRole.DRIVER, false))
        )
        val viewModel = AuthViewModel(
            authRepository = repository,
            startInRegisterMode = true
        )
        viewModel.onAction(AuthUiAction.IdentifierChanged("new@example.test"))
        viewModel.onAction(AuthUiAction.PasswordChanged("correct-horse"))
        viewModel.onAction(AuthUiAction.DisplayNameChanged("  Ngọc Anh  "))
        viewModel.onAction(AuthUiAction.RoleChanged(UserRole.DRIVER))
        viewModel.onAction(AuthUiAction.SubmitRegister)
        advanceUntilIdle()

        assertEquals("new@example.test", repository.lastIdentifier)
        assertEquals(UserRole.DRIVER, repository.lastRole)
        assertEquals("  Ngọc Anh  ", repository.lastDisplayName)
        assertTrue(viewModel.uiState.value is AuthUiState.DriverPendingApproval)
    }

    @Test
    fun `invalid credentials surface the localized generic message`() = runTest {
        val repository = FakeAuthRepository(
            loginResult = Result.failure(
                AuthException("INVALID_CREDENTIALS", "raw backend message")
            )
        )
        val viewModel = AuthViewModel(authRepository = repository)
        viewModel.onAction(AuthUiAction.IdentifierChanged("rider-42"))
        viewModel.onAction(AuthUiAction.PasswordChanged("wrong"))
        viewModel.onAction(AuthUiAction.SubmitLogin)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state is AuthUiState.Error)
        assertEquals("Tài khoản hoặc mật khẩu không đúng.", (state as AuthUiState.Error).message)
    }

    @Test
    fun `pending session is restored on cold start`() = runTest {
        val repository = FakeAuthRepository(pending = true)
        val viewModel = AuthViewModel(authRepository = repository)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value is AuthUiState.DriverPendingApproval)
    }

    @Test
    fun `check approval promotes an approved driver`() = runTest {
        val repository = FakeAuthRepository(pending = true)
        val viewModel = AuthViewModel(authRepository = repository)
        advanceUntilIdle()

        repository.pending = false
        repository.sessionState = SessionState.Authenticated(UserRole.DRIVER)
        viewModel.onAction(AuthUiAction.CheckApproval)
        advanceUntilIdle()

        assertEquals(UserRole.DRIVER, viewModel.authenticatedRole.value)
    }

    @Test
    fun `logout clears the role and returns to the login form`() = runTest {
        val repository = FakeAuthRepository(
            loginResult = Result.success(AuthSession("rider-42", UserRole.RIDER))
        )
        val viewModel = AuthViewModel(authRepository = repository)
        viewModel.onAction(AuthUiAction.IdentifierChanged("rider-42"))
        viewModel.onAction(AuthUiAction.PasswordChanged("correct-horse"))
        viewModel.onAction(AuthUiAction.SubmitLogin)
        advanceUntilIdle()
        assertTrue(repository.logoutCalled == false)

        viewModel.onAction(AuthUiAction.Logout)
        advanceUntilIdle()

        assertTrue(repository.logoutCalled)
        assertNull(viewModel.authenticatedRole.value)
        assertTrue(viewModel.uiState.value is AuthUiState.Content)
    }

    private class FakeAuthRepository(
        var loginResult: Result<AuthSession> = Result.success(
            AuthSession("rider", UserRole.RIDER)
        ),
        var registerResult: Result<AuthSession> = Result.success(
            AuthSession("rider", UserRole.RIDER)
        ),
        var sessionState: SessionState = SessionState.Unauthenticated,
        var pending: Boolean = false
    ) : AuthRepository {
        var lastIdentifier: String? = null
        var lastPassword: String? = null
        var lastRole: UserRole? = null
        var lastDisplayName: String? = null
        var logoutCalled = false

        override suspend fun getSessionState(): SessionState = sessionState

        override suspend fun isDriverApprovalPending(): Boolean = pending

        override suspend fun login(accountIdentifier: String): Result<UserRole> =
            Result.failure(AuthException("PASSWORD_REQUIRED", "password required"))

        override suspend fun login(
            accountIdentifier: String,
            password: String
        ): Result<AuthSession> {
            lastIdentifier = accountIdentifier
            lastPassword = password
            return loginResult
        }

        override suspend fun register(
            accountIdentifier: String,
            password: String,
            role: UserRole,
            displayName: String?
        ): Result<AuthSession> {
            lastIdentifier = accountIdentifier
            lastRole = role
            lastDisplayName = displayName
            return registerResult
        }

        override suspend fun logout() {
            logoutCalled = true
        }
    }
}
