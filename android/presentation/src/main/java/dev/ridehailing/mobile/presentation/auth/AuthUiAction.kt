package dev.ridehailing.mobile.presentation.auth

import dev.ridehailing.mobile.domain.auth.UserRole

/**
 * Screen UiAction conventions for the Auth screen shell (D-W02-04).
 * All UI events are emitted as discrete, typed actions to the ViewModel.
 */
sealed interface AuthUiAction {
    data class IdentifierChanged(val identifier: String) : AuthUiAction
    data class PasswordChanged(val password: String) : AuthUiAction
    data class DisplayNameChanged(val displayName: String) : AuthUiAction
    data class RoleChanged(val role: UserRole) : AuthUiAction
    data class ModeChanged(val mode: AuthMode) : AuthUiAction
    data object SubmitLogin : AuthUiAction
    data object SubmitRegister : AuthUiAction
    data object CheckApproval : AuthUiAction
    data object Logout : AuthUiAction
    data object Retry : AuthUiAction
    data object DismissError : AuthUiAction
}
