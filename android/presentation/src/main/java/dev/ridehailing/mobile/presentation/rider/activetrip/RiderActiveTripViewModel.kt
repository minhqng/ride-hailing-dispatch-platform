package dev.ridehailing.mobile.presentation.rider.activetrip

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch

/**
 * State holder for the Rider active-trip experience
 * (A-W05-M01/M02, docs/05A §9.2, docs/01 §6.16, RHI-019/RHI-020).
 *
 * Flow:
 * ```
 * enter with tripId (route arg or activeTripId marker)
 *   → fetch canonical Trip by ID (GET /rides/{tripId})
 *   → map TripSnapshot to RiderActiveTripUiState
 *   → render
 * ```
 * When no marker is known, the existing active-trip lookup (GET
 * /rides/active) is preserved as fallback. When the marker is stale but the
 * server holds another active Trip, the marker is reconciled to the canonical
 * Trip (never to a fabricated one).
 *
 * Rules:
 * - Server authority only: no optimistic local lifecycle transitions, no
 *   locally authorized Driver assignment or Payment success.
 * - Refresh preserves the last known committed assignment; network failure
 *   never converts an active Trip into COMPLETED or CANCELLED.
 * - Delayed older responses (lower statusVersion for the same Trip) never
 *   overwrite a newer confirmed snapshot.
 * - A terminal snapshot readback clears the recovery marker under the
 *   established verified rule (server-confirmed end of the active Trip).
 * - The recovery marker is never cleared merely because a request timed out,
 *   and a missing active lookup never marks a known TripId terminal without
 *   the by-ID readback.
 * - This ViewModel never issues CreateRide (no new Trip to refresh the UI).
 */
class RiderActiveTripViewModel(
    private val tripId: String,
    private val tripRepository: TripRepository? = null,
    private val recoveryPreferencesRepository: RecoveryPreferencesRepository? = null
) : ViewModel() {

    private val _uiState =
        MutableStateFlow<RiderActiveTripUiState>(RiderActiveTripUiState.Loading)
    val uiState: StateFlow<RiderActiveTripUiState> = _uiState.asStateFlow()

    private var lastSeenTripId: String? = null
    private var lastSeenVersion: Long = Long.MIN_VALUE
    private var refreshInFlight = false

    /**
     * Monotonic load generation (L-01 repair). Overlapping loads are possible
     * because [refreshInFlight] is set inside the launched coroutine: two
     * rapid refreshes can both launch before either observes the flag. A
     * stale load's failure must never overlay a newer authoritative result,
     * so failures apply only when their generation is still current.
     * Successes keep their existing version guard in [acceptSnapshot].
     */
    private var loadGeneration = 0L

    init {
        loadActiveTrip(preserveLastKnown = null)
    }

    /**
     * Production composition factory for the RiderTrip destination.
     * The instance is bound to one canonical [tripId] at navigation time;
     * repositories arrive downward from the application composition root.
     * The nullable constructor defaults remain only as an explicit
     * test/preview seam (same precedent as RiderBookingViewModel).
     */
    class Factory(
        private val tripId: String,
        private val tripRepository: TripRepository,
        private val recoveryPreferencesRepository: RecoveryPreferencesRepository
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(RiderActiveTripViewModel::class.java)) {
                "RiderActiveTripViewModel.Factory can only create RiderActiveTripViewModel."
            }
            return RiderActiveTripViewModel(
                tripId = tripId,
                tripRepository = tripRepository,
                recoveryPreferencesRepository = recoveryPreferencesRepository
            ) as T
        }
    }

    fun onAction(action: RiderActiveTripUiAction) {
        when (action) {
            is RiderActiveTripUiAction.Refresh -> refresh()
            is RiderActiveTripUiAction.DismissError -> dismissTransientError()
        }
    }

    private fun lastKnownCanonical(): RiderActiveTripUiState.Canonical? =
        when (val state = _uiState.value) {
            is RiderActiveTripUiState.Canonical -> state
            is RiderActiveTripUiState.Refreshing -> state.lastKnown
            is RiderActiveTripUiState.NetworkUnavailable -> state.lastKnown
            is RiderActiveTripUiState.UnknownOutcome -> state.lastKnown
            is RiderActiveTripUiState.Inconsistent -> state.lastKnown
            else -> null
        }

    private fun refresh() {
        if (refreshInFlight) return
        val lastKnown = lastKnownCanonical()
        if (lastKnown != null) {
            _uiState.value = RiderActiveTripUiState.Refreshing(lastKnown)
        } else if (_uiState.value !is RiderActiveTripUiState.Loading) {
            _uiState.value = RiderActiveTripUiState.Loading
        }
        loadActiveTrip(preserveLastKnown = lastKnown)
    }

    private fun dismissTransientError() {
        val lastKnown = lastKnownCanonical()
        if (lastKnown != null) {
            _uiState.value = lastKnown
        }
    }

    private fun loadActiveTrip(preserveLastKnown: RiderActiveTripUiState.Canonical?) {
        val repository = tripRepository
        if (repository == null) {
            // Standalone shell: no authority reachable; keep honest loading
            // instead of fabricating a Trip.
            return
        }
        val generation = ++loadGeneration
        viewModelScope.launch {
            refreshInFlight = true
            try {
                val markerTripId = recoveryPreferencesRepository?.activeTripId?.firstOrNull()
                val requestedTripId = markerTripId ?: tripId.ifBlank { null }

                val byIdSnapshot = if (requestedTripId != null) {
                    repository.getTripById(requestedTripId).getOrElse { throwable ->
                        applyFailure(throwable, preserveLastKnown, requestedTripId, generation)
                        return@launch
                    }
                } else {
                    null
                }

                if (byIdSnapshot != null) {
                    if (!acceptSnapshot(byIdSnapshot)) revertStaleRefresh()
                    return@launch
                }

                // No snapshot for the known marker: fall back to the canonical
                // active lookup before concluding anything (a known TripId is
                // never marked terminal solely because active lookup is empty).
                val activeSnapshot = repository.getActiveTrip().getOrElse { throwable ->
                    applyFailure(throwable, preserveLastKnown, requestedTripId, generation)
                    return@launch
                }

                if (activeSnapshot != null) {
                    if (requestedTripId != null && activeSnapshot.tripId != requestedTripId) {
                        // Stale marker: reconcile to the server-confirmed active Trip.
                        try {
                            recoveryPreferencesRepository?.setActiveTripId(activeSnapshot.tripId)
                        } catch (_: Exception) {
                        }
                    }
                    if (!acceptSnapshot(activeSnapshot)) revertStaleRefresh()
                } else {
                    // Server confirms no active Trip for this Rider: clear the
                    // stale marker under the established verified rule.
                    if (requestedTripId != null) {
                        try {
                            recoveryPreferencesRepository?.clearActiveTripId()
                        } catch (_: Exception) {
                        }
                    }
                    _uiState.value = RiderActiveTripUiState.TripNotFound(
                        message = "No active ride found. It may have finished, " +
                            "been cancelled, or belong to another session.",
                        knownTripId = requestedTripId
                    )
                }
            } finally {
                refreshInFlight = false
            }
        }
    }

    /**
     * Drops a stale refresh back to the last confirmed snapshot so the UI
     * never lingers on a spinner after a delayed older response is discarded.
     */
    private fun revertStaleRefresh() {
        val state = _uiState.value
        if (state is RiderActiveTripUiState.Refreshing) {
            _uiState.value = state.lastKnown
        }
    }

    /**
     * Applies a canonical snapshot unless it is stale relative to the newest
     * confirmed snapshot for the same Trip. Returns whether the UI advanced.
     */
    private suspend fun acceptSnapshot(snapshot: TripSnapshot): Boolean {
        val sameTrip = snapshot.tripId == lastSeenTripId
        if (sameTrip && snapshot.statusVersion < lastSeenVersion) {
            // Delayed older response: never regress a newer confirmed Trip.
            return false
        }
        lastSeenTripId = snapshot.tripId
        lastSeenVersion =
            if (sameTrip) maxOf(lastSeenVersion, snapshot.statusVersion)
            else snapshot.statusVersion
        val mapped = RiderActiveTripMapper.map(snapshot)
        _uiState.value = mapped
        if (mapped is RiderActiveTripUiState.Canonical && mapped.isTerminal()) {
            // Server-confirmed end of the active Trip: clear the recovery
            // marker under the established verified rule.
            try {
                recoveryPreferencesRepository?.clearActiveTripId()
            } catch (_: Exception) {
            }
        }
        return true
    }

    private fun applyFailure(
        throwable: Throwable,
        preserveLastKnown: RiderActiveTripUiState.Canonical?,
        requestedTripId: String?,
        generation: Long
    ) {
        if (generation != loadGeneration) {
            // A newer load has since started: this stale failure must not
            // overlay its authoritative result.
            return
        }
        val lastKnown = preserveLastKnown ?: lastKnownCanonicalForFailure()
        val error = (throwable as? AppErrorException)?.error
        _uiState.value = when (error) {
            is AppError.Auth, is AppError.Permission ->
                RiderActiveTripUiState.Unauthorized(
                    message = error.message
                )
            is AppError.NetworkUnavailable ->
                RiderActiveTripUiState.NetworkUnavailable(
                    message = error.message,
                    lastKnown = lastKnown
                )
            is AppError.UnknownOutcome, is AppError.Transient ->
                RiderActiveTripUiState.UnknownOutcome(
                    message = error.message,
                    lastKnown = lastKnown
                )
            is AppError.Terminal ->
                RiderActiveTripUiState.TripNotFound(
                    message = error.message,
                    knownTripId = requestedTripId
                )
            is AppError.Conflict, is AppError.Validation, null ->
                RiderActiveTripUiState.Inconsistent(
                    message = error?.message
                        ?: "Unable to load the current ride status.",
                    lastKnown = lastKnown
                )
        }
    }

    private fun lastKnownCanonicalForFailure(): RiderActiveTripUiState.Canonical? =
        when (val state = _uiState.value) {
            is RiderActiveTripUiState.Canonical -> state
            is RiderActiveTripUiState.Refreshing -> state.lastKnown
            is RiderActiveTripUiState.NetworkUnavailable -> state.lastKnown
            is RiderActiveTripUiState.UnknownOutcome -> state.lastKnown
            is RiderActiveTripUiState.Inconsistent -> state.lastKnown
            else -> null
        }

    private fun RiderActiveTripUiState.Canonical.isTerminal(): Boolean =
        this is RiderActiveTripUiState.Completed ||
            this is RiderActiveTripUiState.Cancelled ||
            this is RiderActiveTripUiState.MatchFailed
}
