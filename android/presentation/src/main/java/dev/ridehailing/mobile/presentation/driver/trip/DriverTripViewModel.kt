package dev.ridehailing.mobile.presentation.driver.trip

import androidx.annotation.VisibleForTesting
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ridehailing.mobile.domain.chat.ChatRepository
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.error.AppCapability
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.error.RetryDirective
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
private const val ROUTE_RECOMPUTE_METERS = 300.0
private const val GUIDANCE_RECOMPUTE_METERS = 50.0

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

    /** Live updates for repositories with a Driver Trip event stream. */
    private var eventJob: kotlinx.coroutines.Job? = null
    private var eventTripId: String? = null
    private var streamGeneration = 0L
    /** Newest status version this subscription applied for [streamedSnapshotTripId]. */
    private var streamedSnapshotTripId: String? = null
    private var streamedSnapshotVersion: Long = Long.MIN_VALUE

    /**
     * Map route overlay. Geometry is only ever replaced by a successful
     * authenticated routing read; failures keep the previous real points (or
     * none) and never interpolate pickup→dropoff.
     */
    private data class RouteEndpoints(val pickup: GeoPoint, val dropoff: GeoPoint)

    /** Cheap equirectangular distance; only used to decide when to re-route. */
    private fun distanceMeters(a: GeoPoint, b: GeoPoint): Double {
        val meanLat = Math.toRadians((a.latitude + b.latitude) / 2.0)
        val dLat = Math.toRadians(b.latitude - a.latitude)
        val dLon = Math.toRadians(b.longitude - a.longitude) * Math.cos(meanLat)
        return Math.sqrt(dLat * dLat + dLon * dLon) * 6_371_000.0
    }

    private var routeEndpoints: RouteEndpoints? = null
    private var routeOrigin: GeoPoint? = null
    private var routeTriggerState: String? = null
    private var routePoints: List<GeoPoint> = emptyList()
    private var routeState: DriverTripUiState.DriverTripRouteState =
        DriverTripUiState.DriverTripRouteState.Idle
    private var routeDurationSeconds: Double? = null
    private var routeJob: Job? = null
    private var routeGeneration = 0L

    /**
     * Live driving guidance projected from the same routed polyline the map
     * draws. Recomputed only after >50 m of movement (or a new route), never
     * synthesized when the routing read has no geometry.
     */
    private var guidance: DriverGuidanceDisplay? = null
    private var lastGuidanceFix: GeoPoint? = null

    val canStartTrip: Boolean
        get() {
            if (sessionInvalidated) return false
            val snapshot = lastKnownSnapshot ?: return false
            // One authority for the state rule: TripStartGuard accepts
            // READY_TO_START and a payment-authorized DRIVER_ARRIVED, matching
            // the server (Trip.StartTrip) and docs/07 §3.4. Duplicating a
            // stricter state check here left the Start command inert after a
            // late arrival.
            if (snapshot.state == "RECOVERING") return false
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
            // Pre-start only, matching the server's rescue gate
            // (RescueTripHandler accepts DRIVER_ACCEPTED, DRIVER_ARRIVED and
            // READY_TO_START). Omitting the arrived state disabled rescue for a
            // driver who had legitimately recorded arrival.
            return snapshot.state in setOf(
                "DRIVER_ACCEPTED",
                "DRIVER_ARRIVED",
                "READY_TO_START"
            )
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
     *
     * `READY_TO_START` is accepted as well as `DRIVER_ACCEPTED` because the
     * authority settles from the transient accepted state to ready-to-start
     * within a few hundred milliseconds of the accept commit. Guarding on the
     * transient state alone left arrival permanently disabled after every real
     * acceptance, which also kept pickup verification — and therefore START —
     * unreachable. The assignment identity and reservation checks above are what
     * authorize the action; the state pair only says the trip is pre-start.
     */
    val canMarkArrived: Boolean
        get() = !isMutating && arrivalAuthority(lastKnownSnapshot)

    /**
     * Authority-only arrival predicate, shared by the command guard above and
     * the UiState projection the screen binds to.
     *
     * It deliberately excludes `isMutating`. Publishing the in-flight term
     * would sample `false` into the emitted state, and no further UiState
     * emission follows the `finally { isMutating = false }` reset — so a failed
     * arrival would leave the affordance permanently disabled until some
     * unrelated refresh. [markArrived] still re-checks the full guard
     * (including `isMutating`) at dispatch, so a stale-enabled button can never
     * send a second command.
     */
    private fun arrivalAuthority(snapshot: TripSnapshot?): Boolean {
        if (sessionInvalidated) return false
        val current = snapshot ?: return false
        if (driverId.isBlank() || reservationId.isBlank()) return false
        if (current.assignedDriverId != driverId) return false
        if (current.reservationId != reservationId) return false
        return current.state == "DRIVER_ACCEPTED" || current.state == "READY_TO_START"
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
        // Re-route as the driver moves so guidance follows the car, not the
        // pickup→dropoff pair frozen at accept time. Guidance is refreshed from
        // every fix, but only after the >50 m throttle so a stationary car does
        // not churn the UI or the voice channel.
        viewModelScope.launch {
            coordinator.lastSample.collect { sample ->
                val snapshot = lastKnownSnapshot ?: return@collect
                if (snapshot.state !in GUIDANCE_TRIP_STATES) return@collect
                val fix = sample?.let { GeoPoint(it.latitude, it.longitude) }
                recomputeGuidance(fix)
                if (sample != null) ensureRoute(snapshot)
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
            DriverTripUiAction.RequestCashCollectionConfirm -> requestCashCollectionConfirm()
            DriverTripUiAction.ConfirmCashCollection -> confirmCashCollection()
            DriverTripUiAction.DismissCashCollectionConfirm -> dismissCashCollectionConfirm()
        }
    }

    /** Opens the confirmation dialog for a completed cash trip pending collection. */
    private fun requestCashCollectionConfirm() {
        val current = _uiState.value as? DriverTripUiState.Completed ?: return
        if (current.trip.cashCollected || current.trip.onlinePaid) return
        if (current.trip.state != "COMPLETED") return
        if (current.trip.paymentMethod?.equals("CASH", ignoreCase = true) != true) return
        when (val cash = current.cashCollection) {
            DriverTripUiState.CashCollectionUiState.Idle -> Unit
            is DriverTripUiState.CashCollectionUiState.Failed -> if (!cash.canRetry) return
            else -> return
        }
        _uiState.value = current.copy(
            cashCollection = DriverTripUiState.CashCollectionUiState.AwaitingConfirmation
        )
    }

    private fun dismissCashCollectionConfirm() {
        val current = _uiState.value as? DriverTripUiState.Completed ?: return
        if (current.cashCollection !is DriverTripUiState.CashCollectionUiState.AwaitingConfirmation) return
        _uiState.value = current.copy(
            cashCollection = DriverTripUiState.CashCollectionUiState.Idle
        )
    }

    private fun confirmCashCollection() {
        val current = _uiState.value as? DriverTripUiState.Completed ?: return
        val snapshot = lastKnownSnapshot ?: return
        if (sessionInvalidated || isMutating || driverId.isBlank() || snapshot.assignedDriverId != driverId) return
        if (current.cashCollection !is DriverTripUiState.CashCollectionUiState.AwaitingConfirmation) return
        if (snapshot.state != "COMPLETED" || snapshot.cashCollected || snapshot.onlinePaid) return
        if (snapshot.paymentMethod?.equals("CASH", ignoreCase = true) != true) return

        isMutating = true
        _uiState.value = current.copy(cashCollection = DriverTripUiState.CashCollectionUiState.Submitting)
        viewModelScope.launch {
            try {
                // The endpoint is idempotent per Trip; the server owns the
                // immutable first timestamp and returns the canonical snapshot.
                val result = tripRepository.confirmCashCollected(tripId)
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                result.fold(
                    onSuccess = { updated ->
                        lastKnownSnapshot = updated
                        mapSnapshotToUiState(updated)
                    },
                    onFailure = { error -> handleCashCollectionFailure(snapshot, error) }
                )
            } finally {
                isMutating = false
            }
        }
    }

    private suspend fun handleCashCollectionFailure(snapshot: TripSnapshot, error: Throwable) {
        val directive = (error as? AppErrorException)?.error?.retryDirective
        if (directive == RetryDirective.REAUTH_OR_USER_ACTION) {
            showCashCollectionFailure("Phiên tài xế không còn hiệu lực. Vui lòng đăng nhập lại.", canRetry = false)
            return
        }
        val refreshed = tripRepository.getDriverTripById(tripId).getOrNull()
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if (refreshed != null) {
            lastKnownSnapshot = refreshed
            mapSnapshotToUiState(refreshed)
            if (refreshed.paymentReceiptState !is PaymentReceiptState.CashPendingCollection) return
        }
        when (directive) {
            RetryDirective.RECONCILE_EXISTING -> {
                val sameOperation = refreshed == null ||
                    (refreshed.statusVersion == snapshot.statusVersion &&
                        refreshed.reservationId == snapshot.reservationId &&
                        refreshed.matchingRound == snapshot.matchingRound)
                showCashCollectionFailure(
                    if (sameOperation) "Kết quả xác nhận chưa rõ. Thử lại sẽ gửi lại cùng một lệnh xác nhận."
                    else "Chuyến đi đã thay đổi. Hãy kiểm tra thông tin trước khi xác nhận.",
                    canRetry = sameOperation
                )
            }
            RetryDirective.REFRESH_RESOURCE -> showCashCollectionFailure(
                "Chuyến đi đã thay đổi. Hãy kiểm tra thông tin trước khi xác nhận.",
                canRetry = refreshed != null
            )
            RetryDirective.DO_NOT_RETRY, RetryDirective.SHOW_TERMINAL_RESULT ->
                showCashCollectionFailure("Máy chủ từ chối xác nhận thu tiền.", canRetry = false)
            else -> showCashCollectionFailure("Không thể ghi nhận xác nhận thu tiền.", canRetry = true)
        }
    }

    private fun showCashCollectionFailure(message: String, canRetry: Boolean) {
        val current = _uiState.value as? DriverTripUiState.Completed ?: return
        if (current.trip.cashCollected || current.trip.onlinePaid) return
        _uiState.value = current.copy(
            cashCollection = DriverTripUiState.CashCollectionUiState.Failed(message, canRetry)
        )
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
                            clearLostAssignment()
                        } else {
                            resolveDriverIdentity(snapshot)
                            lastKnownSnapshot = snapshot
                            mapSnapshotToUiState(snapshot, forceRoute = forceRoute)
                            fetchPickupChallengeOnEntryIfRequired(snapshot)
                        }
                    },
                    onFailure = { error ->
                        _uiState.value = DriverTripUiState.Error(error.message ?: "Không tải được trạng thái chuyến.",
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
                            // A late PIN read must not undo a newer arrival or cancellation.
                            val current = lastKnownSnapshot
                            if (refreshed != null && !sessionInvalidated &&
                                refreshed.tripId == tripId && current != null &&
                                refreshed.statusVersion >= current.statusVersion &&
                                _uiState.value !is DriverTripUiState.Superseded &&
                                _uiState.value !is DriverTripUiState.Error
                            ) {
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
        // A pre-accept reservation has no PIN challenge yet; reading for one
        // would only delay handing the Driver back to the pending offer.
        if (snapshot.state == "DRIVER_RESERVED" || snapshot.state == "MATCHING") return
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
                            _uiState.value = DriverTripUiState.Error("Không đối soát được trạng thái chuyến với hệ thống điều phối.")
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
            is AppError.CapabilityUnavailable -> {
                // Not a failure to retry: this build has no such route, so the
                // Driver needs a plain statement of what is unavailable and what
                // still has to happen, with no Retry control (canRetry = false).
                _uiState.value = DriverTripUiState.Error(
                    message = appError.capabilityUnavailableMessage(),
                    canRetry = false,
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

    /**
     * Driver-facing wording for a capability the server deliberately does not
     * map. It names the missing feature and the only remaining resolution, so an
     * absent route stops looking like a defect. A capability without dedicated
     * wording falls back to the transport's own message rather than inventing
     * copy.
     */
    private fun AppError.CapabilityUnavailable.capabilityUnavailableMessage(): String = when (capability) {
        AppCapability.RIDE_RESCUE ->
            "Báo không thể đón khách chưa khả dụng trong bản này nên không thể gửi yêu cầu. " +
                "Chuyến đi cần được huỷ bởi khách hàng hoặc bộ phận hỗ trợ."
        else -> message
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
        // The routed origin is the live driver fix, not the pickup coordinate,
        // so seeding is decided by the guidance target only. Comparing the full
        // endpoints pair silently dropped the route on every snapshot refresh
        // while a driver fix existed.
        val expectedTarget = if (snapshot.state == "IN_PROGRESS") snapshot.dropoff else snapshot.pickup
        val routeSeed = routeEndpoints?.dropoff == expectedTarget
        val seededRoutePoints = if (routeSeed) routePoints else emptyList()
        val seededRouteState = if (routeSeed) routeState else DriverTripUiState.DriverTripRouteState.Idle
        val seededGuidance = if (routeSeed) guidance else null
        when (snapshot.state) {
            // Pre-accept reservation / matching are normal offer states, not
            // conflicts. The Driver belongs on the offer surface, so the trip
            // screen publishes this state and immediately hands the foreground
            // back instead of showing an English "entered state" error.
            "DRIVER_RESERVED", "MATCHING" -> {
                currentPickupVerification = PickupVerificationState.Unverified
                clearPickupPin(clearState = false)
                _uiState.value = DriverTripUiState.AwaitingAcceptance(trip = info)
            }
            "DRIVER_ACCEPTED" -> {
                if (snapshot.assignedDriverId != null && snapshot.assignedDriverId != driverId) {
                    currentPickupVerification = PickupVerificationState.Unverified
                    clearPickupPin(clearState = false)
                    _uiState.value = DriverTripUiState.Superseded(
                        trip = info,
                        reason = "Tài xế khác đã nhận chuyến này."
                    )
                } else {
                    _uiState.value = DriverTripUiState.Accepted(
                        trip = info,
                        pickupVerificationState = currentPickupVerification,
                        pickupPin = pickupPinUiState(),
                        canMarkArrived = arrivalAuthority(snapshot),
                        routePoints = seededRoutePoints,
                        routeState = seededRouteState,
                        remainingDistanceMeters = seededGuidance?.remainingDistanceMeters,
                        etaMinutes = seededGuidance?.etaMinutes,
                        nextInstruction = seededGuidance?.instruction,
                        maneuverKey = seededGuidance?.maneuverKey
                    )
                }
            }
            "DRIVER_ARRIVED" -> {
                if (snapshot.assignedDriverId != null && snapshot.assignedDriverId != driverId) {
                    currentPickupVerification = PickupVerificationState.Unverified
                    clearPickupPin(clearState = false)
                    _uiState.value = DriverTripUiState.Superseded(
                        trip = info,
                        reason = "Tài xế khác đã nhận chuyến này."
                    )
                } else {
                    _uiState.value = DriverTripUiState.Accepted(
                        trip = info,
                        pickupVerificationState = currentPickupVerification,
                        pickupPin = pickupPinUiState(),
                        hasArrived = true,
                        routePoints = seededRoutePoints,
                        routeState = seededRouteState,
                        remainingDistanceMeters = seededGuidance?.remainingDistanceMeters,
                        etaMinutes = seededGuidance?.etaMinutes,
                        nextInstruction = seededGuidance?.instruction,
                        maneuverKey = seededGuidance?.maneuverKey
                    )
                }
            }
            "READY_TO_START" -> {
                if (snapshot.assignedDriverId != null && snapshot.assignedDriverId != driverId) {
                    currentPickupVerification = PickupVerificationState.Unverified
                    clearPickupPin(clearState = false)
                    _uiState.value = DriverTripUiState.Superseded(
                        trip = info,
                        reason = "Tài xế khác đã nhận chuyến này."
                    )
                } else {
                    _uiState.value = DriverTripUiState.ReadyToStart(
                        trip = info,
                        pickupVerificationState = currentPickupVerification,
                        pickupPin = pickupPinUiState(),
                        // Server fact only: an authorize-before-arrival Trip is
                        // READY_TO_START with no recorded arrival.
                        hasArrived = snapshot.arrivedAt != null,
                        canMarkArrived = arrivalAuthority(snapshot),
                        routePoints = seededRoutePoints,
                        routeState = seededRouteState,
                        remainingDistanceMeters = seededGuidance?.remainingDistanceMeters,
                        etaMinutes = seededGuidance?.etaMinutes,
                        nextInstruction = seededGuidance?.instruction,
                        maneuverKey = seededGuidance?.maneuverKey
                    )
                }
            }
            "IN_PROGRESS" -> {
                if (snapshot.assignedDriverId != null && snapshot.assignedDriverId != driverId) {
                    currentPickupVerification = PickupVerificationState.Unverified
                    _uiState.value = DriverTripUiState.Superseded(
                        trip = info,
                        reason = "Tài xế khác đã bắt đầu chuyến này."
                    )
                } else {
                    val tracking = trackingCoordinator?.trackingState?.value ?: TrackingState.Stopped
                    _uiState.value = DriverTripUiState.InProgress(
                        trip = info,
                        driverStatus = DriverStatus.ON_TRIP,
                        trackingState = tracking,
                        routePoints = seededRoutePoints,
                        routeState = seededRouteState,
                        remainingDistanceMeters = seededGuidance?.remainingDistanceMeters,
                        etaMinutes = seededGuidance?.etaMinutes,
                        nextInstruction = seededGuidance?.instruction,
                        maneuverKey = seededGuidance?.maneuverKey
                    )
                }
            }
            "COMPLETED" -> {
                if (snapshot.assignedDriverId != null && snapshot.assignedDriverId != driverId) {
                    currentPickupVerification = PickupVerificationState.Unverified
                    _uiState.value = DriverTripUiState.Superseded(
                        trip = info,
                        reason = "Tài xế khác đã hoàn thành chuyến này."
                    )
                } else {
                    // Render only the server-owned safe Payment projection.
                    val paymentState: PaymentReceiptState = snapshot.paymentReceiptState
                    val previousCash = (_uiState.value as? DriverTripUiState.Completed)?.cashCollection
                    val isCashTrip = snapshot.paymentMethod?.equals("CASH", ignoreCase = true) == true
                    val onlinePaid = snapshot.onlinePaid ||
                        paymentState is PaymentReceiptState.OnlinePaid
                    val cashCollected = !onlinePaid && isCashTrip && snapshot.cashCollected
                    val cashPendingCollection = !onlinePaid && isCashTrip && !snapshot.cashCollected
                    val collectedAmount = (paymentState as? PaymentReceiptState.CashCollected)
                        ?.collectedAmountMinor
                    _uiState.value = DriverTripUiState.Completed(
                        trip = info,
                        paymentState = paymentState,
                        rideCompletionText = "Chuyến đi đã hoàn tất.",
                        paymentStatusText = when {
                            onlinePaid -> "Đã thanh toán online"
                            cashCollected -> "Đã thu tiền mặt"
                            paymentState is PaymentReceiptState.Captured -> "Đã thanh toán"
                            paymentState is PaymentReceiptState.PendingCapture -> "Chờ quyết toán"
                            paymentState is PaymentReceiptState.PendingReview -> "Đang chờ duyệt thanh toán"
                            paymentState is PaymentReceiptState.CashPendingCollection -> "Chờ thu tiền mặt"
                            else -> "Không có thông tin thanh toán"
                        },
                        cashCollection = when {
                            // A prepaid trip structurally has no cash confirmation
                            // card; the screen renders the read-only online chip.
                            onlinePaid -> null
                            cashCollected -> DriverTripUiState.CashCollectionUiState.Confirmed(
                                collectedAmountMinor = collectedAmount,
                                confirmedAt = snapshot.cashCollectedAt
                                    ?: (paymentState as? PaymentReceiptState.CashCollected)?.confirmedAt
                            )
                            cashPendingCollection &&
                                previousCash is DriverTripUiState.CashCollectionUiState.Failed ->
                                previousCash
                            cashPendingCollection -> DriverTripUiState.CashCollectionUiState.Idle
                            else -> null
                        }
                    )
                }
            }
            "RECOVERING" -> {
                // Ride Rescue active: current assignment released (D-W11-04, D-W11-06)
                currentPickupVerification = PickupVerificationState.Unverified
                _uiState.value = DriverTripUiState.Superseded(
                    trip = info,
                    reason = "Chuyến đã được điều phối lại cho tài xế khác. Bạn không còn phụ trách chuyến này.",
                    recovering = true
                )
            }
            "CANCELLED", "CANCELED" -> {
                currentPickupVerification = PickupVerificationState.Unverified
                _uiState.value = DriverTripUiState.Superseded(
                    trip = info,
                    reason = "Chuyến đã bị huỷ. Bạn không cần thực hiện thêm thao tác."
                )
            }
            "MATCH_FAILED" -> {
                currentPickupVerification = PickupVerificationState.Unverified
                _uiState.value = DriverTripUiState.Superseded(
                    trip = info,
                    reason = "Không tìm được tài xế cho chuyến này. Chuyến đã đóng."
                )
            }
            else -> {
                _uiState.value = DriverTripUiState.Conflict(
                    message = DriverTripPresentation.conflictMessage(snapshot.state),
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
        // Two-way driver guidance: before pickup the route starts at the
        // driver's latest local fix and ends at the pickup; after START it
        // starts at that fix and ends at the dropoff. Falls back to the trip
        // endpoints when no local sample exists yet.
        val target = if (snapshot.state == "IN_PROGRESS") snapshot.dropoff else snapshot.pickup
        val driverFix = trackingCoordinator?.lastSample?.value
        val origin = driverFix?.let { GeoPoint(it.latitude, it.longitude) } ?: snapshot.pickup
        val endpoints = RouteEndpoints(origin, target)
        // Re-route only when the guidance target/state changes, a manual
        // refresh forces it, or the car actually moved ~300 m. Comparing the
        // full endpoints pair would re-route on every single fix because the
        // origin is the live position.
        val targetChanged = routeEndpoints?.dropoff != target
        val stateChanged = routeTriggerState != snapshot.state
        val moved = routeOrigin?.let { distanceMeters(it, origin) > ROUTE_RECOMPUTE_METERS } ?: true
        if (!force && !targetChanged && !stateChanged && !moved) return
        val repository = routeRepository
        if (repository == null) {
            routeEndpoints = null
            routeOrigin = null
            routeTriggerState = null
            routePoints = emptyList()
            routeDurationSeconds = null
            routeState = DriverTripUiState.DriverTripRouteState.Idle
            guidance = null
            lastGuidanceFix = null
            applyRouteToUiState()
            return
        }
        val endpointsChanged = routeEndpoints != endpoints
        routeEndpoints = endpoints
        routeOrigin = origin
        routeTriggerState = snapshot.state
        if (targetChanged) {
            // A different guidance target (pickup → dropoff) invalidates both
            // the previous geometry and its spoken maneuver identity.
            guidance = null
            lastGuidanceFix = null
            routeDurationSeconds = null
        }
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
            routeDurationSeconds = route?.durationSeconds?.takeIf { it > 0.0 }
            routeState = if (route != null) {
                DriverTripUiState.DriverTripRouteState.Loaded
            } else {
                DriverTripUiState.DriverTripRouteState.Unavailable
            }
            val fix = trackingCoordinator?.lastSample?.value
                ?.let { GeoPoint(it.latitude, it.longitude) }
            lastGuidanceFix = fix
            guidance = if (routeState == DriverTripUiState.DriverTripRouteState.Loaded) {
                fix?.let {
                    DriverGuidanceEngine.build(
                        points = routePoints,
                        fix = it,
                        routeDurationSeconds = routeDurationSeconds
                    )
                }
            } else {
                null
            }
            applyRouteToUiState()
        }
    }

    /**
     * Refreshes the banner projection for [fix] only after >50 m of movement;
     * the caller already filters to the four active guidance states.
     */
    private fun recomputeGuidance(fix: GeoPoint?) {
        if (fix == null || routeState != DriverTripUiState.DriverTripRouteState.Loaded ||
            routePoints.size < 2
        ) {
            if (guidance != null || lastGuidanceFix != null) {
                guidance = null
                lastGuidanceFix = null
                applyRouteToUiState()
            }
            return
        }
        val previous = lastGuidanceFix
        if (previous != null && distanceMeters(previous, fix) <= GUIDANCE_RECOMPUTE_METERS) return
        guidance = DriverGuidanceEngine.build(
            points = routePoints,
            fix = fix,
            routeDurationSeconds = routeDurationSeconds
        )
        lastGuidanceFix = fix
        applyRouteToUiState()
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
                routeState = routeState,
                remainingDistanceMeters = guidance?.remainingDistanceMeters,
                etaMinutes = guidance?.etaMinutes,
                nextInstruction = guidance?.instruction,
                maneuverKey = guidance?.maneuverKey
            )
            is DriverTripUiState.ReadyToStart -> _uiState.value = current.copy(
                routePoints = routePoints,
                routeState = routeState,
                remainingDistanceMeters = guidance?.remainingDistanceMeters,
                etaMinutes = guidance?.etaMinutes,
                nextInstruction = guidance?.instruction,
                maneuverKey = guidance?.maneuverKey
            )
            is DriverTripUiState.InProgress -> _uiState.value = current.copy(
                routePoints = routePoints,
                routeState = routeState,
                remainingDistanceMeters = guidance?.remainingDistanceMeters,
                etaMinutes = guidance?.etaMinutes,
                nextInstruction = guidance?.instruction,
                maneuverKey = guidance?.maneuverKey
            )
            else -> Unit
        }
    }

    private fun stopRoute() {
        routeGeneration++
        routeJob?.cancel()
        routeJob = null
        routeEndpoints = null
        routeOrigin = null
        routeTriggerState = null
        routePoints = emptyList()
        routeDurationSeconds = null
        routeState = DriverTripUiState.DriverTripRouteState.Idle
        guidance = null
        lastGuidanceFix = null
    }

    /**
     * Subscribes to the canonical Driver snapshot stream.
     *
     * This is the only snapshot channel this screen has: the Driver Trip screen
     * has no polling loop, so a stream that fails silently would freeze the
     * screen. Two consequences follow.
     *
     * 1. A source that reports [TripEventSource.isEventStreamAvailable] false is
     *    never subscribed, and an [UnsupportedOperationException] from a stream
     *    endpoint that turns out to be absent stops the loop instead of being
     *    retried with backoff for the life of the screen.
     * 2. The stream is a notification channel, never the authority. Every
     *    reconnect re-reads the canonical Driver Trip first, so a subscription
     *    that was down across a transition (arrival, start, cancellation) cannot
     *    resume into a stale view. Refetched and streamed snapshots share one
     *    monotonic-version fence, so a late event can never overwrite a newer
     *    snapshot.
     */
    private fun ensureEventStream(snapshot: TripSnapshot) {
        if (snapshot.state in EVENT_TERMINAL_STATES || snapshot.state == "RECOVERING") {
            stopEventStream()
            return
        }
        val source = tripRepository as? TripEventSource ?: return
        if (!source.isEventStreamAvailable) return
        if (eventJob?.isActive == true && eventTripId == snapshot.tripId) return
        stopEventStream()
        val tripId = snapshot.tripId
        val generation = ++streamGeneration
        eventTripId = tripId
        eventJob = viewModelScope.launch {
            var backoffMs = INITIAL_EVENT_BACKOFF_MS
            var readBeforeSubscribe = false
            while (isActive && generation == streamGeneration && !sessionInvalidated) {
                try {
                    if (readBeforeSubscribe) {
                        if (!reconcileDriverTrip(tripId, generation)) {
                            delay(backoffMs)
                            backoffMs = (backoffMs * 2).coerceAtMost(MAX_EVENT_BACKOFF_MS)
                            continue
                        }
                        if (!isActive || generation != streamGeneration || sessionInvalidated) break
                    }
                    source.events(tripId, asDriver = true).collect { event ->
                        if (!isActive || generation != streamGeneration) return@collect
                        backoffMs = INITIAL_EVENT_BACKOFF_MS
                        if (event is TripStreamEvent.Snapshot) {
                            applyStreamSnapshot(event.snapshot, generation)
                        }
                    }
                    // EOF may be the only cancellation signal. Read immediately,
                    // then reconnect if the Trip is still live. A failed read
                    // needs another attempt before the next subscription.
                    readBeforeSubscribe = !reconcileDriverTrip(tripId, generation)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: UnsupportedOperationException) {
                    break
                } catch (_: Exception) {
                    readBeforeSubscribe = true
                }
                if (!isActive || generation != streamGeneration || sessionInvalidated) break
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(MAX_EVENT_BACKOFF_MS)
            }
        }
    }

    /** Only a successful, current read may retire the stream or update the screen. */
    private suspend fun reconcileDriverTrip(tripId: String, generation: Long): Boolean {
        if (generation != streamGeneration || sessionInvalidated || isMutating) return false
        val result = try {
            tripRepository.getDriverTripById(tripId)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return false
        }
        if (result.isFailure || generation != streamGeneration || sessionInvalidated || isMutating) return false
        val snapshot = result.getOrNull()
        if (snapshot == null) {
            clearLostAssignment()
            return true
        }
        if (snapshot.tripId != tripId) return false
        applyStreamSnapshot(snapshot, generation)
        return true
    }

    private suspend fun applyStreamSnapshot(snapshot: TripSnapshot, generation: Long) {
        if (generation != streamGeneration || snapshot.tripId != eventTripId) return
        if (sessionInvalidated || isMutating) return
        // Monotonic fence over both arrival paths for this subscription: an SSE
        // frame that is older than the snapshot the reconnect refetch just
        // produced is a delayed notification, not newer truth.
        if (!acceptStreamedVersion(snapshot)) return
        lastKnownSnapshot = snapshot
        mapSnapshotToUiState(snapshot)
    }

    /**
     * Keeps the newest applied stream version for one Trip. Returns false when
     * [snapshot] is older than what this subscription already applied, which can
     * only happen when a refetch overtook a delayed event.
     */
    private fun acceptStreamedVersion(snapshot: TripSnapshot): Boolean {
        val current = lastKnownSnapshot
        if (current?.tripId == snapshot.tripId && snapshot.statusVersion < current.statusVersion) return false
        val sameTrip = snapshot.tripId == streamedSnapshotTripId
        if (sameTrip && snapshot.statusVersion < streamedSnapshotVersion) return false
        streamedSnapshotTripId = snapshot.tripId
        streamedSnapshotVersion = if (sameTrip) {
            maxOf(streamedSnapshotVersion, snapshot.statusVersion)
        } else {
            snapshot.statusVersion
        }
        return true
    }

    private fun clearLostAssignment() {
        lastKnownSnapshot = null
        currentPickupVerification = PickupVerificationState.Unverified
        verifiedAssignmentContext = null
        clearPickupPin(clearState = false)
        _chatUnreadCount.value = 0
        stopEventStream()
        stopRoute()
        _uiState.value = DriverTripUiState.Error(DRIVER_TRIP_NOT_ASSIGNED_MESSAGE)
    }

    private fun stopEventStream() {
        streamGeneration++
        eventJob?.cancel()
        eventJob = null
        eventTripId = null
        streamedSnapshotTripId = null
        streamedSnapshotVersion = Long.MIN_VALUE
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
        private val GUIDANCE_TRIP_STATES = setOf(
            "DRIVER_ACCEPTED", "DRIVER_ARRIVED", "READY_TO_START", "IN_PROGRESS"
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
