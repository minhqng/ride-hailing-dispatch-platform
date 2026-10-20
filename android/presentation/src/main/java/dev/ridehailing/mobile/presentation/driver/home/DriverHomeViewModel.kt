package dev.ridehailing.mobile.presentation.driver.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ridehailing.mobile.domain.auth.AuthRepository
import dev.ridehailing.mobile.domain.driver.DriverLocationUploader
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverSessionGrants
import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.error.RetryDirective
import dev.ridehailing.mobile.presentation.platform.permission.PermissionCoordinator
import dev.ridehailing.mobile.presentation.platform.tracking.DriverTrackingCoordinator
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
 *   reconciliation unless a query is already running (resume storms coalesce) or an
 *   authority mutation is in flight. Manual Refresh always issues a new sequence-fenced
 *   read (subject to the mutation guard) so rapid taps converge on the latest tap
 *   (W05 F-03 latest-wins).
 * - authorityEpoch invalidates every read that began before a later GoOnline/GoOffline ATTEMPT,
 *   including attempts that later fail. Query cancellation is local cleanup only, never authority.
 */
class DriverHomeViewModel(
    private val driverRepository: DriverRepository,
    private val driverLocationUploader: DriverLocationUploader,
    private val trackingCoordinator: DriverTrackingCoordinator,
    val permissionCoordinator: PermissionCoordinator = PermissionCoordinator(),
    private val sessionGrants: DriverSessionGrants? = null,
    private val authRepository: AuthRepository? = null,
    private val recoveryAttempts: Int = 2
) : ViewModel() {

    init {
        require(recoveryAttempts >= 1) { "recoveryAttempts must be positive" }
    }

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
    private val _sessionEnded = MutableStateFlow(false)


    val sessionEnded: StateFlow<Boolean> = _sessionEnded.asStateFlow()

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
    private var endingSession = false
    private var logoutInProgress = false

    /**
     * Latest-wins sequence for concurrent Driver-state reads (W05 F-03, unified with
     * D-W07-05 by leader repair).
     *
     * Every issued read (init, manual Refresh, non-coalesced foreground resume) takes
     * the next sequence value; only the newest issued sequence may apply its result.
     * Manual Refresh always issues a new read while no authority mutation is in
     * flight, so rapid taps converge on the latest tap (F-03); stale completions and
     * stale failures are discarded. This replaces
     * D-W07's draft single-flight-ignore, which dropped overlapping manual Refresh
     * calls and regressed F-03. Foreground auto-resume still coalesces with an
     * in-flight read (see [activeQueries]) because a resume storm adds no information
     * beyond the already-running query; no W05 oracle covers foreground entry.
     */
    private var readSequence = 0L
    private var latestIssuedSequence = 0L

    /**
     * Currently running Driver-state read jobs. Used ONLY to coalesce system-driven
     * foreground resumes with an already-running query (non-empty set ⇒ resume adds
     * no new query). Manual Refresh never consults this set and always issues its own
     * sequence-fenced read (W05 F-03 latest-wins).
     *
     * A mutation attempt cancels and untracks every job in this set (best-effort
     * drain): cooperative reads abort, and non-cooperative reads that still produce
     * a late result are discarded by [authorityEpoch]/sequence mismatch. Cancellation
     * is therefore cleanup/drain only — never authority — but it IS load-bearing:
     * without it, a swallowed late result lingers in test fakes (and conceivably in
     * real transports) and poisons the next legitimately-issued query (D-W07 S1-11).
     */
    private val activeQueries = mutableSetOf<Job>()
    private var removeInvalidationListener: (() -> Unit)? = null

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
        removeInvalidationListener = sessionGrants?.addInvalidationListener { owner ->
            if (owner != null && _driverState.value?.driverId == owner) {
                endingSession = true
                authorityEpoch++
                activeQueries.toList().forEach { it.cancel() }
                activeQueries.clear()
                trackingCoordinator.stopTracking()
                driverLocationUploader.clearSamples()
                _driverState.value = null
                _isBackendAvailable.value = false
            }
        }
        requestDriverStateRefresh()
    }

    /**
     * Foreground reconciliation entry (D-W07-05 Home scope).
     * Called on genuine Home RESUME / navigation re-entry. Read-only refetch request;
     * coalesced with an already-running query (resume storms add no information) and
     * guarded by the mutation lock. Never invents state. Manual Refresh always issues
     * its own fenced read (W05 F-03) and is unaffected by this coalescing.
     */
    fun onForegroundResumed() {
        requestDriverStateRefresh(fromForeground = true)
    }

    fun onAction(action: DriverHomeUiAction) {
        if (endingSession && action !is DriverHomeUiAction.EndSession) return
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
            is DriverHomeUiAction.RecoverSession -> {
                _errorMessage.value = null
                beginRecovery(recoveryAttempts)
            }
            is DriverHomeUiAction.EndSession -> endSession()
            is DriverHomeUiAction.UpdatePermissionResult -> {
                permissionCoordinator.onPermissionResult(
                    coarseGranted = action.coarseGranted,
                    fineGranted = action.fineGranted,
                    shouldShowRationale = action.shouldShowRationale
                )
                onTrackingPrerequisitesChanged()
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
                onTrackingPrerequisitesChanged()
            }
            is DriverHomeUiAction.UpdateLocationServiceState -> {
                _locationServiceState.value = if (action.isEnabled) {
                    LocationServiceState.Enabled
                } else {
                    LocationServiceState.Disabled
                }
                onTrackingPrerequisitesChanged()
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
     * Rules (leader-unified W05 F-03 + D-W07-05):
     * - No new query while [_isMutatingState] is true (authority intent in flight).
     * - Foreground auto-resume coalesces with an already-running query (resume storms
     *   add no information); manual Refresh always issues (the mutation guard above
     *   applies first) so rapid taps converge on the latest tap (F-03 latest-wins).
     * - Captures [authorityEpoch] and a read sequence before the repository call; a
     *   result (success or failure) applies only when the captured epoch still matches,
     *   the sequence is still the newest issued, and no mutation is active.
     *   Stale results are discarded completely, including stale failures (which must not
     *   downgrade newer presentation to backend-unavailable).
     */
    private fun requestDriverStateRefresh(fromForeground: Boolean = false) {
        if (_isMutatingState.value || endingSession) return
        if (fromForeground && activeQueries.isNotEmpty()) return
        val capturedEpoch = authorityEpoch
        val mySequence = ++readSequence
        latestIssuedSequence = mySequence
        // Lazy start + register-then-start: under Main.immediate a repository result
        // that completes without suspending would otherwise finish the coroutine
        // before activeQueries.add(job), leaving a dead job tracked indefinitely and
        // silently coalescing every future foreground resume away (W7-S1-16).
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                driverRepository.getDriverState().fold(
                    onSuccess = { state ->
                        if (capturedEpoch != authorityEpoch || mySequence != latestIssuedSequence || _isMutatingState.value) return@fold
                        _driverState.value = state
                        if (state.status == DriverStatus.OFFLINE) {
                            val tracking = trackingCoordinator.trackingState.value
                            if (tracking is TrackingState.Running || tracking is TrackingState.Starting) {
                                trackingCoordinator.stopTracking()
                            }
                        }
                        _isBackendAvailable.value = true
                        _backendStatusText.value = when (state.status) {
                            DriverStatus.OFFLINE -> "Dispatch Connected — Offline"
                            DriverStatus.AVAILABLE -> "Dispatch Connected — Available"
                            DriverStatus.RESERVED -> "Dispatch Connected — Reserved"
                            DriverStatus.ON_TRIP -> "Dispatch Connected — On Trip"
                        }
                        _backendNotice.value = null
                        val rotated = detectRotatedGrant(state)
                        if (endingSession || capturedEpoch != authorityEpoch || mySequence != latestIssuedSequence) return@fold
                        when (rotated) {
                            true -> onGrantRotationDetected()
                            false -> maybeResumeTracking(state, capturedEpoch, mySequence)
                        }
                    },
                    onFailure = {
                        if (capturedEpoch != authorityEpoch || mySequence != latestIssuedSequence || _isMutatingState.value) return@fold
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
                activeQueries.remove(coroutineContext[Job])
            }
        }
        activeQueries.add(job)
        job.start()
    }


    private fun beginRecovery(attempts: Int) {
        if (_isMutatingState.value || endingSession) return
        authorityEpoch++
        activeQueries.toList().forEach { it.cancel() }
        activeQueries.clear()
        _isMutatingState.value = true
        _errorMessage.value = null
        // Explicit takeover retires the prior grant; old collectors must stop before adoption.
        trackingCoordinator.stopTracking()
        val recoveryEpoch = authorityEpoch
        viewModelScope.launch {
            try {
                var attempt = 1
                var outcome = driverRepository.recoverSession()
                while (!endingSession && recoveryEpoch == authorityEpoch && outcome.isFailure && attempt < attempts && recoveryMayConverge(outcome.exceptionOrNull())) {
                    attempt++
                    outcome = driverRepository.recoverSession()
                }
                if (endingSession || recoveryEpoch != authorityEpoch) return@launch
                outcome.fold(
                    onSuccess = { state ->
                        _driverState.value = state
                        _isBackendAvailable.value = true
                        _backendStatusText.value = "Dispatch Connected — ${state.status.name}"
                        _backendNotice.value = "Driver session recovered. Tracking can resume when location requirements are met."
                        trackingCoordinator.clearRecoveryRequired()
                        if (state.status == DriverStatus.AVAILABLE && trackingCoordinator.canStartTracking(
                                permissionCoordinator.permissionState.value, _locationServiceState.value)) {
                            trackingCoordinator.startTracking(viewModelScope)
                        }
                    },
                    onFailure = { error ->
                        val confirmed = driverRepository.getDriverState().getOrNull()
                        if (endingSession || recoveryEpoch != authorityEpoch) return@fold
                        val authorized = confirmed != null && sessionGrants?.isCurrentGrantAuthorized(confirmed) == true
                        if (endingSession || recoveryEpoch != authorityEpoch) return@fold
                        if (authorized && confirmed != null) {
                            _driverState.value = confirmed
                            trackingCoordinator.clearRecoveryRequired()
                            maybeResumeTracking(confirmed, recoveryEpoch)
                        } else {
                            trackingCoordinator.markRecoveryRequired(
                                "Recovery not confirmed: ${error.message ?: "unknown failure"}.")
                        }
                        _errorMessage.value = error.message ?: "Driver session recovery could not be confirmed."
                    }
                )
            } finally {
                _isMutatingState.value = false
            }
        }
    }


    private fun recoveryMayConverge(error: Throwable?): Boolean {
        val appError = (error as? AppErrorException)?.error
        return when (appError?.retryDirective) {
            RetryDirective.RETRY_SAME_COMMAND,
            RetryDirective.RECONCILE_EXISTING,
            RetryDirective.REFRESH_RESOURCE -> true
            else -> false
        }
    }


    private suspend fun detectRotatedGrant(state: DriverState): Boolean {
        val grants = sessionGrants ?: return false
        val persisted = grants.persistedSessionEpoch() ?: return false
        return state.sessionEpoch > 0 && state.sessionEpoch != persisted
    }


    private fun onGrantRotationDetected() {
        if (trackingCoordinator.trackingState.value is TrackingState.RecoveryRequired) {
            // Already surfaced; a recovery may be in flight or awaited. A
            // persistent mismatch stays user-visible and retriable — no loop.
            return
        }
        trackingCoordinator.markRecoveryRequired(
            "Driver session was rotated on the server. Recovery required before tracking can resume.")
    }


    private suspend fun maybeResumeTracking(state: DriverState, expectedAuthorityEpoch: Long, expectedReadSequence: Long? = null) {
        val current = trackingCoordinator.trackingState.value
        if (current !is TrackingState.Stopped && current !is TrackingState.Error) return
        if (state.status != DriverStatus.AVAILABLE) return
        val grants = sessionGrants ?: return
        // No bound grant: the fresh-client flow requires an explicit recovery
        // first; auto-starting capture without a grant would emit nothing
        // (identity allocation fails closed) and would not resume upload.
        val persisted = grants.persistedSessionEpoch() ?: return
        if (state.sessionEpoch <= 0 || persisted != state.sessionEpoch || persisted in grants.retiredSessionEpochs()) return
        if (!grants.isCurrentGrantAuthorized(state)) return
        if (endingSession || expectedAuthorityEpoch != authorityEpoch) return
        if (expectedReadSequence != null && expectedReadSequence != latestIssuedSequence) return
        if (!trackingCoordinator.canStartTracking(
                permissionCoordinator.permissionState.value, _locationServiceState.value)) return
        trackingCoordinator.startTracking(viewModelScope)
    }

    private fun onTrackingPrerequisitesChanged() {
        stopTrackingIfPrerequisitesLost()
        if (endingSession || _isMutatingState.value || !_isBackendAvailable.value || activeQueries.isNotEmpty()) return
        val state = _driverState.value ?: return
        // Capture before launch: a later read or logout must not lend its
        // generation to an already queued readiness callback.
        val capturedEpoch = authorityEpoch
        val capturedRead = latestIssuedSequence
        viewModelScope.launch {
            try {
                maybeResumeTracking(state, capturedEpoch, capturedRead)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (!endingSession && capturedEpoch == authorityEpoch && capturedRead == latestIssuedSequence) {
                    _errorMessage.value = "Tracking could not resume. Refresh status to retry."
                }
            }
        }
    }

    override fun onCleared() {
        removeInvalidationListener?.invoke()
        super.onCleared()
    }


    private fun endSession() {
        if (authRepository == null) return
        if (logoutInProgress || _sessionEnded.value) return
        endingSession = true
        logoutInProgress = true
        authorityEpoch++
        activeQueries.toList().forEach { it.cancel() }
        activeQueries.clear()
        trackingCoordinator.stopTracking()
        try {
            driverLocationUploader.clearSamples()
        } catch (_: Exception) {
            // User-facing logout must not fail on a best-effort buffer clear.
        }
        _driverState.value = null
        _isBackendAvailable.value = false
        _backendStatusText.value = "Dispatch status unavailable"
        _backendNotice.value =
            "Driver dispatch service is disconnected. Background matching is currently unavailable."
        _errorMessage.value = null
        viewModelScope.launch {
            try {
                authRepository.logout()
                _sessionEnded.value = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep Driver actions fenced until the same auth owner can
                // finish invalidation; a storage failure is not sign-out success.
                _errorMessage.value = "Tracking stopped. Sign-out could not finish. Retry Sign Out."
            } finally {
                logoutInProgress = false
            }
        }
    }
    private fun goOnline() {
        if (_isMutatingState.value || endingSession) return
        val content = uiState.value as? DriverHomeUiState.Content ?: return
        if (!content.canGoOnline) return

        // Authority-attempt invalidation (D-W07-05): every accepted mutation attempt
        // invalidates older reads, including attempts that later fail. Synchronous on the
        // Main thread before suspension so no in-flight query can slip a completion between
        // acceptance and invalidation. In-flight reads are cancelled as a best-effort
        // drain (cooperative reads abort; non-cooperative late results are still
        // discarded by epoch/sequence mismatch) and untracked so a post-mutation
        // foreground resume starts fresh. Cancellation is cleanup/drain only, never
        // authority.
        authorityEpoch++
        activeQueries.toList().forEach { it.cancel() }
        activeQueries.clear()
        _isMutatingState.value = true
        _errorMessage.value = null

        val mutationEpoch = authorityEpoch
        viewModelScope.launch {
            driverRepository.goOnline().fold(
                onSuccess = { state ->
                    if (endingSession || mutationEpoch != authorityEpoch) return@fold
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
                    if (endingSession || mutationEpoch != authorityEpoch) return@fold
                    _isMutatingState.value = false
                    _isBackendAvailable.value = false
                    _errorMessage.value = error.message ?: "Failed to go online: dispatch service is currently unavailable."
                }
            )
        }
    }

    private fun goOffline() {
        if (_isMutatingState.value || endingSession) return
        val content = uiState.value as? DriverHomeUiState.Content ?: return
        if (!content.canGoOffline) return

        // Authority-attempt invalidation (D-W07-05): symmetric to goOnline().
        authorityEpoch++
        activeQueries.toList().forEach { it.cancel() }
        activeQueries.clear()
        _isMutatingState.value = true
        _errorMessage.value = null

        val mutationEpoch = authorityEpoch
        viewModelScope.launch {
            driverRepository.goOffline().fold(
                onSuccess = { state ->
                    if (endingSession || mutationEpoch != authorityEpoch) return@fold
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
                    if (endingSession || mutationEpoch != authorityEpoch) return@fold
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
        if (tracking !is TrackingState.Running && tracking !is TrackingState.Starting) return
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
            permissionCoordinator: PermissionCoordinator = PermissionCoordinator(),
            sessionGrants: DriverSessionGrants? = null,
            authRepository: AuthRepository? = null,
            recoveryAttempts: Int = 2
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return DriverHomeViewModel(
                    driverRepository = driverRepository,
                    driverLocationUploader = driverLocationUploader,
                    trackingCoordinator = trackingCoordinator,
                    permissionCoordinator = permissionCoordinator,
                    sessionGrants = sessionGrants,
                    authRepository = authRepository,
                    recoveryAttempts = recoveryAttempts
                ) as T
            }
        }
    }
}
