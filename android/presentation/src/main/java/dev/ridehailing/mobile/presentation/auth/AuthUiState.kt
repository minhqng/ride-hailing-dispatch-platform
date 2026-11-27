package dev.ridehailing.mobile.presentation.auth

import dev.ridehailing.mobile.domain.auth.UserRole

/**
 * Screen UiState conventions for the Auth screen shell (D-W02-03).
 * Models distinct lifecycle phases without generic base classes:
 * - Initial: neutral starting state
 * - Loading: asynchronous verification in flight
 * - Content: interactive login or registration form
 * - Recovering: session or network resynchronization in progress
 * - DriverPendingApproval: authenticated Driver waiting for operator approval
 * - Error: failure state with retry directive
 */
enum class AuthMode { LOGIN, REGISTER }

sealed interface AuthUiState {
    data object Initial : AuthUiState

    data object Loading : AuthUiState

    data class Content(
        val accountIdentifier: String = "",
        val isSubmitEnabled: Boolean = false,
        val password: String = "",
        val displayName: String = "",
        val role: UserRole = UserRole.RIDER,
        val mode: AuthMode = AuthMode.LOGIN,
        val isSubmitting: Boolean = false
    ) : AuthUiState

    /**
     * A Driver account is valid but not approved. The app must not navigate to
     * the Driver graph or allow going online while this state is shown.
     */
    data class DriverPendingApproval(
        val displayName: String? = null
    ) : AuthUiState

    data object Recovering : AuthUiState

    data class Error(
        val message: String,
        val canRetry: Boolean = true
    ) : AuthUiState
}
