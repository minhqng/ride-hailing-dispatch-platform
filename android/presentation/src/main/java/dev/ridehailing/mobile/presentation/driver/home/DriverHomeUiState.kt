package dev.ridehailing.mobile.presentation.driver.home

import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.location.LocationSample
import dev.ridehailing.mobile.domain.location.LocationUploadState

/**
 * Why the OFFLINE → AVAILABLE command is currently unavailable.
 *
 * The screen and the ViewModel share this single projection so a blocked
 * GoOnline is never a silently disabled control: every non-[NONE] value maps
 * to a specific user-facing reason (and, where the user can fix it, an action).
 */
enum class GoOnlineBlocker {
    NONE,
    PROCESSING,
    CHECKING,
    SESSION_ACTION,
    ACCOUNT_PERMISSION,
    STALE_STATE,
    BACKEND_UNAVAILABLE,
    UNKNOWN_STATE,
    NOT_OFFLINE,
    PERMISSION_MISSING,
    LOCATION_SERVICES_DISABLED
}

/**
 * Screen UiState for Driver Home platform layer (D-W04-01, D-W04-08, D-W05-01, D-W05-04, D-W05-05, D-W05-06).
 *
 * Rules:
 * - Separates independent dimensions: authoritative DriverState, backend reachability, permission state,
 *   location services state, tracking state, telemetry upload state, mutation lock, canonical-state
 *   reconciliation, mutation-outcome uncertainty, and transient error.
 * - Does NOT infer backend reachability from DriverStatus; successful OFFLINE query means backend is available.
 * - driverState == null represents unknown authority and strictly disables GoOnline.
 * - While mutation outcome is unconfirmed or reconciliation is running, mutations and explicit recovery
 *   stay fenced and any retained DriverState is presented only as last known, never as current.
 * - Stale state with isBackendAvailable == false disables all mutations (GoOnline / GoOffline).
 * - Product-facing copy only; zero internal project or team jargon.
 */
sealed interface DriverHomeUiState {
    data object Loading : DriverHomeUiState

    data class Content(
        // Dimension 1: Authoritative Backend Driver State
        val driverState: DriverState? = null,

        // Dimension 2: Backend Dispatch Reachability & Notices
        val isBackendAvailable: Boolean = false,
        val backendStatusText: String = "Dispatch status not checked",
        val backendNotice: String? = "Dispatch status has not been confirmed yet.",
        val hasStatusCheckCompleted: Boolean = false,

        // Dimension 3: Runtime Permission State
        val permissionState: PermissionState = PermissionState.NotDetermined,

        // Dimension 4: Device System Location Services State
        val locationServiceState: LocationServiceState = LocationServiceState.Disabled,

        // Dimension 5: Local Platform Tracking State
        val trackingState: TrackingState = TrackingState.Stopped,
        val lastSample: LocationSample? = null,

        // Dimension 6: Telemetry Upload Seam State
        val uploadState: LocationUploadState = LocationUploadState.Idle,

        // Dimension 7: In-Flight Mutation Lock
        val isMutatingState: Boolean = false,

        // Dimension 8: Canonical-State Reconciliation
        /**
         * True while an automatic canonical Driver-state read is resolving a
         * mutation that could not be confirmed or a server conflict.
         */
        val isReconciling: Boolean = false,

        /**
         * True when the last GoOnline/GoOffline command may have reached the
         * server but its outcome is still unknown. Mutations remain fenced until
         * a canonical read confirms the current Driver state.
         */
        val isMutationOutcomeUnconfirmed: Boolean = false,

        /**
         * True when a conflict proved [driverState] outdated, or an ordinary
         * canonical read failed after a known state. The retained value is last
         * known, not current.
         */
        val isDriverStateStale: Boolean = false,

        /**
         * True after a 401/auth rejection remains unresolved. GoOnline/GoOffline
         * stay fenced until a successful canonical read proves authorization.
         * Sign Out and Refresh remain reachable; session recovery keeps the
         * ordinary mutation/staleness fence.
         */
        val isSessionActionRequired: Boolean = false,

        /** True after a 403/permission rejection remains unresolved. */
        val isAccountPermissionRequired: Boolean = false,

        // Dimension 9: Transient Error Message
        val errorMessage: String? = null,

        // Dimension 10: Trip-owned gross earnings projection (driver income UI)
        val earnings: DriverEarningsUiState = DriverEarningsUiState.Unavailable
    ) : DriverHomeUiState {
        private val isMutationFenced: Boolean
            get() = isMutatingState || isReconciling ||
                isMutationOutcomeUnconfirmed || isDriverStateStale

        private val isAuthorityActionRequired: Boolean
            get() = isSessionActionRequired || isAccountPermissionRequired

        // Authoritative business command eligibilities
        val goOnlineBlocker: GoOnlineBlocker get() = when {
            isMutatingState -> GoOnlineBlocker.PROCESSING
            isReconciling || isMutationOutcomeUnconfirmed -> GoOnlineBlocker.CHECKING
            isSessionActionRequired -> GoOnlineBlocker.SESSION_ACTION
            isAccountPermissionRequired -> GoOnlineBlocker.ACCOUNT_PERMISSION
            isDriverStateStale -> GoOnlineBlocker.STALE_STATE
            !isBackendAvailable -> GoOnlineBlocker.BACKEND_UNAVAILABLE
            driverState == null -> GoOnlineBlocker.UNKNOWN_STATE
            driverState.status != DriverStatus.OFFLINE -> GoOnlineBlocker.NOT_OFFLINE
            permissionState !is PermissionState.Granted -> GoOnlineBlocker.PERMISSION_MISSING
            locationServiceState !is LocationServiceState.Enabled ->
                GoOnlineBlocker.LOCATION_SERVICES_DISABLED
            else -> GoOnlineBlocker.NONE
        }

        val canGoOnline: Boolean get() = goOnlineBlocker == GoOnlineBlocker.NONE

        val canGoOffline: Boolean get() = isBackendAvailable &&
            driverState?.status == DriverStatus.AVAILABLE &&
            !isMutationFenced && !isAuthorityActionRequired

        val canRecoverSession: Boolean get() = !isMutationFenced

        // Compatibility properties for W3/W4 callers
        val isDispatchAvailable: Boolean get() = isBackendAvailable
        val dispatchStatus: String get() = backendStatusText
        val statusNotice: String? get() = backendNotice
    }

    data class Error(
        val message: String
    ) : DriverHomeUiState
}
