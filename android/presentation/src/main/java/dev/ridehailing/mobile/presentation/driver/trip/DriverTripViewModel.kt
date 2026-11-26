package dev.ridehailing.mobile.presentation.driver.trip

import androidx.annotation.VisibleForTesting
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.trip.PaymentReceiptState
import dev.ridehailing.mobile.domain.trip.PickupVerificationState
import dev.ridehailing.mobile.domain.trip.TripEventSource
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.domain.trip.TripStartGuard
import dev.ridehailing.mobile.domain.trip.TripStreamEvent
import dev.ridehailing.mobile.presentation.platform.tracking.DriverTrackingCoordinator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive

/**
 * State holder and ViewModel for Driver Trip execution lifecycle (D-W10-01 through D-W10-10).
 *
 * Rules:
 * - Server authority is final (docs/01 §1.2).
 * - StartRide is guarded by current assignment, payment authorization, and verified pickup challenge (RHI-022).
 * - Duplicate Start / Complete commands are handled idempotently (RHI-004, RHI-006).
 * - UNKNOWN outcomes trigger canonical state reconciliation, never blind re-execution (docs/01 §6.13).
 * - COMPLETED is terminal for physical ride; payment capture settlement cannot roll back completion (RHI-023).
 * - Tracking stays active throughout RESERVED and ON_TRIP, and cleanly halts on OFFLINE (D-W10-09, D-W10-10).
 * - Mutations are protected with synchronous in-flight guards against duplicate/concurrent taps.
 * - Authoritative local tracking state is observed directly without assuming active FGS from Trip status alone.
 * - Pickup challenge verification in production fails closed until W12 server integration.
 */
class DriverTripViewModel(
    val tripId: String,
    driverId: String = "",
    reservationId: String = "",
    private val tripRepository: TripRepository,
    private val driverRepository: DriverRepository? = null,
    private val trackingCoordinator: DriverTrackingCoordinator? = null,
    private val sessionGrants: dev.ridehailing.mobile.domain.driver.DriverSessionGrants? = null
) : ViewModel() {

    var driverId: String = driverId
        private set
    var reservationId: String = reservationId
        private set

    private val _uiState = MutableStateFlow<DriverTripUiState>(DriverTripUiState.Loading)
    val uiState: StateFlow<DriverTripUiState> = _uiState.asStateFlow()

    private var currentPickupVerification: PickupVerificationState = PickupVerificationState.Unverified
    private var verifiedAssignmentContext: VerifiedAssignmentContext? = null
    private var lastKnownSnapshot: TripSnapshot? = null
    private var isMutating: Boolean = false
    @Volatile private var sessionInvalidated = false
    private var removeInvalidationListener: (() -> Unit)? = null

    /** SSE supplement to polling; fixtures/legacy repos keep polling only. */
    private var eventJob: kotlinx.coroutines.Job? = null
    private var eventTripId: String? = null
    private var streamGeneration = 0L

    val canStartTrip: Boolean
        get() {
            if (sessionInvalidated) return false
            val snapshot = lastKnownSnapshot ?: return false
            if (snapshot.state == "RECOVERING" || snapshot.state != "READY_TO_START") return false
            return TripStartGuard.canStart(
                trip = snapshot,
                driverId = driverId,
                reservationId = reservationId,
                pickupVerificationState = currentPickupVerification
            )
        }

    // Rescue authority is stricter than start/complete: it requires the
    // authenticated assignment identity and never derives it from a Trip
    // snapshot. The Driver authority read (session-checked) may supply it.
    private var authenticatedDriverId = driverId
    private var authenticatedReservationId = reservationId

    val canReportUnableToPickup: Boolean
        get() {
            if (sessionInvalidated) return false
            val snapshot = lastKnownSnapshot ?: return false
            if (isMutating) return false
            if (authenticatedDriverId.isBlank() || authenticatedReservationId.isBlank()) return false
            if (snapshot.assignedDriverId != authenticatedDriverId) return false
            if (snapshot.reservationId != authenticatedReservationId) return false
            return snapshot.state == "DRIVER_ACCEPTED" || snapshot.state == "READY_TO_START"
        }

    val canCompleteTrip: Boolean
        get() {
            val snapshot = lastKnownSnapshot ?: return false
            if (isMutating) return false
            if (driverId.isBlank() || reservationId.isBlank()) return false
            if (snapshot.assignedDriverId != driverId) return false
            if (snapshot.reservationId != reservationId) return false
            return snapshot.state == "IN_PROGRESS"
        }

    /**
     * Arrival is allowed only on the exact current pre-start assignment.
     * DRIVER_ARRIVED remains a render-only Accepted(hasArrived=true) state.
     */
    val canMarkArrived: Boolean
        get() {
            if (sessionInvalidated || isMutating) return false
            val snapshot = lastKnownSnapshot ?: return false
            if (driverId.isBlank() || reservationId.isBlank()) return false
            if (snapshot.assignedDriverId != driverId) return false
            if (snapshot.reservationId != reservationId) return false
            return snapshot.state == "DRIVER_ACCEPTED"
        }

    val isUnableConfirmationPending: Boolean
        get() = when (val state = _uiState.value) {
            is DriverTripUiState.Accepted -> state.showUnableConfirmation
            is DriverTripUiState.ReadyToStart -> state.showUnableConfirmation
            else -> false
        }

    init {
        removeInvalidationListener = sessionGrants?.addInvalidationListener {
            sessionInvalidated = true
            currentPickupVerification = PickupVerificationState.Unverified
            lastKnownSnapshot = null
            stopEventStream()
            viewModelScope.coroutineContext.cancelChildren()
            _uiState.value = DriverTripUiState.Error("Session changed. Sign in and refresh your current Trip.")
        }
        loadTrip()
        observeTrackingState()
    }

    private fun observeTrackingState() {
        val coordinator = trackingCoordinator ?: return
        viewModelScope.launch {
            coordinator.trackingState.collect { tracking ->
                val current = _uiState.value
                if (current is DriverTripUiState.InProgress && current.trackingState != tracking) {
                    _uiState.value = current.copy(trackingState = tracking)
                }
            }
        }
    }

    fun onAction(action: DriverTripUiAction) {
        when (action) {
            DriverTripUiAction.StartRide -> startRide()
            DriverTripUiAction.CompleteRide -> completeRide()
            DriverTripUiAction.Refresh -> loadTrip()
            DriverTripUiAction.ReconcileUnknown -> reconcileUnknown()
            is DriverTripUiAction.DriverGoOffline -> driverGoOffline(action.onComplete)
            DriverTripUiAction.RequestUnableToPickup -> requestUnableToPickup()
            DriverTripUiAction.DismissUnableToPickupConfirmation -> dismissUnableToPickupConfirmation()
            DriverTripUiAction.ConfirmUnableToPickup -> confirmUnableToPickup()
            is DriverTripUiAction.AcknowledgeSuperseded -> acknowledgeSuperseded(action.onComplete)
            DriverTripUiAction.ConfirmArrival -> markArrived()
        }
    }

    private suspend fun resolveDriverIdentity(trip: TripSnapshot? = null) {
        if ((driverId.isBlank() || reservationId.isBlank()) && driverRepository != null) {
            val state = driverRepository.getDriverState().getOrNull()
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (state != null) {
                if (driverId.isBlank()) driverId = state.driverId
                if (reservationId.isBlank()) {
                    reservationId = state.currentReservationId ?: trip?.reservationId ?: ""
                }
                // The authority read is the authenticated identity source for
                // rescue; a Trip snapshot never is. Populate it even when a
                // navigation-supplied driverId is already present but the
                // reservation was omitted.
                if (authenticatedDriverId.isBlank()) authenticatedDriverId = state.driverId
                if (authenticatedReservationId.isBlank()) {
                    authenticatedReservationId = state.currentReservationId ?: ""
                }
            }
        }
        if (reservationId.isBlank() && trip != null && (driverId.isBlank() || trip.assignedDriverId == driverId)) {
            if (driverId.isBlank() && trip.assignedDriverId != null) {
                driverId = trip.assignedDriverId ?: ""
            }
            reservationId = trip.reservationId ?: ""
        }
    }

    private fun loadTrip() {
        if (sessionInvalidated || isMutating) return
        isMutating = true
        _uiState.value = DriverTripUiState.Loading
        viewModelScope.launch {
            try {
                resolveDriverIdentity()
                tripRepository.getDriverTripById(tripId).also { kotlinx.coroutines.currentCoroutineContext().ensureActive() }.fold(
                    onSuccess = { snapshot ->
                        if (snapshot == null) {
                            stopEventStream()
                            _uiState.value = DriverTripUiState.Error("Active trip not found on dispatch authority.")
                        } else {
                            resolveDriverIdentity(snapshot)
                            lastKnownSnapshot = snapshot
                            mapSnapshotToUiState(snapshot)
                        }
                    },
                    onFailure = { error ->
                        _uiState.value = DriverTripUiState.Error(error.message ?: "Failed to load trip state.",
                            lastKnownTrip = lastKnownSnapshot?.let { DriverTripUiState.ActiveDriverTripInfo.fromDomain(it) })
                    }
                )
            } finally {
                isMutating = false
            }
        }
    }

    fun startRide() {
        val snapshot = lastKnownSnapshot ?: return
        if (isMutating || !canStartTrip) return
        isMutating = true

        val challengeId = (currentPickupVerification as? PickupVerificationState.Verified)?.challengeId
        _uiState.value = DriverTripUiState.Starting(
            trip = DriverTripUiState.ActiveDriverTripInfo.fromDomain(snapshot),
            pickupVerificationState = currentPickupVerification
        )

        viewModelScope.launch {
            try {
                tripRepository.startTrip(
                    tripId = tripId,
                    expectedVersion = snapshot.statusVersion,
                    driverId = driverId,
                    reservationId = reservationId,
                    pickupChallengeId = challengeId
                ).also { kotlinx.coroutines.currentCoroutineContext().ensureActive() }.fold(
                    onSuccess = { updated ->
                        lastKnownSnapshot = updated
                        mapSnapshotToUiState(updated)
                    },
                    onFailure = { error ->
                        handleMutationFailure(error, pendingAction = "START")
                    }
                )
            } finally {
                isMutating = false
            }
        }
    }

    /**
     * Canonical arrival command. It never starts the ride and never mutates
     * Driver status; a typed failure is reconciled through the existing
     * UnknownOutcome/Conflict/Error paths.
     */
    fun markArrived() {
        val snapshot = lastKnownSnapshot ?: return
        if (!canMarkArrived) return
        isMutating = true
        val current = _uiState.value as? DriverTripUiState.Accepted
        if (current != null) {
            _uiState.value = current.copy(isArriving = true)
        }

        viewModelScope.launch {
            try {
                tripRepository.arriveAtPickup(
                    tripId = tripId,
                    expectedVersion = snapshot.statusVersion,
                    driverId = driverId,
                    reservationId = reservationId
                ).also { kotlinx.coroutines.currentCoroutineContext().ensureActive() }.fold(
                    onSuccess = { updated ->
                        lastKnownSnapshot = updated
                        mapSnapshotToUiState(updated)
                    },
                    onFailure = { error ->
                        handleMutationFailure(error, pendingAction = "ARRIVED")
                    }
                )
            } finally {
                isMutating = false
            }
        }
    }

    fun completeRide() {
        val snapshot = lastKnownSnapshot ?: return
        if (sessionInvalidated || !canCompleteTrip) return
        isMutating = true

        _uiState.value = DriverTripUiState.Completing(
            trip = DriverTripUiState.ActiveDriverTripInfo.fromDomain(snapshot)
        )

        viewModelScope.launch {
            try {
                tripRepository.completeTrip(
                    tripId = tripId,
                    expectedVersion = snapshot.statusVersion,
                    driverId = driverId,
                    reservationId = reservationId
                ).also { kotlinx.coroutines.currentCoroutineContext().ensureActive() }.fold(
                    onSuccess = { updated ->
                        lastKnownSnapshot = updated
                        mapSnapshotToUiState(updated)
                    },
                    onFailure = { error ->
                        handleMutationFailure(error, pendingAction = "COMPLETE")
                    }
                )
            } finally {
                isMutating = false
            }
        }
    }

    private fun reconcileUnknown() {
        if (sessionInvalidated || isMutating) return
        val pendingAction = (_uiState.value as? DriverTripUiState.UnknownOutcome)?.pendingAction
        isMutating = true
        _uiState.value = DriverTripUiState.Loading
        viewModelScope.launch {
            try {
                if (pendingAction == "GO_OFFLINE") {
                    val driverResult = driverRepository?.getDriverState()
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    if (driverResult == null) {
                        _uiState.value = DriverTripUiState.Error("Driver authority is unavailable.")
                        return@launch
                    }
                    val error = driverResult.exceptionOrNull()
                    if (error != null) {
                        handleMutationFailure(error, pendingAction = "GO_OFFLINE")
                        return@launch
                    }
                }
                resolveDriverIdentity()
                // Reconcile by reading canonical state, NEVER by blindly re-issuing mutations (docs/01 §6.13)
                tripRepository.getDriverTripById(tripId).also { kotlinx.coroutines.currentCoroutineContext().ensureActive() }.fold(
                    onSuccess = { snapshot ->
                        if (snapshot != null) {
                            resolveDriverIdentity(snapshot)
                            lastKnownSnapshot = snapshot
                            mapSnapshotToUiState(snapshot)
                        } else {
                            stopEventStream()
                            _uiState.value = DriverTripUiState.Error("Failed to reconcile trip with dispatch authority.")
                        }
                    },
                    onFailure = { error ->
                        _uiState.value = DriverTripUiState.Error("Reconciliation failed: ${error.message}")
                    }
                )
            } finally {
                isMutating = false
            }
        }
    }

    private fun requestUnableToPickup() {
        if (!canReportUnableToPickup) return
        when (val current = _uiState.value) {
            is DriverTripUiState.Accepted -> _uiState.value = current.copy(showUnableConfirmation = true)
            is DriverTripUiState.ReadyToStart -> _uiState.value = current.copy(showUnableConfirmation = true)
            else -> Unit
        }
    }

    private fun dismissUnableToPickupConfirmation() {
        when (val current = _uiState.value) {
            is DriverTripUiState.Accepted -> _uiState.value = current.copy(showUnableConfirmation = false)
            is DriverTripUiState.ReadyToStart -> _uiState.value = current.copy(showUnableConfirmation = false)
            else -> Unit
        }
    }

    fun confirmUnableToPickup() {
        val snapshot = lastKnownSnapshot ?: return
        if (isMutating || !canReportUnableToPickup || !isUnableConfirmationPending) return
        isMutating = true

        // D-W11-06: Invalidate old local pickup verification context immediately
        currentPickupVerification = PickupVerificationState.Unverified

        val currentTripInfo = DriverTripUiState.ActiveDriverTripInfo.fromDomain(snapshot)
        _uiState.value = DriverTripUiState.ReportingUnableToPickup(currentTripInfo)

        viewModelScope.launch {
            try {
                tripRepository.reportUnableToPickup(
                    tripId = tripId,
                    expectedVersion = snapshot.statusVersion,
                    driverId = authenticatedDriverId,
                    reservationId = authenticatedReservationId,
                    matchingRound = snapshot.matchingRound
                ).fold(
                    onSuccess = { updated ->
                        lastKnownSnapshot = updated
                        mapSnapshotToUiState(updated)
                    },
                    onFailure = { error ->
                        handleMutationFailure(error, pendingAction = "REPORT_UNABLE_TO_PICKUP")
                    }
                )
            } finally {
                isMutating = false
            }
        }
    }

    private fun acknowledgeSuperseded(onComplete: () -> Unit) {
        if (isMutating) return
        isMutating = true
        // Returning to the dashboard after a superseded assignment must not
        // force the Driver offline: the Driver may still be eligible for a new
        // ride. Stop the old trip's location tracking and navigate only.
        trackingCoordinator?.stopTracking()
        isMutating = false
        onComplete()
    }

    /**
     * Strictly quarantined test seam for simulating verified pickup in test/debug fixtures.
     * In production, pickup verification fails closed until W12 server challenge integration.
     */
    @VisibleForTesting(otherwise = VisibleForTesting.NONE)
    fun setPickupVerificationForTesting(state: PickupVerificationState) {
        currentPickupVerification = state
        verifiedAssignmentContext = if (state is PickupVerificationState.Verified) {
            lastKnownSnapshot?.let { VerifiedAssignmentContext(it.reservationId, it.matchingRound) }
        } else {
            null
        }
        val snapshot = lastKnownSnapshot
        if (snapshot != null) {
            mapSnapshotToUiState(snapshot)
        }
    }

    fun driverGoOffline(onComplete: () -> Unit = {}) {
        if (sessionInvalidated || isMutating) return
        isMutating = true
        // Synchronously stop tracking to prevent leaking FGS/location updates during navigation
        trackingCoordinator?.stopTracking()
        viewModelScope.launch {
            try {
                val repository = driverRepository
                if (repository == null) {
                    _uiState.value = DriverTripUiState.Error("Driver authority is unavailable.")
                    return@launch
                }
                repository.goOffline().also { kotlinx.coroutines.currentCoroutineContext().ensureActive() }.fold(
                    onSuccess = { state ->
                        if (state.status == DriverStatus.OFFLINE) {
                            onComplete()
                        } else {
                            _uiState.value = DriverTripUiState.Error("Driver is still active. Refresh its status.")
                        }
                    },
                    onFailure = { error -> handleMutationFailure(error, pendingAction = "GO_OFFLINE") }
                )
            } finally {
                isMutating = false
            }
        }
    }

    private fun handleMutationFailure(error: Throwable, pendingAction: String) {
        val lastTrip = lastKnownSnapshot?.let { DriverTripUiState.ActiveDriverTripInfo.fromDomain(it) }
        val appError = (error as? AppErrorException)?.error
        when (appError) {
            is AppError.UnknownOutcome -> {
                _uiState.value = DriverTripUiState.UnknownOutcome(
                    message = appError.message,
                    pendingAction = pendingAction,
                    lastKnownTrip = lastTrip
                )
            }
            is AppError.Conflict -> {
                _uiState.value = DriverTripUiState.Conflict(
                    message = appError.message,
                    lastKnownTrip = lastTrip
                )
            }
            else -> {
                _uiState.value = DriverTripUiState.Error(
                    message = error.message ?: "Operation failed. Please try again.", lastKnownTrip = lastTrip
                )
            }
        }
    }

    private fun mapSnapshotToUiState(snapshot: TripSnapshot) {
        // A verified challenge is bound to the assignment it verified; a new
        // reservation or matching round supersedes it (RHI-029, RHI-030).
        if (currentPickupVerification.isVerified) {
            val context = verifiedAssignmentContext
            if (context == null ||
                context.reservationId != snapshot.reservationId ||
                context.matchingRound != snapshot.matchingRound
            ) {
                currentPickupVerification = PickupVerificationState.Unverified
                verifiedAssignmentContext = null
            }
        }
        val info = DriverTripUiState.ActiveDriverTripInfo.fromDomain(snapshot)
        when (snapshot.state) {
            "DRIVER_ACCEPTED" -> {
                if (snapshot.assignedDriverId != null && snapshot.assignedDriverId != driverId) {
                    currentPickupVerification = PickupVerificationState.Unverified
                    _uiState.value = DriverTripUiState.Superseded(
                        trip = info,
                        reason = "Another driver has been assigned to this trip."
                    )
                } else {
                    _uiState.value = DriverTripUiState.Accepted(
                        trip = info,
                        pickupVerificationState = currentPickupVerification
                    )
                }
            }
            "DRIVER_ARRIVED" -> {
                if (snapshot.assignedDriverId != null && snapshot.assignedDriverId != driverId) {
                    currentPickupVerification = PickupVerificationState.Unverified
                    _uiState.value = DriverTripUiState.Superseded(
                        trip = info,
                        reason = "Another driver has been assigned to this trip."
                    )
                } else {
                    _uiState.value = DriverTripUiState.Accepted(
                        trip = info,
                        pickupVerificationState = currentPickupVerification,
                        hasArrived = true
                    )
                }
            }
            "READY_TO_START" -> {
                if (snapshot.assignedDriverId != null && snapshot.assignedDriverId != driverId) {
                    currentPickupVerification = PickupVerificationState.Unverified
                    _uiState.value = DriverTripUiState.Superseded(
                        trip = info,
                        reason = "Another driver has been assigned to this trip."
                    )
                } else {
                    _uiState.value = DriverTripUiState.ReadyToStart(
                        trip = info,
                        pickupVerificationState = currentPickupVerification
                    )
                }
            }
            "IN_PROGRESS" -> {
                if (snapshot.assignedDriverId != null && snapshot.assignedDriverId != driverId) {
                    currentPickupVerification = PickupVerificationState.Unverified
                    _uiState.value = DriverTripUiState.Superseded(
                        trip = info,
                        reason = "Another driver has started this trip."
                    )
                } else {
                    val tracking = trackingCoordinator?.trackingState?.value ?: TrackingState.Stopped
                    _uiState.value = DriverTripUiState.InProgress(
                        trip = info,
                        driverStatus = DriverStatus.ON_TRIP,
                        trackingState = tracking
                    )
                }
            }
            "COMPLETED" -> {
                if (snapshot.assignedDriverId != null && snapshot.assignedDriverId != driverId) {
                    currentPickupVerification = PickupVerificationState.Unverified
                    _uiState.value = DriverTripUiState.Superseded(
                        trip = info,
                        reason = "Another driver completed this trip."
                    )
                } else {
                    // Render only the server-owned safe Payment projection.
                    val paymentState: PaymentReceiptState = snapshot.paymentReceiptState
                    _uiState.value = DriverTripUiState.Completed(
                        trip = info,
                        paymentState = paymentState,
                        rideCompletionText = "Trip complete",
                        paymentStatusText = when (paymentState) {
                            is PaymentReceiptState.Captured -> "Payment captured"
                            is PaymentReceiptState.PendingCapture -> "Payment pending"
                            is PaymentReceiptState.PendingReview -> "Payment pending/review"
                            else -> "Payment unavailable"
                        }
                    )
                }
            }
            "RECOVERING" -> {
                // Ride Rescue active: current assignment released (D-W11-04, D-W11-06)
                currentPickupVerification = PickupVerificationState.Unverified
                _uiState.value = DriverTripUiState.Superseded(
                    trip = info,
                    reason = "Ride entered recovery. You are no longer assigned to this trip.",
                    recovering = true
                )
            }
            "CANCELLED" -> {
                currentPickupVerification = PickupVerificationState.Unverified
                _uiState.value = DriverTripUiState.Conflict(
                    message = "Trip has been cancelled.",
                    lastKnownTrip = info
                )
            }
            else -> {
                _uiState.value = DriverTripUiState.Conflict(
                    message = "Trip entered state '${snapshot.state}'.",
                    lastKnownTrip = info
                )
            }
        }
        if (snapshot.state in EVENT_TERMINAL_STATES || snapshot.state == "RECOVERING" ||
            _uiState.value is DriverTripUiState.Superseded) {
            stopEventStream()
        } else {
            ensureEventStream(snapshot)
        }
    }

    private fun ensureEventStream(snapshot: TripSnapshot) {
        if (snapshot.state in EVENT_TERMINAL_STATES || snapshot.state == "RECOVERING") {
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
            while (isActive && generation == streamGeneration && !sessionInvalidated) {
                try {
                    source.events(tripId, asDriver = true).collect { event ->
                        if (!isActive || generation != streamGeneration) return@collect
                        when (event) {
                            TripStreamEvent.Heartbeat -> backoffMs = INITIAL_EVENT_BACKOFF_MS
                            is TripStreamEvent.Snapshot -> {
                                backoffMs = INITIAL_EVENT_BACKOFF_MS
                                applyStreamSnapshot(event.snapshot, generation)
                            }
                        }
                    }
                    break
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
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
        if (sessionInvalidated || isMutating) return
        lastKnownSnapshot = snapshot
        mapSnapshotToUiState(snapshot)
    }

    private fun stopEventStream() {
        streamGeneration++
        eventJob?.cancel()
        eventJob = null
        eventTripId = null
    }

    override fun onCleared() {
        removeInvalidationListener?.invoke()
        stopEventStream()
        super.onCleared()
        val current = _uiState.value
        if (current is DriverTripUiState.Superseded || current is DriverTripUiState.Completed) {
            trackingCoordinator?.stopTracking()
        }
    }

    private data class VerifiedAssignmentContext(
        val reservationId: String?,
        val matchingRound: Int
    )

    companion object {
        private const val INITIAL_EVENT_BACKOFF_MS = 1_000L
        private const val MAX_EVENT_BACKOFF_MS = 15_000L
        private val EVENT_TERMINAL_STATES = setOf("COMPLETED", "CANCELLED", "MATCH_FAILED")

        fun provideFactory(
            tripId: String,
            tripRepository: TripRepository,
            driverId: String = "",
            reservationId: String = "",
            driverRepository: DriverRepository? = null,
            trackingCoordinator: DriverTrackingCoordinator? = null,
            sessionGrants: dev.ridehailing.mobile.domain.driver.DriverSessionGrants? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return DriverTripViewModel(
                    tripId = tripId,
                    driverId = driverId,
                    reservationId = reservationId,
                    tripRepository = tripRepository,
                    driverRepository = driverRepository,
                    trackingCoordinator = trackingCoordinator,
                    sessionGrants = sessionGrants
                ) as T
            }
        }
    }
}
