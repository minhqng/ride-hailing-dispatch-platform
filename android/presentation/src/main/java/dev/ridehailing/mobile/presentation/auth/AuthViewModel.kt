package dev.ridehailing.mobile.presentation.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.ridehailing.mobile.domain.auth.AuthRepository
import dev.ridehailing.mobile.domain.auth.SessionProvider
import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.domain.auth.UserRole
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * State holder and ViewModel for the Auth screen shell (D-W02-04, docs/02 §3.1).
 *
 * Rules:
 * - Exposes single immutable [StateFlow] of [AuthUiState].
 * - Accepts [AuthUiAction] via [onAction].
 * - State-first design: messages and errors are part of [AuthUiState] and acknowledged explicitly.
 * - In W2, authentication wire contract is pending from Member C (TEAM_DEPENDENCY).
 *   Attempting to log in fails closed with an actionable message; never fabricates credentials.
 */
class AuthViewModel(
    private val sessionProvider: SessionProvider? = null,
    private val authRepository: AuthRepository? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow<AuthUiState>(AuthUiState.Content())
    val uiState: StateFlow<AuthUiState> = _uiState.asStateFlow()

    private val _authenticatedRole = MutableStateFlow<UserRole?>(null)
    val authenticatedRole: StateFlow<UserRole?> = _authenticatedRole.asStateFlow()

    private var currentIdentifier: String = ""

    companion object {
        /** Production/debug factory: binds the canonical auth repository. */
        fun factory(authRepository: AuthRepository?): androidx.lifecycle.ViewModelProvider.Factory =
            viewModelFactory {
                initializer { AuthViewModel(authRepository = authRepository) }
            }
    }

    fun onAction(action: AuthUiAction) {
        when (action) {
            is AuthUiAction.IdentifierChanged -> {
                currentIdentifier = action.identifier.trim()
                _uiState.value = AuthUiState.Content(
                    accountIdentifier = action.identifier,
                    isSubmitEnabled = currentIdentifier.isNotBlank()
                )
            }
            is AuthUiAction.SubmitLogin -> {
                submitLogin()
            }
            is AuthUiAction.Retry -> {
                submitLogin()
            }
            is AuthUiAction.DismissError -> {
                _uiState.value = AuthUiState.Content(
                    accountIdentifier = currentIdentifier,
                    isSubmitEnabled = currentIdentifier.isNotBlank()
                )
            }
        }
    }

    private fun submitLogin() {
        if (currentIdentifier.isBlank()) return

        _uiState.value = AuthUiState.Loading

        viewModelScope.launch {
            val repository = authRepository
            if (repository != null) {
                when (val existing = repository.getSessionState()) {
                    is SessionState.Authenticated -> {
                        _authenticatedRole.value = existing.role
                        _uiState.value = AuthUiState.Content(
                            accountIdentifier = currentIdentifier,
                            isSubmitEnabled = true
                        )
                    }
                    is SessionState.Unauthenticated -> {
                        repository.login(currentIdentifier)
                            .onSuccess { role ->
                                _authenticatedRole.value = role
                                _uiState.value = AuthUiState.Content(
                                    accountIdentifier = currentIdentifier,
                                    isSubmitEnabled = true
                                )
                            }
                            .onFailure { error ->
                                _uiState.value = AuthUiState.Error(
                                    message = error.message
                                        ?: "Authentication failed. Check the account ID and backend.",
                                    canRetry = true
                                )
                            }
                    }
                }
                return@launch
            }

            // Legacy shell behavior: no login port was composed.
            val sessionState = sessionProvider?.getSessionState() ?: SessionState.Unauthenticated
            when (sessionState) {
                is SessionState.Authenticated -> {
                    // Test fake scenario: state remains content with verified session
                    _uiState.value = AuthUiState.Content(
                        accountIdentifier = currentIdentifier,
                        isSubmitEnabled = true
                    )
                }
                is SessionState.Unauthenticated -> {
                    // Production behavior: fail-closed with clear service unavailable notice
                    _uiState.value = AuthUiState.Error(
                        message = "Authentication service is currently unavailable. Please try again later.",
                        canRetry = true
                    )
                }
            }
        }
    }
}
