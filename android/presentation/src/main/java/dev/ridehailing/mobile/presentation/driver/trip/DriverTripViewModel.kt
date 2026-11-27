package dev.ridehailing.mobile.presentation.driver.trip

import androidx.annotation.VisibleForTesting
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ridehailing.mobile.domain.chat.ChatRepository
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.PaymentReceiptState
import dev.ridehailing.mobile.domain.trip.PickupVerificationError
import dev.ridehailing.mobile.domain.trip.PickupVerificationException
import dev.ridehailing.mobile.domain.trip.PickupVerificationState
import dev.ridehailing.mobile.domain.trip.RouteRepository
import dev.ridehailing.mobile.domain.trip.TripEventSource
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.domain.trip.TripStartGuard
import dev.ridehailing.mobile.domain.trip.TripStreamEvent
import dev.ridehailing.mobile.presentation.platform.tracking.DriverTrackingCoordinator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import java.time.OffsetDateTime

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
 * - Pickup verification is server-authoritative through the W12 verify endpoint; the PIN is
 *   transient UI memory and is never persisted, logged or put in navigation arguments.
 */
class DriverTripViewModel(
    val tripId: String,
    driverId: String = "",
    reservationId: String = "",
    private val tripRepository: TripRepository,
    private val driverRepository: DriverRepository? = null,
    private val trackingCoordinator: DriverTrackingCoordinator? = null,
    private val sessionGrants: dev.ridehailing.mobile.domain.driver.DriverSessionGrants? = null,
    private val chatRepository: ChatRepository? = null,
    private val routeRepository: RouteRepository? = null
) : ViewModel() {

    var driverId: String = driverId
        private set
    var reservationId: String = reservationId
        private set

    private val _uiState = MutableStateFlow<DriverTripUiState>(DriverTripUiState.Loading)
    val uiState: StateFlow<DriverTripUiState> = _uiState.asStateFlow()

    /** Server-derived unread count for the Trip chat button badge. */
    private val _chatUnreadCount = MutableStateFlow(0)
    val chatUnreadCount: StateFlow<Int> = _chatUnreadCount.asStateFlow()

    private var chatUnreadInFlight = false

    private var currentPickupVerification: PickupVerificationState = PickupVerificationState.Unverified
    private var verifiedAssignmentContext: VerifiedAssignmentContext? = null
    private var lastKnownSnapshot: TripSnapshot? = null
    private var isMutating: Boolean = false
    @Volatile private var sessionInvalidated = false
    private var removeInvalidationListener: (() -> Unit)? = null

    // Transient PIN entry memory. Never persisted, logged or exposed outside UiState.
    private var pinDigits: String = ""
    private var pinSubmitting: Boolean = false
    private var pinError: DriverTripUiState.PickupPinError? = null
    private var pickupAttemptsRemaining: Int? = null
    private var failedChallengeId: String? = null
    private var challengeRefreshInFlight: Boolean = false

    /** SSE supplement to polling; fixtures/legacy repos keep polling only. */
    private var eventJob: kotlinx.coroutines.Job? = null
    private var eventTripId: String? = null
    private var streamGeneration = 0L

    /**
     * Map route overlay. Geometry is only ever replaced by a successful
     * authenticated routing read; failures keep the previous real points (or
     * none) and never interpolate pickup→dropoff.
     */
    private data class RouteEndpoints(val pickup: GeoPoint, val dropoff: GeoPoint)

    private var routeEndpoints: RouteEndpoints? = null
    private var routeTriggerState: String? = null
    private var routePoints: List<GeoPoint> = emptyList()
    private var routeState: DriverTripUiState.DriverTripRouteState =
        DriverTripUiState.DriverTripRouteState.Idle
    private var routeJob: Job? = null
    private var routeGeneration = 0L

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
            clearPickupPin(clearState = false)
            lastKnownSnapshot = null
            _chatUnreadCount.value = 0
            stopEventStream()
            stopRoute()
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
            DriverTripUiAction.Refresh -> loadTrip(forceRoute = true)
            DriverTripUiAction.RetryRoute -> retryRoute()
            DriverTripUiAction.ReconcileUnknown -> reconcileUnknown()
            is DriverTripUiAction.DriverGoOffline -> driverGoOffline(action.onComplete)
            DriverTripUiAction.RequestUnableToPickup -> requestUnableToPickup()
            DriverTripUiAction.DismissUnableToPickupConfirmation -> dismissUnableToPickupConfirmation()
            DriverTripUiAction.ConfirmUnableToPickup -> confirmUnableToPickup()
            is DriverTripUiAction.AcknowledgeSuperseded -> acknowledgeSuperseded(action.onComplete)
            DriverTripUiAction.ConfirmArrival -> markArrived()
            DriverTripUiAction.PollChatUnread -> pollChatUnread()
            DriverTripUiAction.ClearChatUnread -> _chatUnreadCount.value = 0
            is DriverTripUiAction.PinChanged -> onPinChanged(action.digits)
            DriverTripUiAction.PinSubmit -> onPinSubmit()
        }
    }

    /**
     * Reads the server unread count only while the Driver Trip is in a
     * chat-eligible active state. Failures are silent; a closed chat clears it.
     */
    private fun pollChatUnread() {
        val repository = chatRepository ?: return
        if (sessionInvalidated || chatUnreadInFlight) return
        val current = _uiState.value
        val eligible = current is DriverTripUiState.Accepted ||
            current is DriverTripUiState.ReadyToStart ||
            current is DriverTripUiState.InProgress
        if (!eligible) {
            _chatUnreadCount.value = 0
            return
        }
        chatUnreadInFlight = true
        viewModelScope.launch {
            val result = repository.getUnread(tripId)
            chatUnreadInFlight = false
            val unread = result.getOrNull()
            if (unread != null) {
                val latest = _uiState.value
                if (latest is DriverTripUiState.Accepted ||
                    latest is DriverTripUiState.ReadyToStart ||
                    latest is DriverTripUiState.InProgress
                ) {
                    _chatUnreadCount.value = unread.unreadCount.coerceAtLeast(0)
                }
            } else if (result.exceptionOrNull().isChatTerminal()) {
                _chatUnreadCount.value = 0
            }
        }
    }

    private fun Throwable?.isChatTerminal(): Boolean {
        val failure = this as? AppErrorException ?: return false
        return failure.wireCode == CHAT_CLOSED_CODE || failure.error is AppError.Terminal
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

    private fun loadTrip(forceRoute: Boolean = false) {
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
                            stopRoute()
                            _uiState.value = DriverTripUiState.Error("Active trip not found on dispatch authority.")
                        } else {
                            resolveDriverIdentity(snapshot)
                            lastKnownSnapshot = snapshot
                            mapSnapshotToUiState(snapshot, forceRoute = forceRoute)
                            fetchPickupChallengeOnEntryIfRequired(snapshot)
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
    fun markArrived() {        val snapshot = lastKnownSnapshot ?: return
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

    private fun onPinChanged(rawDigits: String) {
        if (sessionInvalidated) return
        val current = _uiState.value
        if (current !is DriverTripUiState.Accepted && current !is DriverTripUiState.ReadyToStart) return
        if (currentPickupVerification is PickupVerificationState.Verified ||
            currentPickupVerification is PickupVerificationState.Verifying ||
            currentPickupVerification is PickupVerificationState.Locked ||
            currentPickupVerification is PickupVerificationState.Expired ||
            currentPickupVerification is PickupVerificationState.Revoked
        ) {
            return
        }
        val filtered = rawDigits.filter { it in '0'..'9' }
            .take(DriverTripUiState.PickupPinUiState.PIN_DIGITS)
        pinDigits = filtered
        // Editing after a rejection re-arms the same PIN and clears the local
        // error; the server remains the only verification authority.
        if (pinError != null || currentPickupVerification is PickupVerificationState.Failed) {
            pinError = null
            pickupAttemptsRemaining = null
            currentPickupVerification = PickupVerificationState.Unverified
            failedChallengeId = null
        }
        syncPickupPinUiState()
        if (filtered.length == DriverTripUiState.PickupPinUiState.PIN_DIGITS &&
            currentPickupVerification is PickupVerificationState.Unverified
        ) {
            submitPickupPin()
        }
    }

    private fun onPinSubmit() {
        val current = _uiState.value
        if (current !is DriverTripUiState.Accepted && current !is DriverTripUiState.ReadyToStart) return
        if (currentPickupVerification is PickupVerificationState.Verified ||
            currentPickupVerification is PickupVerificationState.Verifying ||
            currentPickupVerification is PickupVerificationState.Locked ||
            currentPickupVerification is PickupVerificationState.Expired ||
            currentPickupVerification is PickupVerificationState.Revoked
        ) {
            return
        }
        submitPickupPin()
    }

    private fun submitPickupPin() {
        val snapshot = lastKnownSnapshot ?: return
        if (sessionInvalidated || isMutating) return
        if (pinDigits.length != DriverTripUiState.PickupPinUiState.PIN_DIGITS) return
        if (currentPickupVerification is PickupVerificationState.Verified ||
            currentPickupVerification is PickupVerificationState.Verifying ||
            currentPickupVerification is PickupVerificationState.Locked
        ) {
            return
        }
        val reservationId = snapshot.reservationId
        if (reservationId.isNullOrBlank()) {
            pinError = DriverTripUiState.PickupPinError.Failed(
                "Chuyến đi chưa có mã đặt chỗ hiện tại. Hãy làm mới chuyến."
            )
            syncPickupPinUiState()
            return
        }
        val challengeId = snapshot.pickupChallengeId
        if (challengeId.isNullOrBlank()) {
            pinError = DriverTripUiState.PickupPinError.Failed(
                "Đang làm mới mã PIN. Vui lòng thử lại sau giây lát."
            )
            syncPickupPinUiState()
            refreshPickupChallenge()
            return
        }
        if (isPickupChallengeExpired(snapshot.pickupPinExpiresAt)) {
            currentPickupVerification = PickupVerificationState.Expired
            pinError = DriverTripUiState.PickupPinError.Expired
            pinDigits = ""
            failedChallengeId = challengeId
            syncPickupPinUiState()
            refreshPickupChallenge()
            return
        }

        isMutating = true
        pinSubmitting = true
        pinError = null
        currentPickupVerification = PickupVerificationState.Verifying
        syncPickupPinUiState()

        viewModelScope.launch {
            try {
                tripRepository.verifyPickup(
                    tripId = tripId,
                    reservationId = reservationId,
                    pickupChallengeId = challengeId,
                    pin = pinDigits
                ).also { kotlinx.coroutines.currentCoroutineContext().ensureActive() }.fold(
                    onSuccess = { updated ->
                        pinSubmitting = false
                        pinDigits = ""
                        pinError = null
                        pickupAttemptsRemaining = null
                        failedChallengeId = null
                        currentPickupVerification = PickupVerificationState.Verified(
                            challengeId = updated.pickupChallengeId ?: challengeId,
                            verifiedAt = updated.lastUpdatedAt
                        )
                        verifiedAssignmentContext = VerifiedAssignmentContext(
                            reservationId = updated.reservationId,
                            matchingRound = updated.matchingRound
                        )
                        lastKnownSnapshot = updated
                        mapSnapshotToUiState(updated)
                    },
                    onFailure = { error ->
                        handlePickupVerificationFailure(error, challengeId)
                    }
                )
            } finally {
                isMutating = false
            }
        }
    }

    private fun handlePickupVerificationFailure(error: Throwable, challengeId: String) {
        pinSubmitting = false
        pickupAttemptsRemaining = null
        var refreshChallenge = false
        when (val reason = (error as? PickupVerificationException)?.reason) {
            is PickupVerificationError.InvalidPin -> {
                pickupAttemptsRemaining = reason.remainingAttempts
                pinError = DriverTripUiState.PickupPinError.Invalid(reason.remainingAttempts)
                currentPickupVerification = PickupVerificationState.Failed(
                    reason = "PIN rejected",
                    remainingAttempts = reason.remainingAttempts
                )
                failedChallengeId = challengeId
            }
            is PickupVerificationError.Locked -> {
                pinError = DriverTripUiState.PickupPinError.Locked(reason.retryAfterSeconds)
                currentPickupVerification = PickupVerificationState.Locked(reason.retryAfterSeconds)
                pinDigits = ""
                failedChallengeId = challengeId
            }
            PickupVerificationError.Expired -> {
                pinError = DriverTripUiState.PickupPinError.Expired
                currentPickupVerification = PickupVerificationState.Expired
                pinDigits = ""
                failedChallengeId = challengeId
                refreshChallenge = true
            }
            PickupVerificationError.Revoked -> {
                pinError = DriverTripUiState.PickupPinError.Revoked
                currentPickupVerification = PickupVerificationState.Revoked
                pinDigits = ""
                failedChallengeId = challengeId
                refreshChallenge = true
            }
            is PickupVerificationError.StaleAssignment -> {
                pinError = DriverTripUiState.PickupPinError.StaleAssignment(
                    "Chuyến đi đã thay đổi. Hãy làm mới trạng thái hiện tại."
                )
                currentPickupVerification = PickupVerificationState.Revoked
                pinDigits = ""
                failedChallengeId = challengeId
                refreshChallenge = true
            }
            PickupVerificationError.NotFound -> {
                pinError = DriverTripUiState.PickupPinError.Expired
                currentPickupVerification = PickupVerificationState.Expired
                pinDigits = ""
                failedChallengeId = challengeId
                refreshChallenge = true
            }
            is PickupVerificationError.Unavailable -> {
                val message = reason.message
                pinError = DriverTripUiState.PickupPinError.Failed(message)
                currentPickupVerification = PickupVerificationState.Failed(message)
            }
            null -> {
                val message = error.message ?: "Không thể xác minh mã PIN. Vui lòng thử lại."
                pinError = DriverTripUiState.PickupPinError.Failed(message)
                currentPickupVerification = PickupVerificationState.Failed(message)
            }
        }
        syncPickupPinUiState()
        if (refreshChallenge) refreshPickupChallenge()
    }

    /**
     * Re-reads the canonical Driver Trip after entry or an expired/revoked
     * challenge. The Rider PIN read is deliberately never used here: the
     * Driver only needs the current challenge id/expiry, and must not learn the
     * Rider's clear PIN.
     */
    private fun refreshPickupChallenge() {
        if (sessionInvalidated || challengeRefreshInFlight) return
        val snapshot = lastKnownSnapshot ?: return
        if (snapshot.state !in PRE_START_TRIP_STATES) return
        challengeRefreshInFlight = true
        viewModelScope.launch {
            try {
                tripRepository.getDriverTripById(tripId)
                    .also { kotlinx.coroutines.currentCoroutineContext().ensureActive() }
                    .fold(
                        onSuccess = { refreshed ->
                            if (refreshed != null && !sessionInvalidated) {
                                lastKnownSnapshot = refreshed
                                mapSnapshotToUiState(refreshed)
                            }
                        },
                        onFailure = { error ->
                            if (pinError is DriverTripUiState.PickupPinError.Expired ||
                                pinError is DriverTripUiState.PickupPinError.Revoked
                            ) {
                                pinError = DriverTripUiState.PickupPinError.Failed(
                                    error.message ?: "Không thể làm mới mã PIN."
                                )
                                syncPickupPinUiState()
                            }
                        }
                    )
            } finally {
                challengeRefreshInFlight = false
            }
        }
    }

    /**
     * Entry-time challenge fetch. The initial Trip read normally carries
     * pickupChallengeId; a null id is re-read once so a newly issued challenge
     * is not missed, and an already-expired challenge is refreshed rather than
     * rendered as usable.
     */
    private fun fetchPickupChallengeOnEntryIfRequired(snapshot: TripSnapshot) {
        if (sessionInvalidated) return
        if (snapshot.state !in PRE_START_TRIP_STATES) return
        if (currentPickupVerification.isVerified) return
        if (snapshot.pickupChallengeId.isNullOrBlank()) {
            refreshPickupChallenge()
            return
        }
        if (isPickupChallengeExpired(snapshot.pickupPinExpiresAt)) {
            currentPickupVerification = PickupVerificationState.Expired
            pinError = DriverTripUiState.PickupPinError.Expired
            pinDigits = ""
            failedChallengeId = snapshot.pickupChallengeId
            syncPickupPinUiState()
            refreshPickupChallenge()
        }
    }

    private fun isPickupChallengeExpired(expiresAt: String?): Boolean {
        if (expiresAt.isNullOrBlank()) return false
        val expiryMillis = try {
            OffsetDateTime.parse(expiresAt).toInstant().toEpochMilli()
        } catch (_: Exception) {
            try {
                java.time.Instant.parse(expiresAt).toEpochMilli()
            } catch (_: Exception) {
                try {
                    java.time.LocalDateTime.parse(expiresAt)
                        .toInstant(java.time.ZoneOffset.UTC)
                        .toEpochMilli()
                } catch (_: Exception) {
                    // Fail closed: a malformed expiry must never keep a PIN usable.
                    return true
                }
            }
        }
        return expiryMillis <= System.currentTimeMillis()
    }

    private fun syncPickupPinUiState() {
        when (val current = _uiState.value) {
            is DriverTripUiState.Accepted -> _uiState.value = current.copy(
                pickupVerificationState = currentPickupVerification,
                pickupPin = pickupPinUiState()
            )
            is DriverTripUiState.ReadyToStart -> _uiState.value = current.copy(
                pickupVerificationState = currentPickupVerification,
                pickupPin = pickupPinUiState()
            )
            else -> Unit
        }
    }

    private fun pickupPinUiState(): DriverTripUiState.PickupPinUiState =
        DriverTripUiState.PickupPinUiState(
            digits = pinDigits,
            isSubmitting = pinSubmitting,
            error = pinError,
            attemptsRemaining = pickupAttemptsRemaining
        )

    private fun clearPickupPin(clearState: Boolean = true) {
        pinDigits = ""
        pinSubmitting = false
        pinError = null
        pickupAttemptsRemaining = null
        failedChallengeId = null
        if (clearState) syncPickupPinUiState()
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
     * Strictly quarantined test seam for simulating pickup verification outcomes.
     * Production uses the authenticated verify transport and its typed outcomes.
     */
    @VisibleForTesting(otherwise = VisibleForTesting.NONE)
    fun setPickupVerificationForTesting(state: PickupVerificationState) {
        currentPickupVerification = state
        if (state is PickupVerificationState.Verified) {
            pinDigits = ""
            pinError = null
            pickupAttemptsRemaining = null
        }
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

    private fun mapSnapshotToUiState(snapshot: TripSnapshot, forceRoute: Boolean = false) {
        if (snapshot.state !in PRE_START_TRIP_STATES) {
            clearPickupPin(clearState = false)
        }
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
                clearPickupPin(clearState = false)
            }
        }
        // A canonical VERIFIED snapshot is server evidence even when the local
        // verify response was lost (process recreation / timeout replay).
        val verifiedChallengeId = snapshot.pickupChallengeId
        if (snapshot.state in PRE_START_TRIP_STATES &&
            snapshot.pickupVerificationState == "VERIFIED" &&
            !verifiedChallengeId.isNullOrBlank() &&
            currentPickupVerification !is PickupVerificationState.Verifying &&
            !currentPickupVerification.isVerified
        ) {
            currentPickupVerification = PickupVerificationState.Verified(
                challengeId = verifiedChallengeId,
                verifiedAt = snapshot.lastUpdatedAt
            )
            verifiedAssignmentContext = VerifiedAssignmentContext(
                reservationId = snapshot.reservationId,
                matchingRound = snapshot.matchingRound
            )
            pinDigits = ""
            pinError = null
            pickupAttemptsRemaining = null
            failedChallengeId = null
        }
        // A failed/expired/locked challenge is bound to its challenge id. A
        // canonical refresh that carries a different id re-arms entry.
        if (currentPickupVerification !is PickupVerificationState.Unverified &&
            currentPickupVerification !is PickupVerificationState.Verifying &&
            !currentPickupVerification.isVerified
        ) {
            val activeChallenge = snapshot.pickupChallengeId
            if (activeChallenge != null && failedChallengeId != null &&
                activeChallenge != failedChallengeId
            ) {
                currentPickupVerification = PickupVerificationState.Unverified
                pinError = null
                pinDigits = ""
                pickupAttemptsRemaining = null
                failedChallengeId = null
            }
        }
        val info = DriverTripUiState.ActiveDriverTripInfo.fromDomain(snapshot)
        val routeSeed = routeEndpoints == RouteEndpoints(snapshot.pickup, snapshot.dropoff)
        val seededRoutePoints = if (routeSeed) routePoints else emptyList()
        val seededRouteState = if (routeSeed) routeState else DriverTripUiState.DriverTripRouteState.Idle
        when (snapshot.state) {
            "DRIVER_ACCEPTED" -> {
                if (snapshot.assignedDriverId != null && snapshot.assignedDriverId != driverId) {
                    currentPickupVerification = PickupVerificationState.Unverified
                    clearPickupPin(clearState = false)
                    _uiState.value = DriverTripUiState.Superseded(
                        trip = info,
                        reason = "Another driver has been assigned to this trip."
                    )
                } else {
                    _uiState.value = DriverTripUiState.Accepted(
                        trip = info,
                        pickupVerificationState = currentPickupVerification,
                        pickupPin = pickupPinUiState(),
                        routePoints = seededRoutePoints,
                        routeState = seededRouteState
                    )
                }
            }
            "DRIVER_ARRIVED" -> {
                if (snapshot.assignedDriverId != null && snapshot.assignedDriverId != driverId) {
                    currentPickupVerification = PickupVerificationState.Unverified
                    clearPickupPin(clearState = false)
                    _uiState.value = DriverTripUiState.Superseded(
                        trip = info,
                        reason = "Another driver has been assigned to this trip."
                    )
                } else {
                    _uiState.value = DriverTripUiState.Accepted(
                        trip = info,
                        pickupVerificationState = currentPickupVerification,
                        pickupPin = pickupPinUiState(),
                        hasArrived = true,
                        routePoints = seededRoutePoints,
                        routeState = seededRouteState
                    )
                }
            }
            "READY_TO_START" -> {
                if (snapshot.assignedDriverId != null && snapshot.assignedDriverId != driverId) {
                    currentPickupVerification = PickupVerificationState.Unverified
                    clearPickupPin(clearState = false)
                    _uiState.value = DriverTripUiState.Superseded(
                        trip = info,
                        reason = "Another driver has been assigned to this trip."
                    )
                } else {
                    _uiState.value = DriverTripUiState.ReadyToStart(
                        trip = info,
                        pickupVerificationState = currentPickupVerification,
                        pickupPin = pickupPinUiState(),
                        routePoints = seededRoutePoints,
                        routeState = seededRouteState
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
                        trackingState = tracking,
                        routePoints = seededRoutePoints,
                        routeState = seededRouteState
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
            _chatUnreadCount.value = 0
            stopEventStream()
        } else {
            ensureEventStream(snapshot)
        }
        val routeVisible = _uiState.value is DriverTripUiState.Accepted ||
            _uiState.value is DriverTripUiState.ReadyToStart ||
            _uiState.value is DriverTripUiState.InProgress
        if (routeVisible) {
            ensureRoute(snapshot, force = forceRoute)
        } else {
            stopRoute()
        }
    }

    /**
     * Loads the real road route once per pickup/dropoff pair and canonical Trip
     * state change. A manual refresh/retry forces a new read. Failures resolve to
     * [DriverTripUiState.DriverTripRouteState.Unavailable] with no points, so the
     * map keeps its markers and never draws a fabricated straight line.
     */
    private fun ensureRoute(snapshot: TripSnapshot, force: Boolean = false) {
        val endpoints = RouteEndpoints(snapshot.pickup, snapshot.dropoff)
        val alreadyRequested =
            routeEndpoints == endpoints && routeTriggerState == snapshot.state
        if (!force && alreadyRequested) return
        val repository = routeRepository
        if (repository == null) {
            routeEndpoints = null
            routeTriggerState = null
            routePoints = emptyList()
            routeState = DriverTripUiState.DriverTripRouteState.Idle
            applyRouteToUiState()
            return
        }
        val endpointsChanged = routeEndpoints != endpoints
        routeEndpoints = endpoints
        routeTriggerState = snapshot.state
        if (endpointsChanged) routePoints = emptyList()
        routeState = DriverTripUiState.DriverTripRouteState.Loading
        applyRouteToUiState()
        routeJob?.cancel()
        val generation = ++routeGeneration
        routeJob = viewModelScope.launch {
            val result = try {
                repository.getRoute(endpoints.pickup, endpoints.dropoff)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (generation != routeGeneration || routeEndpoints != endpoints) return@launch
            val route = result?.getOrNull()
            routePoints = route?.points ?: emptyList()
            routeState = if (route != null) {
                DriverTripUiState.DriverTripRouteState.Loaded
            } else {
                DriverTripUiState.DriverTripRouteState.Unavailable
            }
            applyRouteToUiState()
        }
    }

    private fun retryRoute() {
        if (sessionInvalidated) return
        val snapshot = lastKnownSnapshot ?: return
        val current = _uiState.value
        if (current !is DriverTripUiState.Accepted &&
            current !is DriverTripUiState.ReadyToStart &&
            current !is DriverTripUiState.InProgress
        ) {
            return
        }
        ensureRoute(snapshot, force = true)
    }

    private fun applyRouteToUiState() {
        when (val current = _uiState.value) {
            is DriverTripUiState.Accepted -> _uiState.value = current.copy(
                routePoints = routePoints,
                routeState = routeState
            )
            is DriverTripUiState.ReadyToStart -> _uiState.value = current.copy(
                routePoints = routePoints,
                routeState = routeState
            )
            is DriverTripUiState.InProgress -> _uiState.value = current.copy(
                routePoints = routePoints,
                routeState = routeState
            )
            else -> Unit
        }
    }

    private fun stopRoute() {
        routeGeneration++
        routeJob?.cancel()
        routeJob = null
        routeEndpoints = null
        routeTriggerState = null
        routePoints = emptyList()
        routeState = DriverTripUiState.DriverTripRouteState.Idle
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
        stopRoute()
        clearPickupPin(clearState = false)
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
        private const val CHAT_CLOSED_CODE = "CHAT_CLOSED"
        private val EVENT_TERMINAL_STATES = setOf("COMPLETED", "CANCELLED", "MATCH_FAILED")
        private val PRE_START_TRIP_STATES = setOf(
            "DRIVER_RESERVED", "DRIVER_ACCEPTED", "DRIVER_ARRIVED", "READY_TO_START"
        )

        fun provideFactory(
            tripId: String,
            tripRepository: TripRepository,
            driverId: String = "",
            reservationId: String = "",
            driverRepository: DriverRepository? = null,
            trackingCoordinator: DriverTrackingCoordinator? = null,
            sessionGrants: dev.ridehailing.mobile.domain.driver.DriverSessionGrants? = null,
            chatRepository: ChatRepository? = null,
            routeRepository: RouteRepository? = null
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
                    sessionGrants = sessionGrants,
                    chatRepository = chatRepository,
                    routeRepository = routeRepository
                ) as T
            }
        }
    }
}
