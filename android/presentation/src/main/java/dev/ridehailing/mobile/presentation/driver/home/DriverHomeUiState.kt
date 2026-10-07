package dev.ridehailing.mobile.presentation.driver.home

import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.location.LocationSample
import dev.ridehailing.mobile.domain.location.LocationUploadState

/**
 * Screen UiState for Driver Home platform layer (D-W04-01, D-W04-08, D-W05-01, D-W05-04, D-W05-05, D-W05-06).
 *
 * Rules:
 * - Separates independent dimensions: authoritative DriverState, backend reachability, permission state,
 *   location services state, tracking state, telemetry upload state, mutation lock, and transient error.
 * - Does NOT infer backend reachability from DriverStatus; successful OFFLINE query means backend is available.
 * - driverState == null represents unknown authority and strictly disables GoOnline.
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
        val backendStatusText: String = "Dispatch status unavailable",
        val backendNotice: String? = "Driver dispatch service is disconnected. Background matching is currently unavailable.",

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

        // Dimension 8: Transient Error Message
        val errorMessage: String? = null
    ) : DriverHomeUiState {
        // Authoritative business command eligibilities
        val canGoOnline: Boolean get() = isBackendAvailable &&
            driverState?.status == DriverStatus.OFFLINE &&
            permissionState is PermissionState.Granted &&
            locationServiceState is LocationServiceState.Enabled &&
            !isMutatingState

        val canGoOffline: Boolean get() = isBackendAvailable &&
            driverState?.status == DriverStatus.AVAILABLE &&
            !isMutatingState

        // Compatibility properties for W3/W4 callers
        val isDispatchAvailable: Boolean get() = isBackendAvailable
        val dispatchStatus: String get() = backendStatusText
        val statusNotice: String? get() = backendNotice
    }

    data class Error(
        val message: String
    ) : DriverHomeUiState
}
