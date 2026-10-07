package dev.ridehailing.mobile.presentation.driver.home

/**
 * User and platform actions for Driver Home (D-W04-08, D-W05-01, D-W05-05).
 */
sealed interface DriverHomeUiAction {
    data object Refresh : DriverHomeUiAction
    data object DismissError : DriverHomeUiAction
    data object RequestPermission : DriverHomeUiAction
    data object OpenSettings : DriverHomeUiAction
    data object EnableLocationServices : DriverHomeUiAction
    data object GoOnline : DriverHomeUiAction
    data object GoOffline : DriverHomeUiAction
    data class UpdatePermissionResult(
        val coarseGranted: Boolean,
        val fineGranted: Boolean,
        val shouldShowRationale: Boolean
    ) : DriverHomeUiAction
    data class UpdateLocationServiceState(
        val isEnabled: Boolean
    ) : DriverHomeUiAction
}
