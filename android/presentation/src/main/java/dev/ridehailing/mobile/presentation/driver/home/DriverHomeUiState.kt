package dev.ridehailing.mobile.presentation.driver.home

import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.location.LocationSample

/**
 * Screen UiState for Driver Home platform layer (D-W04-01, D-W04-08).
 *
 * Rules:
 * - Separates 4 dimensions: backend status, permission state, location service state, and tracking state.
 * - Does NOT claim OFFLINE or AVAILABLE as backend authority while dispatch contract is pending.
 * - Product-facing copy only; zero internal project or team jargon.
 */
sealed interface DriverHomeUiState {
    data object Loading : DriverHomeUiState

    data class Content(
        // Dimension 1: Authoritative Backend Driver Status
        val backendStatusText: String = "Dispatch status unavailable",
        val isBackendAvailable: Boolean = false,
        val backendNotice: String? = "Driver dispatch service is disconnected. Background matching is currently unavailable.",

        // Dimension 2: Runtime Permission State
        val permissionState: PermissionState = PermissionState.NotDetermined,

        // Dimension 3: Device System Location Services State
        val locationServiceState: LocationServiceState = LocationServiceState.Disabled,

        // Dimension 4: Local Platform Tracking State
        val trackingState: TrackingState = TrackingState.Stopped,
        val lastSample: LocationSample? = null,

        // Production action eligibility
        val canStartTracking: Boolean = false
    ) : DriverHomeUiState {
        // Compatibility properties for W3 callers
        val isDispatchAvailable: Boolean get() = isBackendAvailable
        val dispatchStatus: String get() = backendStatusText
        val statusNotice: String? get() = backendNotice
    }

    data class Error(
        val message: String
    ) : DriverHomeUiState
}
