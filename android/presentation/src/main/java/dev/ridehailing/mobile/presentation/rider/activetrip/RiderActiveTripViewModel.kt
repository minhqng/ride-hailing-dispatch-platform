package dev.ridehailing.mobile.presentation.rider.activetrip

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.TripEventSource
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.domain.trip.TripStreamEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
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
    private val recoveryPreferencesRepository: RecoveryPreferencesRepository? = null,
    private val nowEpochMillis: () -> Long = { System.currentTimeMillis() }
) : ViewModel() {

    private val _uiState =
        MutableStateFlow<RiderActiveTripUiState>(RiderActiveTripUiState.Loading)
    val uiState: StateFlow<RiderActiveTripUiState> = _uiState.asStateFlow()

    private var lastSeenTripId: String? = null
    private var lastSeenVersion: Long = Long.MIN_VALUE
    private var refreshInFlight = false

    /**
     * Monotonic load generation (F-01 repair). Every load captures its
     * generation synchronously before launch; a stale load must never mutate
     * UI, lastKnown snapshot, recovery marker, loading flags, terminal
     * cleanup, not-found resolution or error presentation after a newer
     * authoritative result has been accepted. Successes are fenced by both
     * generation and same-Trip statusVersion; failures are fenced by
     * generation. Request identity (TripId) is fenced by generation: a high
     * version from Trip X never replaces Trip Y from a newer generation.
     * Intentional reconciliation (server-confirmed active Trip replacing an
     * obsolete marker) is preserved, but only for the current generation.
     */
    private var loadGeneration = 0L

    /**
     * Current-assignment identity that owns the in-memory PIN. A round,
     * Driver, reservation or challenge change immediately detaches the old
     * PIN before the new challenge read completes. The PIN is never persisted.
     */
    private var pickupPinKey: PickupPinKey? = null
    private var pickupPinRequestGeneration = 0L
    private var pickupPinJob: Job? = null

    /**
     * SSE snapshot subscription. It is a supplement to the existing polling:
     * a transport failure reconnects with bounded exponential backoff, while
     * Poll/refresh remains the fallback and remains untouched.
     */
    private var eventJob: Job? = null
    private var eventTripId: String? = null
    private var streamGeneration = 0L

    private data class PickupPinKey(
        val tripId: String,
        val matchingRound: Int,
        val assignedDriverId: String,
        val reservationId: String,
        val pickupChallengeId: String?
    )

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
            RiderActiveTripUiAction.RequestCancel -> {
                val current = _uiState.value as? RiderActiveTripUiState.Canonical
                if (current is RiderActiveTripUiState.Matching || current is RiderActiveTripUiState.Assigned ||
                    current is RiderActiveTripUiState.Accepted || current is RiderActiveTripUiState.ReadyToStart) {
                    ++loadGeneration
                    refreshInFlight = false
                    _uiState.value = RiderActiveTripUiState.CancelConfirm(current!!)
                }
            }
            RiderActiveTripUiAction.ConfirmCancel -> cancel()
            RiderActiveTripUiAction.DismissCancel -> {
                val current = _uiState.value as? RiderActiveTripUiState.CancelConfirm
                if (current != null) _uiState.value = current.lastKnown
            }
            RiderActiveTripUiAction.Poll -> {
                val current = _uiState.value as? RiderActiveTripUiState.Canonical
                if (!refreshInFlight && current != null && !current.isTerminal()) loadActiveTrip(current)
            }
            is RiderActiveTripUiAction.ResourceInvalidated -> {
                if (action.tripId == lastKnownCanonical()?.trip?.tripId) refresh()
            }
            is RiderActiveTripUiAction.Refresh -> refresh()
            is RiderActiveTripUiAction.DismissError -> dismissTransientError()
        }
    }

    private fun lastKnownCanonical(): RiderActiveTripUiState.Canonical? =
        when (val state = _uiState.value) {
            is RiderActiveTripUiState.CancelConflict -> state.lastKnown
            is RiderActiveTripUiState.CancelConfirm -> state.lastKnown
            is RiderActiveTripUiState.Cancelling -> state.lastKnown
            is RiderActiveTripUiState.Canonical -> state
            is RiderActiveTripUiState.Refreshing -> state.lastKnown
            is RiderActiveTripUiState.NetworkUnavailable -> state.lastKnown
            is RiderActiveTripUiState.UnknownOutcome -> state.lastKnown
            is RiderActiveTripUiState.Inconsistent -> state.lastKnown
            else -> null
        }

    private fun cancel() {
        val confirmed = _uiState.value as? RiderActiveTripUiState.CancelConfirm ?: return
        val repository = tripRepository ?: return
        val generation = ++loadGeneration
        _uiState.value = RiderActiveTripUiState.Cancelling(confirmed.lastKnown)
        viewModelScope.launch {
            val result = repository.cancelTrip(confirmed.lastKnown.trip.tripId,
                confirmed.lastKnown.trip.statusVersion)
            if (generation != loadGeneration) return@launch
            val snapshot = result.getOrNull()
            if (snapshot != null && snapshot.tripId == confirmed.lastKnown.trip.tripId) {
                if (!acceptSnapshot(snapshot, generation)) {
                    _uiState.value = RiderActiveTripUiState.UnknownOutcome(
                        "Cancellation is not confirmed. Check this ride again.", confirmed.lastKnown)
                }
            } else {
                // Refetch the exact resource after UNKNOWN or conflict. Never call
                // CreateRide and never treat an empty active lookup as cancellation.
                val canonical = repository.getTripById(confirmed.lastKnown.trip.tripId)
                if (generation != loadGeneration) return@launch
                val refreshed = canonical.getOrNull()
                val readError = (canonical.exceptionOrNull() as? AppErrorException)?.error
                if (readError is AppError.Auth || readError is AppError.Permission) {
                    applyFailure(canonical.exceptionOrNull()!!, null, confirmed.lastKnown.trip.tripId, generation)
                    return@launch
                }
                if (refreshed != null && refreshed.tripId == confirmed.lastKnown.trip.tripId &&
                    acceptSnapshot(refreshed, generation)) {
                    val current = _uiState.value as? RiderActiveTripUiState.Canonical
                    val commandError = (result.exceptionOrNull() as? AppErrorException)?.error
                    if (commandError is AppError.Conflict && current != null && !current.isTerminal())
                        _uiState.value = RiderActiveTripUiState.CancelConflict(current)
                    return@launch
                }
                _uiState.value = RiderActiveTripUiState.UnknownOutcome(
                    "Cancellation is not confirmed. Check this ride again.", confirmed.lastKnown)
            }
        }
    }

    private fun refresh() {
        if (_uiState.value is RiderActiveTripUiState.Cancelling) return
        val lastKnown = lastKnownCanonical()
        if (lastKnown != null) {
            _uiState.value = RiderActiveTripUiState.Refreshing(lastKnown)
        } else if (_uiState.value !is RiderActiveTripUiState.Loading) {
            _uiState.value = RiderActiveTripUiState.Loading
        }
        loadActiveTrip(preserveLastKnown = lastKnown, refreshPickupPin = true)
    }

    private fun dismissTransientError() {
        val lastKnown = lastKnownCanonical()
        if (lastKnown != null) {
            _uiState.value = lastKnown
        }
    }

    private fun loadActiveTrip(
        preserveLastKnown: RiderActiveTripUiState.Canonical?,
        refreshPickupPin: Boolean = false
    ) {
        val repository = tripRepository
        if (repository == null) {
            // Standalone shell: no authority reachable; keep honest loading
            // instead of fabricating a Trip.
            return
        }
        val generation = ++loadGeneration
        refreshInFlight = true
        viewModelScope.launch {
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
                if (generation != loadGeneration) return@launch

                if (byIdSnapshot != null) {
                    if (!acceptSnapshot(byIdSnapshot, generation, refreshPickupPin)) {
                        if (generation == loadGeneration) revertStaleRefresh()
                    }
                    return@launch
                }

                // No snapshot for the known marker: fall back to the canonical
                // active lookup before concluding anything (a known TripId is
                // never marked terminal solely because active lookup is empty).
                val activeSnapshot = repository.getActiveTrip().getOrElse { throwable ->
                    applyFailure(throwable, preserveLastKnown, requestedTripId, generation)
                    return@launch
                }
                if (generation != loadGeneration) return@launch

                if (activeSnapshot != null) {
                    if (requestedTripId != null && activeSnapshot.tripId != requestedTripId) {
                        // Stale marker: reconcile to the server-confirmed active Trip,
                        // but only for the current generation.
                        if (generation == loadGeneration) {
                            try {
                                recoveryPreferencesRepository?.setActiveTripId(activeSnapshot.tripId)
                            } catch (_: Exception) {
                            }
                        }
                    }
                    if (generation != loadGeneration) return@launch
                    if (!acceptSnapshot(activeSnapshot, generation, refreshPickupPin)) {
                        if (generation == loadGeneration) revertStaleRefresh()
                    }
                } else {
                    // Server confirms no active Trip for this Rider: clear the
                    // stale marker under the established verified rule, but
                    // only when still current.
                    if (generation != loadGeneration) return@launch
                    if (requestedTripId != null) {
                        try {
                            recoveryPreferencesRepository?.clearActiveTripId()
                        } catch (_: Exception) {
                        }
                    }
                    if (generation != loadGeneration) return@launch
                    _uiState.value = RiderActiveTripUiState.TripNotFound(
                        message = "No active ride found. It may have finished, " +
                            "been cancelled, or belong to another session.",
                        knownTripId = requestedTripId
                    )
                    stopEventStream()
                }
            } finally {
                if (generation == loadGeneration) {
                    refreshInFlight = false
                }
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
     * confirmed snapshot for the same Trip, or its generation is superseded.
     * A high version from Trip X never replaces Trip Y from a newer
     * generation. Returns whether the UI advanced.
     */
    private suspend fun acceptSnapshot(
        snapshot: TripSnapshot,
        generation: Long,
        refreshPickupPin: Boolean = false
    ): Boolean {
        if (generation != loadGeneration) {
            return false
        }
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
        if (generation != loadGeneration) {
            return false
        }
        publishWithPickupPin(mapped, snapshot, refreshPickupPin)
        if (mapped is RiderActiveTripUiState.Canonical && mapped.isTerminal()) {
            // Server-confirmed end of the active Trip: clear the recovery
            // marker under the established verified rule, only when current.
            stopEventStream()
            if (generation != loadGeneration) {
                return true
            }
            try {
                recoveryPreferencesRepository?.clearActiveTripId()
            } catch (_: Exception) {
            }
        } else {
            ensureEventStream(snapshot)
        }
        return true
    }

    /**
     * Publishes the mapped canonical state together with the PIN state that
     * belongs to exactly this assignment identity.
     *
     * - A changed matching round, Driver, reservation or challenge ID drops the
     *   old clear PIN immediately and shows Loading until the new read lands.
     * - RECOVERING and terminal states structurally carry no PIN and cancel any
     *   in-flight read, so old assignment UI can never revive.
     * - A successful PIN is reused across polls; a manual refresh forces a new
     *   authenticated read. An unavailable result is not retried on every poll,
     *   only on manual refresh or assignment change.
     */
    private fun publishWithPickupPin(
        mapped: RiderActiveTripUiState,
        snapshot: TripSnapshot,
        refreshPickupPin: Boolean
    ) {
        val eligible = mapped is RiderActiveTripUiState.Accepted ||
            mapped is RiderActiveTripUiState.ReadyToStart
        val driverId = snapshot.assignedDriverId
        val reservationId = snapshot.reservationId
        if (!eligible || driverId.isNullOrBlank() || reservationId.isNullOrBlank()) {
            pickupPinJob?.cancel()
            pickupPinRequestGeneration++
            pickupPinKey = null
            _uiState.value = mapped
            return
        }

        val key = PickupPinKey(
            tripId = snapshot.tripId,
            matchingRound = snapshot.matchingRound,
            assignedDriverId = driverId,
            reservationId = reservationId,
            pickupChallengeId = snapshot.pickupChallengeId
        )
        val previousPin = (_uiState.value as? RiderActiveTripUiState.Canonical)
            ?.pickupPinOrNull()
        val keyChanged = key != pickupPinKey
        val previousExpired = previousPin is PickupPinUiState.Pin && isExpired(previousPin)
        // A retained Pin is reused across polls; Loading means a prior read was
        // abandoned by an observation state and must be retried rather than
        // leaving the card spinning forever. Unavailable only retries on manual
        // refresh or assignment change, never on every poll.
        val needsFetch = keyChanged || previousPin == null ||
            previousPin == PickupPinUiState.Loading || previousExpired || refreshPickupPin
        val pinState = if (needsFetch) PickupPinUiState.Loading else previousPin

        pickupPinKey = key
        _uiState.value = when (mapped) {
            is RiderActiveTripUiState.Accepted -> mapped.copy(pickupPin = pinState)
            is RiderActiveTripUiState.ReadyToStart -> mapped.copy(pickupPin = pinState)
            else -> mapped
        }
        if (needsFetch) fetchPickupPin(snapshot.tripId, key)
    }

    private fun fetchPickupPin(tripId: String, key: PickupPinKey) {
        val repository = tripRepository ?: return
        val requestGeneration = ++pickupPinRequestGeneration
        pickupPinJob?.cancel()
        pickupPinJob = viewModelScope.launch {
            val result = try {
                repository.getPickupChallenge(tripId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (requestGeneration != pickupPinRequestGeneration || key != pickupPinKey) {
                return@launch
            }
            val challenge = result?.getOrNull()
            val next = if (challenge != null &&
                challenge.isUsableState &&
                challenge.hasCanonicalPinShape &&
                !challenge.isExpiredAt(nowEpochMillis())
            ) {
                PickupPinUiState.Pin(pin = challenge.pin, expiresAt = challenge.expiresAt)
            } else {
                PickupPinUiState.Unavailable
            }
            val current = _uiState.value
            _uiState.value = when {
                current is RiderActiveTripUiState.Accepted && key.matches(current.trip) ->
                    current.copy(pickupPin = next)
                current is RiderActiveTripUiState.ReadyToStart && key.matches(current.trip) ->
                    current.copy(pickupPin = next)
                else -> current
            }
        }
    }

    /**
     * Subscribes to the canonical snapshot stream for one active backend Trip.
     * Fixture/legacy repositories do not implement [TripEventSource], so the
     * previous polling-only behavior is preserved. Reconnect uses bounded
     * exponential backoff; a terminal snapshot cancels the stream.
     */
    private fun ensureEventStream(snapshot: TripSnapshot) {
        if (snapshot.state in TERMINAL_STATES) {
            stopEventStream()
            return
        }
        val source = tripRepository as? TripEventSource ?: return
        if (eventJob?.isActive == true && eventTripId == snapshot.tripId) return
        stopEventStream()
        val tripId = snapshot.tripId
        val generation = ++streamGeneration
        eventTripId = tripId
        eventJob = viewModelScope.launch {
            var backoffMs = INITIAL_EVENT_BACKOFF_MS
            while (isActive && generation == streamGeneration) {
                try {
                    source.events(tripId, asDriver = false).collect { event ->
                        if (!isActive || generation != streamGeneration) return@collect
                        when (event) {
                            TripStreamEvent.Heartbeat -> backoffMs = INITIAL_EVENT_BACKOFF_MS
                            is TripStreamEvent.Snapshot -> {
                                backoffMs = INITIAL_EVENT_BACKOFF_MS
                                applyStreamSnapshot(event.snapshot, generation)
                            }
                        }
                    }
                    // Normal stream end: server terminal state or a 10-minute
                    // server bound. Polling remains authoritative; do not spin.
                    break
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(MAX_EVENT_BACKOFF_MS)
                }
            }
        }
    }

    private suspend fun applyStreamSnapshot(snapshot: TripSnapshot, generation: Long) {
        if (generation != streamGeneration || snapshot.tripId != eventTripId) return
        // StatusVersion fencing inside acceptSnapshot protects against an
        // event older than a completed poll/manual refresh.
        acceptSnapshot(snapshot, loadGeneration)
        if (snapshot.state in TERMINAL_STATES) stopEventStream()
    }

    private fun stopEventStream() {
        streamGeneration++
        eventJob?.cancel()
        eventJob = null
        eventTripId = null
    }

    private fun isExpired(pin: PickupPinUiState.Pin): Boolean = try {
        java.time.OffsetDateTime.parse(pin.expiresAt).toInstant().toEpochMilli() <= nowEpochMillis()
    } catch (_: java.time.DateTimeException) {
        true
    }

    private fun PickupPinKey.matches(trip: RiderActiveTripUiState.ActiveTripInfo): Boolean =
        tripId == trip.tripId &&
            matchingRound == trip.matchingRound &&
            assignedDriverId == trip.assignedDriverId &&
            reservationId == trip.reservationId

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
        if (error is AppError.Auth || error is AppError.Permission || error is AppError.Terminal) {
            stopEventStream()
        }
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
            is RiderActiveTripUiState.CancelConflict -> state.lastKnown
            is RiderActiveTripUiState.CancelConfirm -> state.lastKnown
            is RiderActiveTripUiState.Cancelling -> state.lastKnown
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

    override fun onCleared() {
        stopEventStream()
        super.onCleared()
    }

    private companion object {
        const val INITIAL_EVENT_BACKOFF_MS = 1_000L
        const val MAX_EVENT_BACKOFF_MS = 15_000L
        val TERMINAL_STATES = setOf("COMPLETED", "CANCELLED", "MATCH_FAILED")
    }
}
