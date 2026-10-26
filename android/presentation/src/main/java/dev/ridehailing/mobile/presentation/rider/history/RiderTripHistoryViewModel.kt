package dev.ridehailing.mobile.presentation.rider.history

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
import java.io.IOException

/**
 * State holder for the read-only Rider trip-activity/history shell
 * (D-W09-06, D-W09-07).
 *
 * Canonical sources actually available: the per-Trip read (terminal Trips
 * remain readable) and the active-Trip lookup. There is no backend history
 * endpoint, so the shell presents exactly the Trips those contracts confirm
 * and states that limitation honestly; it never fabricates a list, a payment
 * success, or a receipt.
 *
 * Flow:
 * ```
 * recovery pointer (hint only)
 *   → canonical GET /rides/{tripId}   (pointer trip, terminal-readable)
 *   → canonical GET /rides/active     (fallback/current ride)
 *   → server-derived Content/Empty; failures → honest Error (pointer kept)
 * ```
 *
 * Rules:
 * - Server authority only: the pointer never contributes Trip data and never
 *   authorizes anything (RHI-019/RHI-020).
 * - A server-confirmed stale or vanished pointer is cleared only through the
 *   atomic compare-and-clear of the exact observed identity; UNKNOWN keeps it.
 * - Generation-fenced: a superseded load can neither render, clear a marker,
 *   nor race a newer refresh.
 * - Never issues CreateRide or CancelRide.
 */
class RiderTripHistoryViewModel(
    private val tripRepository: TripRepository? = null,
    private val recoveryPreferencesRepository: RecoveryPreferencesRepository? = null
) : ViewModel() {

    private val _uiState =
        MutableStateFlow<RiderTripHistoryUiState>(RiderTripHistoryUiState.Loading)
    val uiState: StateFlow<RiderTripHistoryUiState> = _uiState.asStateFlow()

    private var loadGeneration = 0L

    init {
        load()
    }

    fun onAction(action: RiderTripHistoryUiAction) {
        when (action) {
            RiderTripHistoryUiAction.Refresh -> load()
        }
    }

    private fun load() {
        val generation = ++loadGeneration
        viewModelScope.launch {
            try {
                if (generation != loadGeneration) return@launch

                val repository = tripRepository
                if (repository == null) {
                    // Standalone shell: no canonical authority reachable; honest
                    // empty presentation, never a fabricated history.
                    _uiState.value = RiderTripHistoryUiState.Empty(
                        message = "Trip activity is unavailable in this environment."
                    )
                    return@launch
                }
                _uiState.value = RiderTripHistoryUiState.Loading

                val marker = recoveryPreferencesRepository?.activeTripId?.firstOrNull()
                if (generation != loadGeneration) return@launch

                val confirmed = mutableListOf<TripHistoryItem>()
                var pointerConfirmed = false

                if (marker != null) {
                    val byId = repository.getTripById(marker)
                    if (generation != loadGeneration) return@launch
                    val byIdSnapshot = byId.getOrNull()
                    if (byId.isFailure) {
                        // UNKNOWN on the pointer trip: fail honest, keep the pointer.
                        _uiState.value = RiderTripHistoryUiState.Error(
                            byId.exceptionOrNull()?.message ?: "Unable to load trip activity."
                        )
                        return@launch
                    }
                    if (byIdSnapshot != null) {
                        confirmed += RiderTripHistoryMapper.map(byIdSnapshot)
                        pointerConfirmed = true
                    }
                }

                val liveRideConfirmed = pointerConfirmed &&
                    confirmed.single().stateIsTerminal.not()
                if (liveRideConfirmed) {
                    // The pointer is the canonically confirmed live ride; no
                    // second read is needed.
                    _uiState.value = RiderTripHistoryUiState.Content(
                        trips = confirmed,
                        notice = HISTORY_LIMIT_NOTICE
                    )
                    return@launch
                }

                val active = repository.getActiveTrip()
                if (generation != loadGeneration) return@launch
                val activeSnapshot = active.getOrNull()
                if (active.isFailure && confirmed.isEmpty()) {
                    _uiState.value = RiderTripHistoryUiState.Error(
                        active.exceptionOrNull()?.message ?: "Unable to load trip activity."
                    )
                    return@launch
                }
                if (activeSnapshot != null) {
                    if (confirmed.none { it.tripId == activeSnapshot.tripId }) {
                        confirmed += RiderTripHistoryMapper.map(activeSnapshot)
                    }
                    if (marker != null && !pointerConfirmed) {
                        // The pointer trip no longer reads back (missing or
                        // foreign) while another ride is live: the pointer is
                        // stale. Clear only the exact observed identity.
                        recoveryPreferencesRepository.clearActiveTripIdIfMatches(marker)
                        if (generation != loadGeneration) return@launch
                    }
                } else if (marker != null && !pointerConfirmed) {
                    // Both canonical reads confirm nothing exists for this
                    // account: clear the exact observed pointer (CAS refusal
                    // preserves a newer identity).
                    recoveryPreferencesRepository.clearActiveTripIdIfMatches(marker)
                    if (generation != loadGeneration) return@launch
                }
                _uiState.value = if (confirmed.isEmpty()) {
                    RiderTripHistoryUiState.Empty(
                        message = "No rides are available for this account yet."
                    )
                } else {
                    RiderTripHistoryUiState.Content(
                        trips = confirmed,
                        notice = HISTORY_LIMIT_NOTICE
                    )
                }
            } catch (_: IOException) {
                if (generation == loadGeneration) {
                    _uiState.value = RiderTripHistoryUiState.Error(
                        "Unable to read or update ride recovery information. Refresh to try again."
                    )
                }
            }
        }
    }

    /**
     * Production composition factory for the RiderTripHistory destination.
     * Repositories arrive downward from the application composition root.
     * Nullable constructor defaults remain only as an explicit test/preview
     * seam (same precedent as RiderHomeViewModel).
     */
    class Factory(
        private val tripRepository: TripRepository,
        private val recoveryPreferencesRepository: RecoveryPreferencesRepository
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(RiderTripHistoryViewModel::class.java)) {
                "RiderTripHistoryViewModel.Factory can only create RiderTripHistoryViewModel."
            }
            return RiderTripHistoryViewModel(
                tripRepository = tripRepository,
                recoveryPreferencesRepository = recoveryPreferencesRepository
            ) as T
        }
    }

    private companion object {
        const val HISTORY_LIMIT_NOTICE =
            "Until the ride history service is connected, this view shows the " +
                "rides the server can confirm for this account."
    }
}
