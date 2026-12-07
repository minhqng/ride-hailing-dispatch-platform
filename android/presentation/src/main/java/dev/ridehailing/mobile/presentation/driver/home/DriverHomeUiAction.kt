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
    /**
     * User-initiated retry of the UI-only map seed. Reads one freshest
     * last-known fix; never starts tracking and never uploads.
     */
    data object RefreshLocation : DriverHomeUiAction
    data object GoOnline : DriverHomeUiAction
    data object GoOffline : DriverHomeUiAction
    data object RecoverSession : DriverHomeUiAction
    data class UpdatePermissionResult(
        val coarseGranted: Boolean,
        val fineGranted: Boolean,
        val shouldShowRationale: Boolean
    ) : DriverHomeUiAction
    /**
     * Production OS state re-synchronization (P1): dispatched on Activity
     * resume and settings return with freshly inspected grant/rationale
     * values. Unlike [UpdatePermissionResult] (an actual OS dialog result),
     * this preserves [dev.ridehailing.mobile.domain.driver.PermissionState.NotDetermined]
     * when the user was never prompted.
     */
    data class SyncPermissionState(
        val coarseGranted: Boolean,
        val fineGranted: Boolean,
        val shouldShowRationale: Boolean
    ) : DriverHomeUiAction
    data class UpdateLocationServiceState(
        val isEnabled: Boolean
    ) : DriverHomeUiAction

    /** Reloads the Trip-owned gross earnings projection for [days] (1..365). */
    data class RefreshEarnings(val days: Int = 30) : DriverHomeUiAction

    /** Reloads the per-trip earnings history first page. */
    data object RefreshEarningsTrips : DriverHomeUiAction

    /** Appends the next keyset page of the per-trip earnings history. */
    data object LoadMoreEarningsTrips : DriverHomeUiAction

    /** Retries a failed first page read of the per-trip earnings history. */
    data object RetryEarningsTrips : DriverHomeUiAction

    /** Retries a failed append of the per-trip earnings history. */
    data object RetryLoadMoreEarningsTrips : DriverHomeUiAction


    data object EndSession : DriverHomeUiAction
}
