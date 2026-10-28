package dev.ridehailing.mobile.presentation.rider.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ridehailing.mobile.domain.auth.AuthRepository
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * State holder and ViewModel for Rider Home shell (D-W03-M01, docs/02 §3.1).
 *
 * Rules:
 * - Observes non-authoritative recovery pointer from [RecoveryPreferencesRepository] (ARCH-RH-006).
 * - Refetches canonical Trip authority from [TripRepository] (RHI-019, RHI-020).
 * - Never claims active trip truth solely from local recovery pointer.
 * - Identity-stale empty results (canonical no-active reply while the marker
 *   was replaced mid-read, CAS refusal) trigger a bounded reconciliation
 *   re-observation instead of converging to an obsolete empty state
 *   (D-W09-S4); the budget is finite and reset only by user refresh.
 * - Sign Out is a presentation entry point only: it delegates to the single
 *   [AuthRepository] owner, which clears the local session, invalidates the
 *   durable Driver lifecycle generation, and clears device-global recovery
 *   hints. The screen navigates to Auth only after that call completes, so a
 *   failed sign-out never looks successful and cannot leak account state.
 * - Free of internal project schedule or milestone copy.
 */
class RiderHomeViewModel(
    private val tripRepository: TripRepository? = null,
    private val recoveryPreferencesRepository: RecoveryPreferencesRepository? = null,
    private val authRepository: AuthRepository? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow<RiderHomeUiState>(RiderHomeUiState.Loading)
    val uiState: StateFlow<RiderHomeUiState> = _uiState.asStateFlow()

    private val _sessionEnded = MutableStateFlow(false)
    /** True only after the auth owner confirmed sign-out; drives Auth navigation. */
    val sessionEnded: StateFlow<Boolean> = _sessionEnded.asStateFlow()

    /**
     * Once sign-out starts, the old account's data must never be re-presented
     * or refreshed, even if the auth call fails. Only another explicit Sign Out
     * may follow, so an incomplete sign-out stays visible and retryable.
     */
    private var endingSession = false
    private var logoutInProgress = false

    /**
     * Monotonic read generation. Every recovery load captures its generation
     * synchronously before launch; stale results are discarded after every
     * suspension point and can neither update the UI nor clear a newer marker.
     */
    private var loadGeneration = 0L

    init {
        loadRiderState()
    }

    fun onAction(action: RiderHomeUiAction) {
        when (action) {
            is RiderHomeUiAction.EndSession -> endSession()
            is RiderHomeUiAction.Refresh -> {
                if (endingSession || logoutInProgress || _sessionEnded.value) return
                loadRiderState()
            }
            is RiderHomeUiAction.DismissError -> {
                if (endingSession || logoutInProgress || _sessionEnded.value) return
                _uiState.value = RiderHomeUiState.Content()
            }
        }
    }

    /**
     * Delegates sign-out to the single auth owner. Local cleanup (session,
     * lifecycle generation, recovery hints) belongs to that owner, so this
     * screen never becomes a second auth authority and never fabricates a
     * token or identity. Navigation is signaled only after the owner returns.
     */
    private fun endSession() {
        if (authRepository == null) return
        if (logoutInProgress || _sessionEnded.value) return
        endingSession = true
        logoutInProgress = true
        // Discard every read captured before the sign-out boundary; a late
        // result may not repaint the old account after session clearing.
        loadGeneration++
        _uiState.value = RiderHomeUiState.Content(isSigningOut = true)
        viewModelScope.launch {
            try {
                authRepository.logout()
                _sessionEnded.value = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _uiState.value = RiderHomeUiState.Content(
                    statusMessage = "Sign-out could not finish. Retry Sign Out."
                )
            } finally {
                logoutInProgress = false
            }
        }
    }

    private fun loadRiderState(remainingReconciliations: Int = MAX_AUTOMATIC_RECONCILIATIONS) {
        val generation = ++loadGeneration
        viewModelScope.launch {
            try {
                if (generation != loadGeneration) return@launch

                _uiState.value = RiderHomeUiState.Loading

                val recoveryTripId = recoveryPreferencesRepository?.activeTripId?.firstOrNull()
                if (generation != loadGeneration) return@launch

                if (tripRepository != null) {
                    // If a trip repository is wired, attempt authoritative refetch
                    val result = tripRepository.getActiveTrip()
                    if (generation != loadGeneration) return@launch

                    if (result.isSuccess) {
                        val tripSnapshot = result.getOrNull()
                        if (tripSnapshot != null) {
                            _uiState.value = RiderHomeUiState.Content(
                                activeTripId = tripSnapshot.tripId,
                                activeTripState = tripSnapshot.state,
                                isCheckingActiveTrip = false
                            )
                        } else {
                            // Server confirmed no active Trip for the identity this read
                            // observed. Clear only the exact recovery identity this read
                            // observed; a newer marker is preserved (atomic CAS).
                            val markerCleared = if (recoveryTripId == null) {
                                recoveryPreferencesRepository?.activeTripId?.firstOrNull() == null
                            } else {
                                recoveryPreferencesRepository.clearActiveTripIdIfMatches(recoveryTripId)
                            }
                            if (generation != loadGeneration) return@launch

                            if (!markerCleared && remainingReconciliations > 0) {
                                // CAS refused: the marker was replaced while this GET was
                                // in flight, so this empty result describes the obsolete
                                // identity. Re-observe under a newer generation within
                                // the remaining bounded budget instead of converging to
                                // an obsolete empty state.
                                loadRiderState(remainingReconciliations - 1)
                                return@launch
                            }
                            if (!markerCleared) {
                                // Reconciliation budget exhausted: hold an honest checking
                                // state for the current marker. No further automatic reads
                                // (an adversarial marker writer must not drive an unbounded
                                // refresh loop); a user refresh resets the budget.
                                val currentMarker =
                                    recoveryPreferencesRepository?.activeTripId?.firstOrNull()
                                if (generation != loadGeneration) return@launch
                                _uiState.value = if (currentMarker != null) {
                                    RiderHomeUiState.Content(
                                        activeTripId = currentMarker,
                                        activeTripState = null,
                                        isCheckingActiveTrip = true,
                                        statusMessage = "Checking ride status with server…"
                                    )
                                } else {
                                    RiderHomeUiState.Content()
                                }
                                return@launch
                            }
                            _uiState.value = RiderHomeUiState.Content(
                                activeTripId = null,
                                activeTripState = null,
                                isCheckingActiveTrip = false
                            )
                        }
                    } else {
                        // Network/auth/UNKNOWN is not proof of Trip termination: retain the
                        // recovery pointer and show an honest checking state.
                        val error = result.exceptionOrNull()
                        if (recoveryTripId != null) {
                            _uiState.value = RiderHomeUiState.Content(
                                activeTripId = recoveryTripId,
                                activeTripState = null,
                                isCheckingActiveTrip = true,
                                statusMessage = "Checking ride status with server…"
                            )
                        } else {
                            _uiState.value = RiderHomeUiState.Content(
                                statusMessage = error?.message
                                    ?: "Unable to synchronize active ride status."
                            )
                        }
                    }
                } else {
                    // Standalone shell scenario: display recovery pointer if present, otherwise clean content
                    _uiState.value = RiderHomeUiState.Content(
                        activeTripId = recoveryTripId,
                        isCheckingActiveTrip = recoveryTripId != null
                    )
                }
            } catch (_: IOException) {
                if (generation == loadGeneration) {
                    _uiState.value = RiderHomeUiState.Error(
                        "Unable to read or update ride recovery information. Refresh to try again."
                    )
                }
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
        private val recoveryPreferencesRepository: RecoveryPreferencesRepository,
        private val authRepository: AuthRepository? = null
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(RiderHomeViewModel::class.java)) {
                "RiderHomeViewModel.Factory can only create RiderHomeViewModel."
            }
            return RiderHomeViewModel(
                tripRepository = tripRepository,
                recoveryPreferencesRepository = recoveryPreferencesRepository,
                authRepository = authRepository
            ) as T
        }
    }

    private companion object {
        /**
         * Automatic reconciliation reads allowed per user-initiated load when a
         * canonical empty result arrives with a replaced recovery marker
         * (D-W09-S4). Bounded so marker churn can never drive an unbounded
         * refresh loop; every user Refresh starts a fresh budget.
         */
        const val MAX_AUTOMATIC_RECONCILIATIONS = 2
    }
}
