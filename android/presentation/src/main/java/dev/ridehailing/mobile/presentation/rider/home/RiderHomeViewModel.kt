package dev.ridehailing.mobile.presentation.rider.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ridehailing.mobile.domain.auth.AuthRepository
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.ScheduledRideRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.presentation.rider.booking.RiderBookingInput
import dev.ridehailing.mobile.presentation.rider.booking.location.RiderDeviceLocationException
import dev.ridehailing.mobile.presentation.rider.booking.location.RiderDeviceLocationFailure
import dev.ridehailing.mobile.presentation.rider.booking.location.RiderDeviceLocationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * State holder for Rider Home.
 *
 * - Observes the non-authoritative recovery pointer from [RecoveryPreferencesRepository] and
 *   refetches the canonical Trip from [TripRepository]; the pointer alone never proves an
 *   active trip.
 * - An identity-stale empty result (the marker was replaced mid-read, or the CAS was refused)
 *   triggers a bounded re-observation; every explicit or automatic refresh starts a fresh budget.
 * - Sign Out only delegates to [AuthRepository], which clears the session, the durable Driver
 *   lifecycle generation and the recovery hints. The screen navigates to Auth after that call
 *   completes, so a failed sign-out never looks successful.
 */
class RiderHomeViewModel(
    private val tripRepository: TripRepository? = null,
    private val recoveryPreferencesRepository: RecoveryPreferencesRepository? = null,
    private val authRepository: AuthRepository? = null,
    private val scheduledRideRepository: ScheduledRideRepository? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow<RiderHomeUiState>(RiderHomeUiState.Loading)
    val uiState: StateFlow<RiderHomeUiState> = _uiState.asStateFlow()

    private val _sessionEnded = MutableStateFlow(false)
    /** True only after the auth owner confirmed sign-out; drives Auth navigation. */
    val sessionEnded: StateFlow<Boolean> = _sessionEnded.asStateFlow()

    /**
     * Real device-fix state for the Home map hero. Independent of Trip recovery; a failed fix
     * never falls back to a demo coordinate.
     */
    private val _locationState =
        MutableStateFlow<RiderHomeLocationState>(RiderHomeLocationState.Idle)
    val locationState: StateFlow<RiderHomeLocationState> = _locationState.asStateFlow()

    /** Server-owned PENDING scheduled rides; independent of active-trip state. */
    private val _scheduledState = MutableStateFlow(RiderHomeScheduledUiState())
    val scheduledState: StateFlow<RiderHomeScheduledUiState> = _scheduledState.asStateFlow()
    private var scheduledGeneration = 0L
    private var scheduledLoadInFlight = false

    private var locationProvider: RiderDeviceLocationProvider? = null
    private var locationGeneration = 0L

    /** Real reverse-geocode seam; null in standalone tests unless attached. */
    private var placeLabelProvider: RiderHomePlaceLabelProvider? = null

    /** Canonical tier selection, preserved across content refreshes. */
    private var selectedServiceTier: String = RiderBookingInput.MOTORBIKE

    /** True only while an explicit recenter is waiting for its real fix. */
    private var recenterRequested = false

    /** Monotonic per explicit recenter, so every real confirmation can show. */
    private var recenterToken = 0L

    /**
     * Once sign-out starts, the old account's data is never re-presented or refreshed, even if
     * the auth call fails; only another explicit Sign Out may follow.
     */
    private var endingSession = false
    private var logoutInProgress = false

    /**
     * Monotonic read generation, captured before launch. Stale results are discarded after every
     * suspension point and can neither update the UI nor clear a newer marker.
     */
    private var loadGeneration = 0L

    /**
     * True while a canonical load is unsettled. Automatic refreshes skip instead of stacking a
     * second read; an explicit retry starts a fresh generation.
     */
    private var loadInFlight = false

    init {
        loadRiderState()
        loadScheduledRides()
    }

    /** Binds the Android location adapter; tests inject a fake. */
    fun attachDeviceLocationProvider(provider: RiderDeviceLocationProvider) {
        locationProvider = provider
    }

    /** Binds the reverse geocoder for the location pill; no label is fabricated when it fails. */
    fun attachPlaceLabelProvider(provider: RiderHomePlaceLabelProvider) {
        placeLabelProvider = provider
    }

    fun onAction(action: RiderHomeUiAction) {
        when (action) {
            is RiderHomeUiAction.RefreshLocation -> {
                recenterRequested = false
                refreshLocation()
            }
            is RiderHomeUiAction.RecenterLocation -> {
                if (endingSession || logoutInProgress || _sessionEnded.value) return
                recenterRequested = true
                refreshLocation()
            }
            is RiderHomeUiAction.SelectServiceTier -> selectServiceTier(action.tier)
            is RiderHomeUiAction.EndSession -> endSession()
            is RiderHomeUiAction.Refresh -> {
                if (endingSession || logoutInProgress || _sessionEnded.value) return
                loadRiderState()
                loadScheduledRides()
            }
            is RiderHomeUiAction.AutoRefresh -> {
                if (endingSession || logoutInProgress || _sessionEnded.value) return
                if (loadInFlight) return
                loadRiderState(automatic = true)
                loadScheduledRides()
            }
            is RiderHomeUiAction.RefreshScheduledRides -> {
                if (endingSession || logoutInProgress || _sessionEnded.value) return
                loadScheduledRides()
            }
            is RiderHomeUiAction.CancelScheduledRide ->
                cancelScheduledRide(action.scheduledRideId)
            is RiderHomeUiAction.DismissError -> {
                if (endingSession || logoutInProgress || _sessionEnded.value) return
                _uiState.value = RiderHomeUiState.Content(
                    selectedServiceTier = selectedServiceTier
                )
            }
        }
    }

    private fun selectServiceTier(tier: String) {
        if (endingSession || logoutInProgress || _sessionEnded.value) return
        if (tier !in RiderBookingInput.serviceTiers) return
        selectedServiceTier = tier
        val content = _uiState.value as? RiderHomeUiState.Content ?: return
        _uiState.value = content.copy(selectedServiceTier = tier)
    }

    /**
     * Reads one real fix. A new generation fences late results, and the last real fix stays on
     * screen while a refresh is in flight.
     */
    private fun refreshLocation() {
        val provider = locationProvider ?: return
        val generation = ++locationGeneration
        if (_locationState.value !is RiderHomeLocationState.Available) {
            _locationState.value = RiderHomeLocationState.Locating
        }
        viewModelScope.launch {
            val result = try {
                provider.currentLocation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            }
            if (generation != locationGeneration) return@launch

            val fix = result.getOrNull()
            if (fix != null && fix.isValid) {
                val point = GeoPoint(latitude = fix.latitude, longitude = fix.longitude)
                val recentered = recenterRequested
                recenterRequested = false
                if (recentered) recenterToken += 1
                _locationState.value = RiderHomeLocationState.Available(
                    point = point,
                    isRecentered = recentered,
                    recenterToken = if (recentered) recenterToken else 0L
                )
                val label = try {
                    // A numeric-only geocode result has no usable text and never reaches the pill.
                    placeLabelProvider?.labelFor(point)?.getOrNull()?.text
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                } ?: return@launch
                if (generation != locationGeneration) return@launch
                val current = _locationState.value as? RiderHomeLocationState.Available
                    ?: return@launch
                if (current.point == point) {
                    _locationState.value = current.copy(label = label)
                }
                return@launch
            }

            recenterRequested = false
            _locationState.value = when {
                fix != null -> RiderHomeLocationState.Unavailable(
                    "Vị trí nhận được không hợp lệ. Vui lòng thử lại."
                )
                (result.exceptionOrNull() as? RiderDeviceLocationException)?.reason ==
                    RiderDeviceLocationFailure.PermissionDenied ->
                    RiderHomeLocationState.PermissionDenied(
                        "Cần quyền vị trí để hiển thị bản đồ quanh bạn."
                    )
                else -> RiderHomeLocationState.Unavailable(
                    "Chưa lấy được vị trí hiện tại. Vui lòng thử lại."
                )
            }
        }
    }

    /**
     * Delegates sign-out to the auth owner, which performs all local cleanup. Navigation is
     * signaled only after the owner returns.
     */
    private fun endSession() {
        if (authRepository == null) return
        if (logoutInProgress || _sessionEnded.value) return
        endingSession = true
        logoutInProgress = true
        // Discard reads captured before the sign-out boundary.
        loadGeneration++
        scheduledGeneration++
        scheduledLoadInFlight = false
        _scheduledState.value = RiderHomeScheduledUiState()
        _uiState.value = RiderHomeUiState.Content(
            isSigningOut = true,
            selectedServiceTier = selectedServiceTier
        )
        viewModelScope.launch {
            try {
                authRepository.logout()
                _sessionEnded.value = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _uiState.value = RiderHomeUiState.Content(
                    statusMessage = "Không thể đăng xuất. Vui lòng thử lại.",
                    selectedServiceTier = selectedServiceTier
                )
            } finally {
                logoutInProgress = false
            }
        }
    }

    /**
     * Reads the scheduled-ride list on the existing Home refresh. A failure stays inline in the
     * card and never replaces active-trip content.
     */
    private fun loadScheduledRides() {
        val repository = scheduledRideRepository ?: return
        if (scheduledLoadInFlight) return
        val generation = ++scheduledGeneration
        scheduledLoadInFlight = true
        _scheduledState.value = _scheduledState.value.copy(
            isLoading = _scheduledState.value.rides.isEmpty(),
            errorMessage = null
        )
        viewModelScope.launch {
            try {
                val result = try {
                    repository.listScheduledRides()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Result.failure(error)
                }
                if (generation != scheduledGeneration) return@launch
                result.fold(
                    onSuccess = { rides ->
                        _scheduledState.value = RiderHomeScheduledUiState(rides = rides)
                    },
                    onFailure = { error ->
                        _scheduledState.value = _scheduledState.value.copy(
                            isLoading = false,
                            errorMessage = error.message
                                ?: "Không thể tải chuyến đã lên lịch."
                        )
                    }
                )
            } finally {
                if (generation == scheduledGeneration) scheduledLoadInFlight = false
            }
        }
    }

    private fun cancelScheduledRide(scheduledRideId: String) {
        if (endingSession || logoutInProgress || _sessionEnded.value) return
        val repository = scheduledRideRepository ?: return
        if (_scheduledState.value.cancellingRideId != null) return
        _scheduledState.value = _scheduledState.value.copy(
            cancellingRideId = scheduledRideId,
            errorMessage = null
        )
        viewModelScope.launch {
            val result = try {
                repository.cancelScheduledRide(scheduledRideId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            }
            result.fold(
                onSuccess = {
                    _scheduledState.value = _scheduledState.value.copy(
                        cancellingRideId = null
                    )
                    loadScheduledRides()
                },
                onFailure = { error ->
                    _scheduledState.value = _scheduledState.value.copy(
                        cancellingRideId = null,
                        errorMessage = error.message
                            ?: "Không thể huỷ chuyến đã lên lịch."
                    )
                }
            )
        }
    }

    private fun loadRiderState(
        remainingReconciliations: Int = MAX_AUTOMATIC_RECONCILIATIONS,
        automatic: Boolean = false
    ) {
        val generation = ++loadGeneration
        loadInFlight = true
        viewModelScope.launch {
            try {
                if (generation != loadGeneration) return@launch

                // An automatic tick keeps the settled screen; only a first read or an explicit
                // retry shows the full-page loading state.
                if (!automatic) {
                    _uiState.value = RiderHomeUiState.Loading
                }

                val recoveryTripId = recoveryPreferencesRepository?.activeTripId?.firstOrNull()
                if (generation != loadGeneration) return@launch

                if (tripRepository != null) {
                    // With a trip repository wired, refetch the canonical Trip.
                    val result = tripRepository.getActiveTrip()
                    if (generation != loadGeneration) return@launch

                    if (result.isSuccess) {
                        val tripSnapshot = result.getOrNull()
                        if (tripSnapshot != null) {
                            _uiState.value = RiderHomeUiState.Content(
                                activeTripId = tripSnapshot.tripId,
                                activeTripState = tripSnapshot.state,
                                isCheckingActiveTrip = false,
                                selectedServiceTier = selectedServiceTier
                            )
                        } else {
                            // Server confirmed no active Trip: clear only the recovery identity this read
                            // observed, so a newer marker survives (atomic CAS).
                            val markerCleared = if (recoveryTripId == null) {
                                recoveryPreferencesRepository?.activeTripId?.firstOrNull() == null
                            } else {
                                recoveryPreferencesRepository.clearActiveTripIdIfMatches(recoveryTripId)
                            }
                            if (generation != loadGeneration) return@launch

                            if (!markerCleared && remainingReconciliations > 0) {
                                // CAS refused: the marker changed during the GET, so this empty result is
                                // obsolete. Re-observe within the remaining budget.
                                loadRiderState(
                                    remainingReconciliations = remainingReconciliations - 1,
                                    automatic = automatic
                                )
                                return@launch
                            }
                            if (!markerCleared) {
                                // Budget exhausted: hold an honest checking state with no further automatic reads
                                // (marker churn must not drive an unbounded loop); a user refresh resets it.
                                val currentMarker =
                                    recoveryPreferencesRepository?.activeTripId?.firstOrNull()
                                if (generation != loadGeneration) return@launch
                                _uiState.value = if (currentMarker != null) {
                                    RiderHomeUiState.Content(
                                        activeTripId = currentMarker,
                                        activeTripState = null,
                                        isCheckingActiveTrip = true,
                                        statusMessage = "Đang kết nối để kiểm tra chuyến đi…",
                                        selectedServiceTier = selectedServiceTier
                                    )
                                } else {
                                    RiderHomeUiState.Content(
                                        selectedServiceTier = selectedServiceTier
                                    )
                                }
                                return@launch
                            }
                            _uiState.value = RiderHomeUiState.Content(
                                activeTripId = null,
                                activeTripState = null,
                                isCheckingActiveTrip = false,
                                selectedServiceTier = selectedServiceTier
                            )
                        }
                    } else {
                        // A silent tick keeps the last confirmed state and retries on the next tick.
                        if (automatic) return@launch
                        // Network/auth/unknown errors do not prove Trip termination: keep the pointer
                        // and show a checking state.
                        val error = result.exceptionOrNull()
                        if (recoveryTripId != null) {
                            _uiState.value = RiderHomeUiState.Content(
                                activeTripId = recoveryTripId,
                                activeTripState = null,
                                isCheckingActiveTrip = true,
                                statusMessage = "Đang kết nối để kiểm tra chuyến đi…",
                                selectedServiceTier = selectedServiceTier
                            )
                        } else {
                            _uiState.value = RiderHomeUiState.Content(
                                statusMessage = error?.message
                                    ?: "Không thể cập nhật trạng thái chuyến đi.",
                                selectedServiceTier = selectedServiceTier
                            )
                        }
                    }
                } else {
                    // Standalone shell: show the recovery pointer if present.
                    _uiState.value = RiderHomeUiState.Content(
                        activeTripId = recoveryTripId,
                        isCheckingActiveTrip = recoveryTripId != null,
                        selectedServiceTier = selectedServiceTier
                    )
                }
            } catch (_: IOException) {
                // An automatic tick must not replace settled content with an error screen.
                if (generation == loadGeneration && !automatic) {
                    _uiState.value = RiderHomeUiState.Error(
                        "Không thể đọc thông tin chuyến đi. Làm mới để thử lại."
                    )
                }
            } finally {
                if (generation == loadGeneration) {
                    loadInFlight = false
                }
            }
        }
    }

    /**
     * Production composition factory for the RiderHome destination; repositories come from the
     * application root.
     */
    class Factory(
        private val tripRepository: TripRepository,
        private val recoveryPreferencesRepository: RecoveryPreferencesRepository,
        private val authRepository: AuthRepository? = null,
        private val scheduledRideRepository: ScheduledRideRepository? = null
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(RiderHomeViewModel::class.java)) {
                "RiderHomeViewModel.Factory can only create RiderHomeViewModel."
            }
            return RiderHomeViewModel(
                tripRepository = tripRepository,
                recoveryPreferencesRepository = recoveryPreferencesRepository,
                authRepository = authRepository,
                scheduledRideRepository = scheduledRideRepository
            ) as T
        }
    }

    private companion object {
        /**
         * Automatic reconciliation reads allowed per user-initiated load when a canonical empty
         * result arrives with a replaced marker. Bounded so marker churn cannot loop forever.
         */
        const val MAX_AUTOMATIC_RECONCILIATIONS = 2
    }
}
