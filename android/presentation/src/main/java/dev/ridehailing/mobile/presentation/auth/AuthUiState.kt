package dev.ridehailing.mobile.presentation.auth

/**
 * Screen UiState conventions for the Auth screen shell (D-W02-03).
 * Models distinct lifecycle phases without generic base classes:
 * - Initial: neutral starting state
 * - Loading: asynchronous verification in flight
 * - Content: interactive shell with input state
 * - Recovering: session or network resynchronization in progress
 * - Error: failure state with retry directive
 */
sealed interface AuthUiState {
    data object Initial : AuthUiState

    data object Loading : AuthUiState

    data class Content(
        val accountIdentifier: String = "",
        val isSubmitEnabled: Boolean = false
    ) : AuthUiState

    data object Recovering : AuthUiState

    data class Error(
        val message: String,
        val canRetry: Boolean = true
    ) : AuthUiState
}
