package dev.ridehailing.mobile.presentation.rider.home

/**
 * Screen UiActions for Rider Home shell (D-W03-M01).
 */
sealed interface RiderHomeUiAction {
    data object Refresh : RiderHomeUiAction
    data object DismissError : RiderHomeUiAction

    /** Explicit logout/account-switch entry; delegates to the single auth owner. */
    data object EndSession : RiderHomeUiAction
}
