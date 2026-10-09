package dev.ridehailing.mobile.presentation.driver.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ridehailing.mobile.domain.driver.DriverLocationUploader
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.presentation.platform.permission.PermissionCoordinator
import dev.ridehailing.mobile.presentation.platform.tracking.DriverTrackingCoordinator
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * State holder and ViewModel for Driver Home platform layer (D-W04-01, D-W04-08, D-W05-01, D-W05-04, D-W05-05, D-W05-06).
 *
 * Rules:
 * - Requires non-null [DriverRepository], [DriverLocationUploader], and [DriverTrackingCoordinator].
 * - Separates independent dimensions: authoritative DriverState, backend reachability, permissions, GPS,
 *   tracking lifecycle, telemetry upload state, in-flight mutation lock, and user errors.
 * - GoOnline requires known authoritative OFFLINE state and reachable backend before starting local tracking.
 * - GoOffline follows canonical backend-first ordering: backend call commits before local tracking stop.
 * - Telemetry upload state is observed and exposed without mutating authoritative DriverState.
 * - Raw tracking bypass is eliminated: no direct StartTracking/StopTracking handlers in production.
 * - Foreground reconciliation (D-W07-05): every genuine Home RESUME re-requests Driver-state
 *   reconciliation through the single shared query owner. The bound is concurrency/authority
 *   based (single-flight + mutation guard), never time based.
 * - authorityEpoch invalidates every read that began before a later GoOnline/GoOffline ATTEMPT,
 *   including attempts that later fail. Query cancellation is local cleanup only, never authority.
 */
class DriverHomeViewModel(
    private val driverRepository: DriverRepository,
    private val driverLocationUploader: DriverLocationUploader,
    private val trackingCoordinator: DriverTrackingCoordinator,
    val permissionCoordinator: PermissionCoordinator = PermissionCoordinator()
) : ViewModel() {

    private data class StateSlice(
        val driverState: DriverState?,
        val isBackendAvailable: Boolean,
        val backendStatusText: String,
        val backendNotice: String?,
        val isMutating: Boolean,
        val errorMessage: String?
    )

    private val _driverState = MutableStateFlow<DriverState?>(null)
    private val _isBackendAvailable = MutableStateFlow(false)
    private val _backendStatusText = MutableStateFlow("Dispatch status unavailable")
    private val _backendNotice = MutableStateFlow<String?>(
        "Driver dispatch service is disconnected. Background matching is currently unavailable."
    )
    private val _locationServiceState = MutableStateFlow<LocationServiceState>(LocationServiceState.Disabled)
    private val _isMutatingState = MutableStateFlow(false)
    private val _errorMessage = MutableStateFlow<String?>(null)

    /**
     * Local generation invalidating stale Driver-state reads (D-W07-05).
     *
     * Incremented ONLY when an accepted GoOnline/GoOffline mutation ATTEMPT begins —
     * never on queries or on mutation completion. A read captures this value before its
     * repository call and may apply its result only when the value is unchanged, so reads
     * older than a later attempt (including failed attempts) are always discarded.
     * Main-thread ViewModel entries mutate this synchronously before suspension.
     * This subsumes the earlier W05 fetch-generation fence (which bumped only on
     * mutation success): invalidation at attempt start is strictly earlier and covers
     * failed attempts as well, so no separate success-only generation is retained.
     */
    private var authorityEpoch: Long = 0

    /**
     * Single tracked current Driver read query shared by init, manual Refresh and
     * foreground resume. A second read request while this Job is active is ignored.
     * Cancelled at mutation-attempt start so an invalidated read cannot swallow a later
     * valid refresh; cancellation is cleanup only, epoch mismatch remains the guard.
     */
    private var activeQueryJob: Job? = null

    private val backendReachabilityFlow = combine(
        _isBackendAvailable,
        _backendStatusText,
        _backendNotice
    ) { isAvail, statusText, notice ->
        Triple(isAvail, statusText, notice)
    }

    private val mutationFlow = combine(
        _isMutatingState,
        _errorMessage
    ) { isMutating, err ->
        isMutating to err
    }

    private val stateSliceFlow = combine(
        _driverState,
        backendReachabilityFlow,
        mutationFlow
    ) { dState, (isAvail, statusText, notice), (isMutating, err) ->
        StateSlice(dState, isAvail, statusText, notice, isMutating, err)
    }

    val uiState: StateFlow<DriverHomeUiState> = combine(
        stateSliceFlow,
        permissionCoordinator.permissionState,
        _locationServiceState,
        trackingCoordinator.trackingState,
        combine(trackingCoordinator.lastSample, driverLocationUploader.uploadState) { sample, upload ->
            sample to upload
        }
    ) { slice, permState, locSvcState, trackState, (sample, upload) ->
        DriverHomeUiState.Content(
            driverState = slice.driverState,
            isBackendAvailable = slice.isBackendAvailable,
            backendStatusText = slice.backendStatusText,
            backendNotice = slice.backendNotice,
            permissionState = permState,
            locationServiceState = locSvcState,
            trackingState = trackState,
            lastSample = sample,
            uploadState = upload,
            isMutatingState = slice.isMutating,
            errorMessage = slice.errorMessage
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = DriverHomeUiState.Content()
    )

    init {
        requestDriverStateRefresh()
    }

    /**
     * Foreground reconciliation entry (D-W07-05 Home scope).
     * Called on genuine Home RESUME / navigation re-entry. Read-only refetch request;
     * bounded by the shared single-flight owner and the mutation guard. Never invents state.
     */
    fun onForegroundResumed() {
        requestDriverStateRefresh()
    }

    fun onAction(action: DriverHomeUiAction) {
        when (action) {
            is DriverHomeUiAction.Refresh -> {
                _errorMessage.value = null
                requestDriverStateRefresh()
            }
            is DriverHomeUiAction.DismissError -> {
                _errorMessage.value = null
            }
            is DriverHomeUiAction.GoOnline -> goOnline()
            is DriverHomeUiAction.GoOffline -> goOffline()
            is DriverHomeUiAction.UpdatePermissionResult -> {
                permissionCoordinator.onPermissionResult(
                    coarseGranted = action.coarseGranted,
                    fineGranted = action.fineGranted,
                    shouldShowRationale = action.shouldShowRationale
                )
                stopTrackingIfPrerequisitesLost()
            }
            is DriverHomeUiAction.SyncPermissionState -> {
                // P1 production sync: resume/settings-return re-observation of
                // the real OS state. Uses checkPermission (not
                // onPermissionResult) so a fresh install that never prompted
                // stays NotDetermined instead of being misread as
                // PermanentlyDenied.
                permissionCoordinator.checkPermission(
                    hasCoarse = action.coarseGranted,
                    hasFine = action.fineGranted,
                    shouldShowRationale = action.shouldShowRationale
                )
                stopTrackingIfPrerequisitesLost()
            }
            is DriverHomeUiAction.UpdateLocationServiceState -> {
                _locationServiceState.value = if (action.isEnabled) {
                    LocationServiceState.Enabled
                } else {
                    LocationServiceState.Disabled
                }
                stopTrackingIfPrerequisitesLost()
            }
            is DriverHomeUiAction.RequestPermission -> {
                permissionCoordinator.markRequestInitiated()
            }
            is DriverHomeUiAction.OpenSettings,
            is DriverHomeUiAction.EnableLocationServices -> Unit
        }
    }

    /**
     * Single shared Driver-state read entry for init, manual Refresh and foreground resume.
     *
     * Rules:
     * - No new query while [_isMutatingState] is true (authority intent in flight).
     * - No second query while a logically-current query is active (single-flight).
     * - Captures [authorityEpoch] before the repository call; a result (success or failure)
     *   applies only when the captured epoch still matches and no mutation is active.
     *   Stale results are discarded completely, including stale failures (which must not
     *   downgrade newer presentation to backend-unavailable).
     * - CancellationException is never mapped to UI state; coroutine cancellation propagates.
     */
    private fun requestDriverStateRefresh() {
        if (_isMutatingState.value) return
        if (activeQueryJob?.isActive == true) return
        val capturedEpoch = authorityEpoch
        activeQueryJob = viewModelScope.launch {
            try {
                driverRepository.getDriverState().fold(
                    onSuccess = { state ->
                        if (capturedEpoch != authorityEpoch || _isMutatingState.value) return@fold
                        _driverState.value = state
                        _isBackendAvailable.value = true
                        _backendStatusText.value = when (state.status) {
                            DriverStatus.OFFLINE -> "Dispatch Connected — Offline"
                            DriverStatus.AVAILABLE -> "Dispatch Connected — Available"
                            DriverStatus.RESERVED -> "Dispatch Connected — Reserved"
                            DriverStatus.ON_TRIP -> "Dispatch Connected — On Trip"
                        }
                        _backendNotice.value = null
                    },
                    onFailure = {
                        if (capturedEpoch != authorityEpoch || _isMutatingState.value) return@fold
                        _isBackendAvailable.value = false
                        _backendStatusText.value = "Dispatch status unavailable"
                        if (_driverState.value != null) {
                            _backendNotice.value = "Dispatch service unreachable. Showing last known state."
                        } else {
                            _backendNotice.value = "Driver dispatch service is disconnected. Background matching is currently unavailable."
                        }
                    }
                )
            } finally {
                if (activeQueryJob === coroutineContext[Job]) activeQueryJob = null
            }
        }
    }

    private fun goOnline() {
        val content = uiState.value as? DriverHomeUiState.Content ?: return
        if (!content.canGoOnline) return

        // Authority-attempt invalidation (D-W07-05): every accepted mutation attempt
        // invalidates older reads, including attempts that later fail. Synchronous on the
        // Main thread before suspension so no in-flight query can slip a completion between
        // acceptance and invalidation. Query cancellation below is cleanup only, never authority.
        authorityEpoch++
        activeQueryJob?.cancel()
        activeQueryJob = null
        _isMutatingState.value = true
        _errorMessage.value = null

        viewModelScope.launch {
            driverRepository.goOnline().fold(
                onSuccess = { state ->
                    _driverState.value = state
                    _isBackendAvailable.value = true
                    _backendStatusText.value = "Dispatch Connected — Available"
                    _backendNotice.value = null
                    _isMutatingState.value = false

                    // Defense-in-depth: verify prerequisites still hold after
                    // backend success before starting collection. UI gate
                    // (canGoOnline) already checked, but permission could have
                    // been revoked during the network call.
                    val permission = permissionCoordinator.permissionState.value
                    val serviceState = _locationServiceState.value
                    if (!trackingCoordinator.canStartTracking(permission, serviceState)) {
                        _errorMessage.value = "Online dispatch confirmed, but background location tracking failed to start. Please check location settings."
                        return@fold
                    }
                    val started = trackingCoordinator.startTracking(viewModelScope)
                    if (!started && trackingCoordinator.trackingState.value !is TrackingState.Running) {
                        _errorMessage.value = "Online dispatch confirmed, but background location tracking failed to start. Please check location settings."
                    }
                },
                onFailure = { error ->
                    _isMutatingState.value = false
                    _isBackendAvailable.value = false
                    _errorMessage.value = error.message ?: "Failed to go online: dispatch service is currently unavailable."
                }
            )
        }
    }

    private fun goOffline() {
        val content = uiState.value as? DriverHomeUiState.Content ?: return
        if (!content.canGoOffline) return

        // Authority-attempt invalidation (D-W07-05): symmetric to goOnline().
        authorityEpoch++
        activeQueryJob?.cancel()
        activeQueryJob = null
        _isMutatingState.value = true
        _errorMessage.value = null

        viewModelScope.launch {
            driverRepository.goOffline().fold(
                onSuccess = { state ->
                    _driverState.value = state
                    _isBackendAvailable.value = true
                    _backendStatusText.value = "Dispatch Connected — Offline"
                    _backendNotice.value = null
                    _isMutatingState.value = false

                    try {
                        trackingCoordinator.stopTracking()
                    } catch (e: Exception) {
                        _errorMessage.value = "Went offline on dispatch, but local tracking stop failed: ${e.message}"
                    }
                },
                onFailure = { error ->
                    _isMutatingState.value = false
                    _errorMessage.value = error.message ?: "Failed to go offline: backend operation failed."
                }
            )
        }
    }

    /**
     * Stops collection when prerequisites are lost while tracking (permission
     * revoked or location services disabled). No new unauthorized samples are
     * collected; retained buffer handling stays with the uploader (no fake
     * success, no auto-discard of transient). FGS stop follows via NavHost
     * observing trackingState.
     */
    private fun stopTrackingIfPrerequisitesLost() {
        val tracking = trackingCoordinator.trackingState.value
        if (tracking !is TrackingState.Running) return
        val permission = permissionCoordinator.permissionState.value
        val serviceState = _locationServiceState.value
        val hasPermission = permission is dev.ridehailing.mobile.domain.driver.PermissionState.Granted
        val hasService = serviceState is dev.ridehailing.mobile.domain.driver.LocationServiceState.Enabled
        if (!hasPermission || !hasService) {
            try {
                trackingCoordinator.stopTracking()
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        fun provideFactory(
            driverRepository: DriverRepository,
            driverLocationUploader: DriverLocationUploader,
            trackingCoordinator: DriverTrackingCoordinator,
            permissionCoordinator: PermissionCoordinator = PermissionCoordinator()
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return DriverHomeViewModel(
                    driverRepository = driverRepository,
                    driverLocationUploader = driverLocationUploader,
                    trackingCoordinator = trackingCoordinator,
                    permissionCoordinator = permissionCoordinator
                ) as T
            }
        }
    }
}
