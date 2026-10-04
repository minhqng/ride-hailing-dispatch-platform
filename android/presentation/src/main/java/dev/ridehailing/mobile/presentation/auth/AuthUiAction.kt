package dev.ridehailing.mobile.presentation.auth

/**
 * Screen UiAction conventions for the Auth screen shell (D-W02-04).
 * All UI events are emitted as discrete, typed actions to the ViewModel.
 */
sealed interface AuthUiAction {
    data class IdentifierChanged(val identifier: String) : AuthUiAction
    data object SubmitLogin : AuthUiAction
    data object Retry : AuthUiAction
    data object DismissError : AuthUiAction
}
