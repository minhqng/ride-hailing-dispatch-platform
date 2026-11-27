package dev.ridehailing.mobile.presentation.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.ridehailing.mobile.domain.auth.AuthException
import dev.ridehailing.mobile.domain.auth.AuthRepository
import dev.ridehailing.mobile.domain.auth.AuthSession
import dev.ridehailing.mobile.domain.auth.SessionProvider
import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.domain.auth.UserRole
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/**
 * State holder for login and registration (D-W02-04, docs/02 §3.1).
 *
 * Production rules:
 * - Login is accountIdentifier + password; registration carries role and an
 *   optional display name.
 * - The role and driver approval always come from the Identity response
 *   (RHI-019); nothing is fabricated locally.
 * - A pending Driver never emits [authenticatedRole], so navigation and
 *   Driver commands stay fail-closed while the waiting state is shown.
 */
class AuthViewModel(
    private val sessionProvider: SessionProvider? = null,
    private val authRepository: AuthRepository? = null,
    startInRegisterMode: Boolean = false
) : ViewModel() {

    private val initialMode = if (startInRegisterMode) AuthMode.REGISTER else AuthMode.LOGIN
    private val _uiState = MutableStateFlow<AuthUiState>(AuthUiState.Content(mode = initialMode))
    val uiState: StateFlow<AuthUiState> = _uiState.asStateFlow()

    private val _authenticatedRole = MutableStateFlow<UserRole?>(null)
    val authenticatedRole: StateFlow<UserRole?> = _authenticatedRole.asStateFlow()

    private var content = AuthUiState.Content(mode = initialMode)

    init {
        if (authRepository != null) {
            viewModelScope.launch {
                if (authRepository.isDriverApprovalPending()) {
                    _uiState.value = AuthUiState.DriverPendingApproval()
                }
            }
        }
    }

    companion object {
        /** Production/debug factory: binds the canonical auth repository. */
        fun factory(
            authRepository: AuthRepository?,
            startInRegisterMode: Boolean = false
        ): androidx.lifecycle.ViewModelProvider.Factory =
            viewModelFactory {
                initializer {
                    AuthViewModel(
                        authRepository = authRepository,
                        startInRegisterMode = startInRegisterMode
                    )
                }
            }
    }

    fun onAction(action: AuthUiAction) {
        when (action) {
            is AuthUiAction.IdentifierChanged -> update {
                it.copy(
                    accountIdentifier = action.identifier,
                    isSubmitEnabled = canSubmit(it.copy(accountIdentifier = action.identifier))
                )
            }
            is AuthUiAction.PasswordChanged -> update {
                it.copy(
                    password = action.password,
                    isSubmitEnabled = canSubmit(it.copy(password = action.password))
                )
            }
            is AuthUiAction.DisplayNameChanged -> update {
                it.copy(displayName = action.displayName)
            }
            is AuthUiAction.RoleChanged -> update {
                it.copy(
                    role = action.role,
                    isSubmitEnabled = canSubmit(it.copy(role = action.role))
                )
            }
            is AuthUiAction.ModeChanged -> {
                content = content.copy(
                    mode = action.mode,
                    isSubmitEnabled = canSubmit(content.copy(mode = action.mode))
                )
                _uiState.value = content
            }
            is AuthUiAction.SubmitLogin -> submitLogin()
            is AuthUiAction.SubmitRegister -> submitRegistration()
            is AuthUiAction.CheckApproval -> checkApproval()
            is AuthUiAction.Logout -> logout()
            is AuthUiAction.Retry -> {
                when (content.mode) {
                    AuthMode.LOGIN -> submitLogin()
                    AuthMode.REGISTER -> submitRegistration()
                }
            }
            is AuthUiAction.DismissError -> _uiState.value = content
        }
    }

    private fun update(transform: (AuthUiState.Content) -> AuthUiState.Content) {
        content = transform(content)
        _uiState.value = content
    }

    private fun canSubmit(state: AuthUiState.Content): Boolean {
        if (state.accountIdentifier.isBlank() || state.isSubmitting) return false
        return when (state.mode) {
            AuthMode.LOGIN -> state.password.isNotEmpty()
            AuthMode.REGISTER -> state.password.length >= 8
        }
    }

    private fun submitLogin() {
        if (content.accountIdentifier.isBlank() || content.password.isEmpty()) return
        val repository = authRepository
        if (repository == null) {
            // Legacy shell behavior: no auth port was composed.
            submitWithLegacyProvider()
            return
        }
        content = content.copy(isSubmitting = true, isSubmitEnabled = false)
        _uiState.value = AuthUiState.Loading
        viewModelScope.launch {
            val result = repository.login(content.accountIdentifier.trim(), content.password)
            content = content.copy(isSubmitting = false)
            content = content.copy(isSubmitEnabled = canSubmit(content))
            result.fold(
                onSuccess = ::onAuthenticated,
                onFailure = { failure -> onFailure(failure) }
            )
        }
    }

    private fun submitRegistration() {
        if (content.accountIdentifier.isBlank() || content.password.length < 8) return
        val repository = authRepository
        if (repository == null) {
            _uiState.value = AuthUiState.Error(
                message = "Registration is unavailable in this build.",
                canRetry = false
            )
            return
        }
        content = content.copy(isSubmitting = true, isSubmitEnabled = false)
        _uiState.value = AuthUiState.Loading
        viewModelScope.launch {
            val result = repository.register(
                accountIdentifier = content.accountIdentifier.trim(),
                password = content.password,
                role = content.role,
                displayName = content.displayName.takeIf { it.isNotBlank() }
            )
            content = content.copy(isSubmitting = false)
            content = content.copy(isSubmitEnabled = canSubmit(content))
            result.fold(
                onSuccess = ::onAuthenticated,
                onFailure = { failure -> onFailure(failure) }
            )
        }
    }

    private fun onAuthenticated(session: AuthSession) {
        if (session.role == UserRole.DRIVER && !session.driverApproved) {
            _uiState.value = AuthUiState.DriverPendingApproval(session.displayName)
            return
        }
        _authenticatedRole.value = session.role
        content = content.copy(isSubmitEnabled = true)
        _uiState.value = content
    }

    private fun onFailure(error: Throwable) {
        if (error is CancellationException) throw error
        _uiState.value = AuthUiState.Error(
            message = error.toUserMessage(),
            canRetry = true
        )
    }

    private fun checkApproval() {
        val repository = authRepository ?: return
        _uiState.value = AuthUiState.Loading
        viewModelScope.launch {
            try {
                when (val state = repository.getSessionState()) {
                    is SessionState.Authenticated -> {
                        _authenticatedRole.value = state.role
                        _uiState.value = content
                    }
                    is SessionState.Unauthenticated -> {
                        _uiState.value = if (repository.isDriverApprovalPending()) {
                            AuthUiState.DriverPendingApproval()
                        } else {
                            AuthUiState.Error(
                                message = "Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại.",
                                canRetry = false
                            )
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _uiState.value = AuthUiState.DriverPendingApproval()
            }
        }
    }

    private fun logout() {
        val repository = authRepository
        _uiState.value = AuthUiState.Loading
        viewModelScope.launch {
            try {
                repository?.logout()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Local credentials and hooks have already run in the owner;
                // return to a clean login form rather than trapping the user.
            }
            _authenticatedRole.value = null
            content = AuthUiState.Content(mode = AuthMode.LOGIN)
            _uiState.value = content
        }
    }

    private fun submitWithLegacyProvider() {
        _uiState.value = AuthUiState.Loading
        viewModelScope.launch {
            val sessionState = sessionProvider?.getSessionState() ?: SessionState.Unauthenticated
            when (sessionState) {
                is SessionState.Authenticated -> {
                    _authenticatedRole.value = sessionState.role
                    _uiState.value = content
                }
                is SessionState.Unauthenticated -> {
                    _uiState.value = AuthUiState.Error(
                        message = "Dịch vụ đăng nhập hiện không khả dụng. Vui lòng thử lại sau.",
                        canRetry = true
                    )
                }
            }
        }
    }
}

private fun Throwable.toUserMessage(): String = when ((this as? AuthException)?.code) {
    "INVALID_CREDENTIALS" -> "Tài khoản hoặc mật khẩu không đúng."
    "ACCOUNT_DISABLED" -> "Tài khoản đã bị khóa. Vui lòng liên hệ hỗ trợ."
    "TOO_MANY_ATTEMPTS", "RATE_LIMITED" ->
        "Quá nhiều lần thử. Vui lòng đợi vài phút rồi thử lại."
    "ACCOUNT_EXISTS" -> "Tài khoản này đã tồn tại. Hãy đăng nhập."
    "INVALID_REQUEST" -> message ?: "Thông tin chưa hợp lệ."
    "NETWORK_UNAVAILABLE" -> "Không kết nối được TỚI. Kiểm tra mạng và thử lại."
    "MFA_REQUIRED" -> "Tài khoản cần mã xác minh hai lớp."
    "PASSWORD_REQUIRED" -> "Vui lòng nhập mật khẩu."
    else -> message ?: "Đăng nhập thất bại. Vui lòng thử lại."
}
