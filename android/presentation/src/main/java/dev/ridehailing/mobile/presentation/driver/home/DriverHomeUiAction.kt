package dev.ridehailing.mobile.presentation.driver.home

/**
 * Screen UiActions for Driver Home shell (D-W03-M01).
 */
sealed interface DriverHomeUiAction {
    data object Refresh : DriverHomeUiAction
    data object DismissError : DriverHomeUiAction
}
