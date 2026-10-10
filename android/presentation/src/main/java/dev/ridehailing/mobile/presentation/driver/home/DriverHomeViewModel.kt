package dev.ridehailing.mobile.presentation.driver.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.presentation.platform.permission.PermissionCoordinator
import dev.ridehailing.mobile.presentation.platform.tracking.DriverTrackingCoordinator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/**
 * State holder and ViewModel for Driver Home platform layer (D-W04-01, D-W04-08).
 *
 * Rules:
 * - Does NOT claim OFFLINE or AVAILABLE as backend authority while dispatch contract is pending.
 * - Separates backend status, permission state, location services state, and local tracking state.
 * - Prevents production tracking start when backend dispatch authority is unavailable.
 */
class DriverHomeViewModel(
    val permissionCoordinator: PermissionCoordinator = PermissionCoordinator(),
    val trackingCoordinator: DriverTrackingCoordinator? = null
) : ViewModel() {

    private val _isBackendAvailable = MutableStateFlow(false)
    private val _backendStatusText = MutableStateFlow("Dispatch status unavailable")
    private val _backendNotice = MutableStateFlow<String?>(
        "Driver dispatch service is disconnected. Background matching is currently unavailable."
    )
    private val _locationServiceState = MutableStateFlow<LocationServiceState>(LocationServiceState.Disabled)

    private val backendStatusFlow = combine(
        _backendStatusText,
        _isBackendAvailable,
        _backendNotice
    ) { text, isAvail, notice ->
        Triple(text, isAvail, notice)
    }

    val uiState: StateFlow<DriverHomeUiState> = combine(
        backendStatusFlow,
        permissionCoordinator.permissionState,
        _locationServiceState,
        trackingCoordinator?.trackingState ?: MutableStateFlow(TrackingState.Stopped),
        trackingCoordinator?.lastSample ?: MutableStateFlow(null)
    ) { (backendText, isBackendAvail, notice), permState, locSvcState, trackState, lastSample ->
        val canStart = isBackendAvail &&
            permState is PermissionState.Granted &&
            locSvcState is LocationServiceState.Enabled &&
            (trackState is TrackingState.Stopped || trackState is TrackingState.Error)

        DriverHomeUiState.Content(
            backendStatusText = backendText,
            isBackendAvailable = isBackendAvail,
            backendNotice = notice,
            permissionState = permState,
            locationServiceState = locSvcState,
            trackingState = trackState,
            lastSample = lastSample,
            canStartTracking = canStart
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = DriverHomeUiState.Content()
    )

    fun onAction(action: DriverHomeUiAction) {
        when (action) {
            is DriverHomeUiAction.Refresh -> refresh()
            is DriverHomeUiAction.DismissError -> Unit
            is DriverHomeUiAction.UpdatePermissionResult -> {
                permissionCoordinator.onPermissionResult(
                    coarseGranted = action.coarseGranted,
                    fineGranted = action.fineGranted,
                    shouldShowRationale = action.shouldShowRationale
                )
            }
            is DriverHomeUiAction.UpdateLocationServiceState -> {
                _locationServiceState.value = if (action.isEnabled) {
                    LocationServiceState.Enabled
                } else {
                    LocationServiceState.Disabled
                }
            }
            is DriverHomeUiAction.StartTracking -> {
                if (_isBackendAvailable.value) {
                    trackingCoordinator?.startTracking(viewModelScope)
                }
            }
            is DriverHomeUiAction.StopTracking -> {
                trackingCoordinator?.stopTracking()
            }
            is DriverHomeUiAction.RequestPermission -> {
                permissionCoordinator.markRequestInitiated()
            }
            is DriverHomeUiAction.OpenSettings,
            is DriverHomeUiAction.EnableLocationServices -> Unit
        }
    }

    private fun refresh() {
        _isBackendAvailable.value = false
        _backendStatusText.value = "Dispatch status unavailable"
        _backendNotice.value = "Driver dispatch service is disconnected. Background matching is currently unavailable."
    }
}
