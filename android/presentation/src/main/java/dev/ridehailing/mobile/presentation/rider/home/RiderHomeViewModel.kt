package dev.ridehailing.mobile.presentation.rider.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch

/**
 * State holder and ViewModel for Rider Home shell (D-W03-M01, docs/02 §3.1).
 *
 * Rules:
 * - Observes non-authoritative recovery pointer from [RecoveryPreferencesRepository] (ARCH-RH-006).
 * - Refetches canonical Trip authority from [TripRepository] (RHI-019, RHI-020).
 * - Never claims active trip truth solely from local recovery pointer.
 * - Free of internal project schedule or milestone copy.
 */
class RiderHomeViewModel(
    private val tripRepository: TripRepository? = null,
    private val recoveryPreferencesRepository: RecoveryPreferencesRepository? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow<RiderHomeUiState>(RiderHomeUiState.Loading)
    val uiState: StateFlow<RiderHomeUiState> = _uiState.asStateFlow()

    init {
        loadRiderState()
    }

    fun onAction(action: RiderHomeUiAction) {
        when (action) {
            is RiderHomeUiAction.Refresh -> loadRiderState()
            is RiderHomeUiAction.DismissError -> {
                _uiState.value = RiderHomeUiState.Content()
            }
        }
    }

    private fun loadRiderState() {
        viewModelScope.launch {
            _uiState.value = RiderHomeUiState.Loading

            val recoveryTripId = recoveryPreferencesRepository?.activeTripId?.firstOrNull()

            if (tripRepository != null) {
                // If a trip repository is wired, attempt authoritative refetch
                val result = tripRepository.getActiveTrip()
                result.fold(
                    onSuccess = { tripSnapshot ->
                        if (tripSnapshot != null) {
                            _uiState.value = RiderHomeUiState.Content(
                                activeTripId = tripSnapshot.tripId,
                                activeTripState = tripSnapshot.state,
                                isCheckingActiveTrip = false
                            )
                        } else {
                            // Server confirmed no active trip exists; clear stale local recovery pointer
                            if (recoveryTripId != null) {
                                recoveryPreferencesRepository.clearActiveTripId()
                            }
                            _uiState.value = RiderHomeUiState.Content(
                                activeTripId = null,
                                activeTripState = null,
                                isCheckingActiveTrip = false
                            )
                        }
                    },
                    onFailure = { error ->
                        // If network/auth is unavailable, display recovery pointer with checking status if present
                        if (recoveryTripId != null) {
                            _uiState.value = RiderHomeUiState.Content(
                                activeTripId = recoveryTripId,
                                activeTripState = null,
                                isCheckingActiveTrip = true,
                                statusMessage = "Checking ride status with server…"
                            )
                        } else {
                            _uiState.value = RiderHomeUiState.Content(
                                statusMessage = error.message ?: "Unable to synchronize active ride status."
                            )
                        }
                    }
                )
            } else {
                // Standalone shell scenario: display recovery pointer if present, otherwise clean content
                _uiState.value = RiderHomeUiState.Content(
                    activeTripId = recoveryTripId,
                    isCheckingActiveTrip = recoveryTripId != null
                )
            }
        }
    }

    /**
     * Production composition factory for the RiderHome destination.
     * Repositories arrive downward from the application composition root.
     * Nullable constructor defaults remain only as an explicit test/preview
     * seam (same precedent as RiderBookingViewModel / RiderActiveTripViewModel).
     */
    class Factory(
        private val tripRepository: TripRepository,
        private val recoveryPreferencesRepository: RecoveryPreferencesRepository
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(RiderHomeViewModel::class.java)) {
                "RiderHomeViewModel.Factory can only create RiderHomeViewModel."
            }
            return RiderHomeViewModel(
                tripRepository = tripRepository,
                recoveryPreferencesRepository = recoveryPreferencesRepository
            ) as T
        }
    }
}
