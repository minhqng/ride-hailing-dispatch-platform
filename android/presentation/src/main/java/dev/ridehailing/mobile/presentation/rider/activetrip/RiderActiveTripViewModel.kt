package dev.ridehailing.mobile.presentation.rider.activetrip

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ridehailing.mobile.domain.chat.ChatRepository
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.RouteRepository
import dev.ridehailing.mobile.domain.trip.SandboxPaymentError
import dev.ridehailing.mobile.domain.trip.SandboxPaymentException
import dev.ridehailing.mobile.domain.trip.SandboxPaymentStatus
import dev.ridehailing.mobile.domain.trip.TripEventSource
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.domain.trip.TripStreamEvent
import dev.ridehailing.mobile.presentation.geocode.PlaceLabelUiState
import dev.ridehailing.mobile.presentation.geocode.ReverseGeocoder
import dev.ridehailing.mobile.presentation.geocode.resolvePlaceLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.receiveAsFlow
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
    private val nowEpochMillis: () -> Long = { System.currentTimeMillis() },
    private val chatRepository: ChatRepository? = null,
    private val routeRepository: RouteRepository? = null
) : ViewModel() {

    private val _uiState =
        MutableStateFlow<RiderActiveTripUiState>(RiderActiveTripUiState.Loading)
    val uiState: StateFlow<RiderActiveTripUiState> = _uiState.asStateFlow()

    /** Server-derived unread count for the Trip chat button badge. */
    private val _chatUnreadCount = MutableStateFlow(0)
    val chatUnreadCount: StateFlow<Int> = _chatUnreadCount.asStateFlow()

    /**
     * Map overlay state: a road route only after a successful routing read and
     * a driver dot only after a successful 200 location read. Failure/404 keeps
     * both absent instead of drawing a straight line or a demo driver.
     */
    private val _mapState = MutableStateFlow(RiderActiveTripMapState())
    val mapState: StateFlow<RiderActiveTripMapState> = _mapState.asStateFlow()

    /**
     * Reverse-geocoded pickup/dropoff labels for the sheet/pill. Resolution is
     * independent of the canonical Trip state: a slow or failed label never
     * delays or rewrites the server snapshot, and no coordinate is shown when a
     * label is unavailable.
     */
    private val _placeLabels = MutableStateFlow(RiderActiveTripPlaceLabels())
    val placeLabels: StateFlow<RiderActiveTripPlaceLabels> = _placeLabels.asStateFlow()

    /**
     * Internal mock PSP (sandbox) observation state. Polling is driven by the
     * screen's RESUMED lifecycle loop; this ViewModel owns the 2s cadence's
     * window, deadline and every status transition.
     */
    private val _sandboxPayment =
        MutableStateFlow<SandboxPaymentUiState>(SandboxPaymentUiState.Idle)
    val sandboxPayment: StateFlow<SandboxPaymentUiState> = _sandboxPayment.asStateFlow()

    /**
     * One-shot checkout URL requests. A buffered channel keeps the URL until
     * the RESUMED screen consumes it, so a start answer that lands while the
     * app is backgrounded still opens exactly once on return.
     */
    private val _checkoutRequests = Channel<String>(capacity = Channel.BUFFERED)
    val checkoutRequests: Flow<String> = _checkoutRequests.receiveAsFlow()

    private var sandboxStartInFlight = false
    private var sandboxPollInFlight = false
    private var sandboxTripId: String? = null

    /**
     * Fences the sandbox start/poll coroutines against a screen stop. A start
     * answer that lands after ON_STOP must never revive the spinner or open a
     * browser the Rider did not ask for.
     */
    private var sandboxGeneration = 0L

    private var reverseGeocoder: ReverseGeocoder? = null
    private var placeLabelKey: PlaceLabelKey? = null
    private var placeLabelJob: Job? = null
    private var placeLabelGeneration = 0L

    private data class PlaceLabelKey(
        val pickup: GeoPoint?,
        val dropoff: GeoPoint?,
        val stops: List<GeoPoint> = emptyList()
    )

    /**
     * Server-owned Driver profile for the current assignment. Read once on
     * entry and once per canonical trip-state change (never on the poll tick);
     * a 404 hides the card instead of substituting identity.
     */
    private val _driverProfile = MutableStateFlow<DriverProfileUiState>(DriverProfileUiState.Unknown)
    val driverProfile: StateFlow<DriverProfileUiState> = _driverProfile.asStateFlow()

    private data class DriverProfileKey(
        val tripId: String,
        val state: String,
        val matchingRound: Int,
        val driverId: String,
    )

    private var driverProfileKey: DriverProfileKey? = null
    private var driverProfileJob: Job? = null
    private var driverProfileGeneration = 0L
    private var driverProfileDriverId: String? = null

    private var chatUnreadInFlight = false
    private var routeKey: RouteKey? = null
    private var routeJob: Job? = null
    private var routeGeneration = 0L
    private var driverLocationJob: Job? = null
    private var driverLocationInFlight = false
    private var driverLocationGeneration = 0L

    /**
     * Assignment identity the published or in-flight Driver-location read
     * belongs to. Built only from fields the canonical snapshot already
     * carries, so a coordinate can never outlive the assignment that produced
     * it (docs/05D §2.11: the marker is never the assignment authority).
     */
    private var driverLocationKey: DriverLocationKey? = null

    private data class DriverLocationKey(
        val tripId: String,
        val matchingRound: Int,
        val assignedDriverId: String,
        val reservationId: String,
    )

    private data class RouteKey(val pickup: GeoPoint, val dropoff: GeoPoint)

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

    /**
     * True while the canonical SSE channel is connected/collecting for the
     * current Trip. The screen uses it to pick the canonical poll interval:
     * a 15s safety fallback while SSE drives state, 5s when no healthy stream
     * is available. It is false for legacy/fixture repositories that do not
     * implement [TripEventSource].
     */
    private val _eventStreamActive = MutableStateFlow(false)
    val eventStreamActive: StateFlow<Boolean> = _eventStreamActive.asStateFlow()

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
     * Binds the shared reverse geocoder. Composition owns attachment (network
     * needs are injected); tests attach a fake. If a canonical Trip is already
     * on screen, its two endpoints are resolved immediately.
     */
    fun attachReverseGeocoder(geocoder: ReverseGeocoder) {
        reverseGeocoder = geocoder
        val info = lastKnownCanonical()?.trip ?: return
        ensurePlaceLabels(info.pickup, info.dropoff, info.stops, force = true)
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
        private val recoveryPreferencesRepository: RecoveryPreferencesRepository,
        private val chatRepository: ChatRepository? = null,
        private val routeRepository: RouteRepository? = null
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(RiderActiveTripViewModel::class.java)) {
                "RiderActiveTripViewModel.Factory can only create RiderActiveTripViewModel."
            }
            return RiderActiveTripViewModel(
                tripId = tripId,
                tripRepository = tripRepository,
                recoveryPreferencesRepository = recoveryPreferencesRepository,
                chatRepository = chatRepository,
                routeRepository = routeRepository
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
                if (!refreshInFlight && current != null &&
                    (!current.isTerminal() || current.isCompletedAwaitingCash())
                ) loadActiveTrip(current)
                // The screen's lifecycle-bound loop drives this call for the
                // whole live assignment: it refreshes the canonical snapshot and
                // reads the Driver's current location on the same tick. The
                // location read is gated by the shared live-assignment rule, so
                // ASSIGNED/ACCEPTED/READY_TO_START keep polling before Start and
                // only a terminal, matching or background screen is a no-op.
                pollDriverLocation()
            }
            is RiderActiveTripUiAction.ResourceInvalidated -> {
                if (action.tripId == lastKnownCanonical()?.trip?.tripId) refresh()
            }
            is RiderActiveTripUiAction.Refresh -> refresh()
            is RiderActiveTripUiAction.DismissError -> dismissTransientError()
            RiderActiveTripUiAction.StartSandboxPayment -> startSandboxPayment()
            RiderActiveTripUiAction.PollSandboxPayment -> pollSandboxPayment()
            RiderActiveTripUiAction.SandboxCheckoutUnavailable -> onSandboxCheckoutUnavailable()
            RiderActiveTripUiAction.SandboxScreenStopped -> onSandboxScreenStopped()
            RiderActiveTripUiAction.PollChatUnread -> pollChatUnread()
            RiderActiveTripUiAction.ClearChatUnread -> _chatUnreadCount.value = 0
        }
    }

    /**
     * Reads the server unread count only for a chat-eligible canonical Trip.
     * Failures are silent and keep the last badge; a closed chat clears it.
     */
    private fun pollChatUnread() {
        val repository = chatRepository ?: return
        if (chatUnreadInFlight) return
        val current = lastKnownCanonical()
        if (current == null || !current.isChatEligible()) {
            _chatUnreadCount.value = 0
            return
        }
        val trip = current.trip.tripId
        chatUnreadInFlight = true
        viewModelScope.launch {
            val result = repository.getUnread(trip)
            chatUnreadInFlight = false
            val unread = result.getOrNull()
            if (unread != null) {
                val latest = lastKnownCanonical()
                if (latest?.trip?.tripId == trip && latest.isChatEligible()) {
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

    /**
     * Starts (or replays) the sandbox session and hands the checkout URL to
     * the screen. Only a server PENDING/PAID answer advances the state; every
     * failure keeps a typed Vietnamese message and never a paid claim.
     */
    private fun startSandboxPayment() {
        val repository = tripRepository ?: return
        if (sandboxStartInFlight) return
        // A second start is only meaningful after a terminal/failed observation;
        // starting/pending/paid already own the current session.
        if (_sandboxPayment.value is SandboxPaymentUiState.Starting ||
            _sandboxPayment.value is SandboxPaymentUiState.AwaitingPayment ||
            _sandboxPayment.value is SandboxPaymentUiState.Paid
        ) {
            return
        }
        val canonical = lastKnownCanonical() ?: return
        if (!RiderActiveTripPresentation.canStartSandboxPayment(canonical)) return
        val tripId = canonical.trip.tripId
        val generation = ++sandboxGeneration
        sandboxStartInFlight = true
        _sandboxPayment.value = SandboxPaymentUiState.Starting
        viewModelScope.launch {
            val result = try {
                repository.startSandboxPayment(tripId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (generation != sandboxGeneration) return@launch
            sandboxStartInFlight = false
            val payment = result?.getOrNull()
            if (payment == null) {
                _sandboxPayment.value = SandboxPaymentUiState.Failed(
                    sandboxFailureMessage(result?.exceptionOrNull())
                )
                return@launch
            }
            when (payment.status) {
                SandboxPaymentStatus.PAID -> onSandboxPaid()
                SandboxPaymentStatus.PENDING -> {
                    val checkoutUrl = payment.checkoutUrl?.takeIf { it.isNotBlank() }
                    if (checkoutUrl == null) {
                        _sandboxPayment.value = SandboxPaymentUiState.Failed(
                            "Không nhận được đường dẫn cổng thanh toán. Vui lòng thử lại."
                        )
                        return@launch
                    }
                    sandboxTripId = tripId
                    _sandboxPayment.value =
                        SandboxPaymentUiState.AwaitingPayment(nowEpochMillis())
                    _checkoutRequests.trySend(checkoutUrl)
                }
                SandboxPaymentStatus.CANCELLED ->
                    _sandboxPayment.value = SandboxPaymentUiState.Cancelled
                SandboxPaymentStatus.EXPIRED ->
                    _sandboxPayment.value = SandboxPaymentUiState.Expired
                SandboxPaymentStatus.NONE,
                SandboxPaymentStatus.UNKNOWN ->
                    _sandboxPayment.value = SandboxPaymentUiState.Failed(
                        "Không tạo được phiên thanh toán online. Vui lòng thử lại."
                    )
            }
        }
    }

    /**
     * One status read per screen tick. The 5-minute window is measured from
     * the accepted PENDING start; a transient read failure keeps polling, a
     * typed terminal failure stops with honest copy.
     */
    private fun pollSandboxPayment() {
        val awaiting = _sandboxPayment.value as? SandboxPaymentUiState.AwaitingPayment ?: return
        if (sandboxPollInFlight) return
        val repository = tripRepository ?: return
        val tripId = sandboxTripId ?: return
        if (nowEpochMillis() - awaiting.startedAtMillis >= SANDBOX_POLL_WINDOW_MILLIS) {
            sandboxTripId = null
            _sandboxPayment.value = SandboxPaymentUiState.TimedOut
            return
        }
        sandboxPollInFlight = true
        val generation = sandboxGeneration
        viewModelScope.launch {
            val result = try {
                repository.sandboxPaymentStatus(tripId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (generation != sandboxGeneration) return@launch
            sandboxPollInFlight = false
            // A newer attempt/terminal state supersedes this read.
            if (_sandboxPayment.value !is SandboxPaymentUiState.AwaitingPayment) return@launch
            val payment = result?.getOrNull()
            if (payment == null) {
                val reason = (result?.exceptionOrNull() as? SandboxPaymentException)?.reason
                if (reason != null && reason !is SandboxPaymentError.Unavailable) {
                    sandboxTripId = null
                    _sandboxPayment.value = SandboxPaymentUiState.Failed(
                        sandboxFailureMessage(result?.exceptionOrNull())
                    )
                }
                // Unavailable/transport failures keep the pending session and
                // retry on the next tick until the 5-minute window closes.
                return@launch
            }
            when (payment.status) {
                SandboxPaymentStatus.PAID -> onSandboxPaid()
                SandboxPaymentStatus.CANCELLED -> {
                    sandboxTripId = null
                    _sandboxPayment.value = SandboxPaymentUiState.Cancelled
                }
                SandboxPaymentStatus.EXPIRED -> {
                    sandboxTripId = null
                    _sandboxPayment.value = SandboxPaymentUiState.Expired
                }
                SandboxPaymentStatus.NONE -> {
                    // The session disappeared server-side: stop claiming that a
                    // checkout is still pending and let the Rider start again.
                    sandboxTripId = null
                    _sandboxPayment.value = SandboxPaymentUiState.Failed(
                        "Phiên thanh toán không còn tồn tại. Vui lòng thử lại."
                    )
                }
                SandboxPaymentStatus.PENDING,
                SandboxPaymentStatus.UNKNOWN -> Unit
            }
        }
    }

    /** Server confirmation: stop polling and re-read the canonical Trip. */
    private fun onSandboxPaid() {
        sandboxTripId = null
        _sandboxPayment.value = SandboxPaymentUiState.Paid
        refresh()
    }

    private fun onSandboxCheckoutUnavailable() {
        if (_sandboxPayment.value !is SandboxPaymentUiState.AwaitingPayment &&
            _sandboxPayment.value !is SandboxPaymentUiState.Starting
        ) {
            return
        }
        sandboxTripId = null
        _sandboxPayment.value = SandboxPaymentUiState.Failed(
            "Không tìm thấy ứng dụng trình duyệt để mở cổng thanh toán."
        )
    }

    /**
     * ON_STOP: the browser (or any other screen) took the Rider away. The
     * sandbox observation is a client-only spinner, so it is dropped instead of
     * surviving the return; late start/poll answers are fenced by generation.
     * Trip payment truth itself is untouched and stays server-owned.
     */
    private fun onSandboxScreenStopped() {
        sandboxGeneration++
        sandboxTripId = null
        sandboxStartInFlight = false
        sandboxPollInFlight = false
        if (_sandboxPayment.value != SandboxPaymentUiState.Idle) {
            _sandboxPayment.value = SandboxPaymentUiState.Idle
        }
    }

    /**
     * A canonical snapshot that already proves settlement (paid/collected) or a
     * terminal end makes any pending sandbox observation stale: drop it so the
     * "Đang chờ thanh toán…" chip cannot outlive the truth.
     */
    private fun clearSandboxIfSettledByTrip(state: RiderActiveTripUiState.Canonical) {
        val pending = _sandboxPayment.value is SandboxPaymentUiState.AwaitingPayment ||
            _sandboxPayment.value is SandboxPaymentUiState.Starting
        if (!pending) return
        val info = state.trip
        val settled = RiderActiveTripPresentation.isOnlinePaid(info) ||
            RiderActiveTripPresentation.isCashCollected(info) ||
            state is RiderActiveTripUiState.Cancelled ||
            state is RiderActiveTripUiState.MatchFailed
        if (!settled) return
        sandboxGeneration++
        sandboxTripId = null
        sandboxStartInFlight = false
        sandboxPollInFlight = false
        _sandboxPayment.value = SandboxPaymentUiState.Idle
    }

    /** Typed sandbox failure → deterministic Vietnamese copy, never raw wire text. */
    private fun sandboxFailureMessage(error: Throwable?): String =
        when (val reason = (error as? SandboxPaymentException)?.reason) {
            SandboxPaymentError.Disabled ->
                "Thanh toán online đang tắt trong bản này."
            SandboxPaymentError.NotApplicable ->
                "Chuyến này không thể thanh toán online."
            SandboxPaymentError.TripNotFound ->
                "Không tìm thấy chuyến đi đang diễn ra."
            is SandboxPaymentError.Unavailable ->
                if ((error as? SandboxPaymentException)?.error is AppError.NetworkUnavailable) {
                    "Không kết nối được cổng thanh toán. Vui lòng thử lại."
                } else {
                    "Không thể thanh toán online. Vui lòng thử lại."
                }
            null ->
                "Không thể bắt đầu thanh toán online. Vui lòng thử lại."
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
                        "Chưa xác nhận được việc huỷ. Kiểm tra lại chuyến đi.", confirmed.lastKnown)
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
                    "Chưa xác nhận được việc huỷ. Kiểm tra lại chuyến đi.", confirmed.lastKnown)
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
                        message = "Không tìm thấy chuyến đi đang diễn ra. Chuyến có thể đã kết thúc, " +
                            "đã bị huỷ hoặc thuộc phiên khác.",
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
        if (mapped is RiderActiveTripUiState.Canonical) {
            clearSandboxIfSettledByTrip(mapped)
        }
        // Labels are a presentation-only supplement: they never gate the
        // canonical state and are rebuilt only when the endpoint pair changes
        // (or on an explicit refresh).
        ensurePlaceLabels(
            pickup = snapshot.pickup,
            dropoff = snapshot.dropoff,
            stops = snapshot.stops,
            force = refreshPickupPin
        )
        if (mapped is RiderActiveTripUiState.Canonical) {
            ensureDriverProfile(mapped, force = refreshPickupPin)
        } else {
            clearDriverProfile()
        }
        // Route loading is independent of Trip polling: one read per canonical
        // pickup/dropoff pair, retried only by an explicit Refresh after a
        // failure. A failed route leaves the markers visible without a line.
        ensureRoute(snapshot, force = refreshPickupPin)
        // Location polling is driven by the screen's lifecycle-bound Poll loop
        // for as long as the canonical Trip holds a live assignment, and the
        // point itself is kept only while that assignment identity survives.
        // A refreshing snapshot for the same assignment must not hide the
        // assigned Driver or invalidate a read already in flight; replacement,
        // loss, an ineligible/terminal state or a different Trip must.
        retainDriverLocationFor(mapped)
        if (mapped is RiderActiveTripUiState.Canonical && mapped.isTerminal()) {
            // Server-confirmed end of the active Trip: clear the recovery
            // marker under the established verified rule, only when current.
            _chatUnreadCount.value = 0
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
     * previous polling-only behavior is preserved.
     *
     * A source that reports [TripEventSource.isEventStreamAvailable] false is
     * never subscribed: its only possible outcome is a failure, and retrying it
     * with backoff would keep the screen off the polling fallback for good.
     *
     * The stream is a notification channel, never the authority. On every
     * reconnect the canonical snapshot is re-read so a subscription that was
     * down across a state change cannot be resumed into a stale view. Events and
     * refetches both flow through [acceptSnapshot], whose StatusVersion fence
     * makes a late event unable to overwrite a newer snapshot.
     *
     * Reconnect uses bounded exponential backoff; a terminal snapshot cancels
     * the stream.
     */
    private fun ensureEventStream(snapshot: TripSnapshot) {
        if (snapshot.state in TERMINAL_STATES) {
            stopEventStream()
            return
        }
        val source = tripRepository as? TripEventSource
        if (source == null || !source.isEventStreamAvailable) {
            _eventStreamActive.value = false
            return
        }
        if (eventJob?.isActive == true && eventTripId == snapshot.tripId) return
        stopEventStream()
        val tripId = snapshot.tripId
        val generation = ++streamGeneration
        eventTripId = tripId
        eventJob = viewModelScope.launch {
            var backoffMs = INITIAL_EVENT_BACKOFF_MS
            var hasSubscribed = false
            while (isActive && generation == streamGeneration) {
                try {
                    if (hasSubscribed) refetchCanonicalBeforeReconnect(tripId, generation)
                    hasSubscribed = true
                    if (generation == streamGeneration) {
                        _eventStreamActive.value = true
                    }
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
                    if (generation == streamGeneration) {
                        _eventStreamActive.value = false
                    }
                    break
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: UnsupportedOperationException) {
                    // The transport has no stream endpoint after all: reconnect
                    // can never succeed, so stop and leave the polling fallback
                    // in charge instead of spinning.
                    if (generation == streamGeneration) {
                        _eventStreamActive.value = false
                    }
                    break
                } catch (_: Exception) {
                    if (generation == streamGeneration) {
                        _eventStreamActive.value = false
                    }
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(MAX_EVENT_BACKOFF_MS)
                }
            }
        }
    }

    /**
     * Authoritative re-read issued once per reconnect, before resubscribing.
     *
     * The refetch is not a second source of truth: it produces a snapshot that
     * goes through the same [acceptSnapshot] StatusVersion fence as an event, so
     * whichever value is newer wins regardless of arrival order. A failed
     * refetch is not fatal - the resubscribe still happens, and the polling
     * fallback keeps running.
     */
    private suspend fun refetchCanonicalBeforeReconnect(tripId: String, generation: Long) {
        val repository = tripRepository ?: return
        val snapshot = try {
            repository.getTripById(tripId).getOrNull()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return
        if (generation != streamGeneration || snapshot.tripId != tripId) return
        applyStreamSnapshot(snapshot, generation)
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
        if (_eventStreamActive.value) {
            _eventStreamActive.value = false
        }
    }

    /**
     * Resolves the two real endpoints once per pickup/dropoff pair. The shared
     * cache makes a repeated poll free, and a generation fence drops any late
     * result after a newer pair (or an explicit refresh) replaced this one.
     */
    private fun ensurePlaceLabels(
        pickup: GeoPoint?,
        dropoff: GeoPoint?,
        stops: List<GeoPoint> = emptyList(),
        force: Boolean
    ) {
        if (pickup == null && dropoff == null && stops.isEmpty()) {
            clearPlaceLabels()
            return
        }
        val key = PlaceLabelKey(pickup = pickup, dropoff = dropoff, stops = stops)
        if (!force && key == placeLabelKey) return
        placeLabelKey = key
        placeLabelJob?.cancel()
        val generation = ++placeLabelGeneration

        val geocoder = reverseGeocoder
        if (geocoder == null) {
            // No real geocoder attached: keep the neutral stop-name fallback.
            _placeLabels.value = RiderActiveTripPlaceLabels(
                pickup = pickup?.let { PlaceLabelUiState.Unavailable },
                dropoff = dropoff?.let { PlaceLabelUiState.Unavailable },
                stops = stops.map { PlaceLabelUiState.Unavailable }
            )
            return
        }

        _placeLabels.value = RiderActiveTripPlaceLabels(
            pickup = pickup?.let { PlaceLabelUiState.Loading },
            dropoff = dropoff?.let { PlaceLabelUiState.Loading },
            stops = stops.map { PlaceLabelUiState.Loading }
        )
        placeLabelJob = viewModelScope.launch {
            val pickupState = pickup?.let { resolvePlaceLabel(geocoder, it) }
            if (generation != placeLabelGeneration) return@launch
            val dropoffState = dropoff?.let { resolvePlaceLabel(geocoder, it) }
            if (generation != placeLabelGeneration) return@launch
            val stopStates = stops.map { stop ->
                val state = resolvePlaceLabel(geocoder, stop)
                if (generation != placeLabelGeneration) return@launch
                state
            }
            _placeLabels.value = RiderActiveTripPlaceLabels(
                pickup = pickupState,
                dropoff = dropoffState,
                stops = stopStates
            )
        }
    }

    private fun clearPlaceLabels() {
        placeLabelGeneration++
        placeLabelJob?.cancel()
        placeLabelJob = null
        placeLabelKey = null
        if (_placeLabels.value != RiderActiveTripPlaceLabels()) {
            _placeLabels.value = RiderActiveTripPlaceLabels()
        }
    }

    /**
     * Loads the real road route once per pickup/dropoff pair. The map never
     * receives a locally interpolated fallback: [RiderTripRouteState.Unavailable]
     * keeps `routePoints` empty so the UI can show markers only.
     */
    private fun ensureRoute(snapshot: TripSnapshot, force: Boolean) {
        val repository = routeRepository ?: return
        val key = RouteKey(snapshot.pickup, snapshot.dropoff)
        if (!force && key == routeKey) return
        val previousKey = routeKey
        routeKey = key
        routeJob?.cancel()
        val generation = ++routeGeneration
        val current = _mapState.value
        _mapState.value = current.copy(
            routePoints = if (previousKey == key) current.routePoints else emptyList(),
            routeState = RiderTripRouteState.Loading
        )
        routeJob = viewModelScope.launch {
            val result = try {
                repository.getRoute(key.pickup, key.dropoff)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (generation != routeGeneration || key != routeKey) return@launch
            val route = result?.getOrNull()
            _mapState.value = _mapState.value.copy(
                routePoints = route?.points ?: emptyList(),
                routeState = if (route != null) {
                    RiderTripRouteState.Loaded
                } else {
                    RiderTripRouteState.Unavailable
                }
            )
        }
    }

    /**
     * Reads the Rider-visible Driver profile once per trip entry and once per
     * canonical state change. Repeated polls carry the same key and never
     * issue a profile request. A manual refresh or an assignment change forces
     * a new authenticated read. 404 hides the card; transient failure keeps a
     * still-valid loaded profile for the same driver, otherwise hides it.
     */
    private fun ensureDriverProfile(
        state: RiderActiveTripUiState.Canonical,
        force: Boolean
    ) {
        val repository = tripRepository ?: return
        val info = state.trip
        val driverId = info.assignedDriverId?.takeIf { it.isNotBlank() }
        if (!RiderActiveTripPresentation.profileEligible(state) || driverId == null) {
            clearDriverProfile()
            return
        }
        val key = DriverProfileKey(
            tripId = info.tripId,
            state = info.state,
            matchingRound = info.matchingRound,
            driverId = driverId
        )
        if (!force && key == driverProfileKey) return
        driverProfileKey = key
        driverProfileJob?.cancel()
        val generation = ++driverProfileGeneration
        val identityChanged = driverProfileDriverId != null && driverProfileDriverId != driverId
        if (_driverProfile.value !is DriverProfileUiState.Loaded || identityChanged) {
            _driverProfile.value = DriverProfileUiState.Loading
        }
        driverProfileJob = viewModelScope.launch {
            val result = try {
                repository.getDriverProfile(key.tripId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (generation != driverProfileGeneration || key != driverProfileKey) return@launch
            val profile = result?.getOrNull()
            when {
                profile != null -> {
                    driverProfileDriverId = profile.driverId
                    _driverProfile.value = DriverProfileUiState.Loaded(profile)
                }
                result != null && result.isSuccess -> {
                    driverProfileDriverId = null
                    _driverProfile.value = DriverProfileUiState.Unavailable
                }
                else -> {
                    val current = _driverProfile.value
                    val keepLoaded = current is DriverProfileUiState.Loaded &&
                        current.profile.driverId == driverId
                    if (!keepLoaded) {
                        driverProfileDriverId = null
                        _driverProfile.value = DriverProfileUiState.Failed
                    }
                }
            }
        }
    }

    private fun clearDriverProfile() {
        driverProfileGeneration++
        driverProfileJob?.cancel()
        driverProfileJob = null
        driverProfileKey = null
        driverProfileDriverId = null
        if (_driverProfile.value !is DriverProfileUiState.Unknown) {
            _driverProfile.value = DriverProfileUiState.Unknown
        }
    }

    /**
     * True while the canonical Trip still holds a live assignment the Rider is
     * allowed to locate.
     *
     * The current-assignment driver-location read is authorized for every
     * non-terminal assigned Trip (`DriverLocationEndpoints.TryGetLiveDriverId`
     * rejects only terminal states), and the map band already draws the marker
     * for every canonical state. Gating the poll on IN_PROGRESS alone therefore
     * hid the approaching Driver for the whole pickup phase — the one phase
     * where "where is my Driver" is the question — while the server was ready to
     * answer. Matching and the terminal/recovery states stay excluded: they carry
     * no live assignment to locate.
     *
     * One definition, used by the pre-read gate, the completion recheck and the
     * snapshot-retention path, so those three can never disagree about which
     * states are eligible.
     */
    private fun hasLiveDriverAssignment(state: RiderActiveTripUiState.Canonical?): Boolean =
        when (state) {
            is RiderActiveTripUiState.Assigned,
            is RiderActiveTripUiState.Accepted,
            is RiderActiveTripUiState.ReadyToStart,
            is RiderActiveTripUiState.InProgress -> true
            else -> false
        }

    /**
     * Assignment identity a Driver-location read may be started under, or null
     * when no live assignment is locatable. Only fields the canonical snapshot
     * already carries are used, so no identity is invented.
     */
    private fun driverLocationKeyOf(state: RiderActiveTripUiState.Canonical?): DriverLocationKey? {
        val current = state?.takeIf { hasLiveDriverAssignment(it) } ?: return null
        val trip = current.trip
        val driverId = trip.assignedDriverId?.takeIf { it.isNotBlank() } ?: return null
        val reservationId = trip.reservationId?.takeIf { it.isNotBlank() } ?: return null
        return DriverLocationKey(
            tripId = trip.tripId,
            matchingRound = trip.matchingRound,
            assignedDriverId = driverId,
            reservationId = reservationId,
        )
    }

    /**
     * Keeps the published Driver location and any in-flight read only while the
     * refreshed snapshot still carries the same eligible assignment identity.
     * Assignment replacement, assignment loss, an ineligible or terminal state
     * and a different Trip all invalidate both.
     */
    private fun retainDriverLocationFor(state: RiderActiveTripUiState) {
        val next = driverLocationKeyOf(state as? RiderActiveTripUiState.Canonical)
        if (next == driverLocationKey) return
        clearDriverLocation()
        driverLocationKey = next
    }

    private fun pollDriverLocation() {
        val identity = driverLocationKeyOf(lastKnownCanonical())
        if (identity == null) {
            clearDriverLocation()
            return
        }
        val repository = tripRepository ?: return
        if (driverLocationInFlight) return
        val generation = ++driverLocationGeneration
        driverLocationKey = identity
        driverLocationInFlight = true
        driverLocationJob = viewModelScope.launch {
            val result = try {
                repository.getDriverLocation(identity.tripId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            driverLocationInFlight = false
            if (generation != driverLocationGeneration) return@launch
            // The read publishes only under the identity it was started with.
            // A result returned after a replacement, a loss, a terminal
            // transition or a different Trip must never revive a coordinate.
            if (driverLocationKeyOf(lastKnownCanonical()) != identity) {
                hideDriverLocation()
                return@launch
            }
            val point = result?.getOrNull()
            // A coordinate carrying another Driver's identity is stale by
            // definition: assignment identity is server-owned (docs/00 §4.4).
            if (point != null && point.driverId != identity.assignedDriverId) {
                hideDriverLocation()
                return@launch
            }
            // success(null) is the 404 unavailable case; failure is hidden too.
            _mapState.value = _mapState.value.copy(driverLocation = point)
        }
    }

    private fun hideDriverLocation() {
        if (_mapState.value.driverLocation != null) {
            _mapState.value = _mapState.value.copy(driverLocation = null)
        }
    }

    private fun clearDriverLocation() {
        driverLocationGeneration++
        driverLocationJob?.cancel()
        driverLocationJob = null
        driverLocationInFlight = false
        driverLocationKey = null
        hideDriverLocation()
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
            _chatUnreadCount.value = 0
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
            is AppError.Conflict, is AppError.Validation, is AppError.CapabilityUnavailable, null ->
                RiderActiveTripUiState.Inconsistent(
                    message = error?.message
                        ?: "Không thể tải trạng thái chuyến đi hiện tại.",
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

    /**
     * A completed cash trip keeps refreshing until the Driver's collection is
     * recorded, so the receipt line leaves "chờ thu tiền mặt" without a manual
     * refresh. Any other terminal state stays final.
     */
    private fun RiderActiveTripUiState.Canonical.isCompletedAwaitingCash(): Boolean =
        this is RiderActiveTripUiState.Completed &&
            RiderActiveTripPresentation.isCashAwaitingCollection(trip)

    private fun RiderActiveTripUiState.Canonical.isTerminal(): Boolean =
        this is RiderActiveTripUiState.Completed ||
            this is RiderActiveTripUiState.Cancelled ||
            this is RiderActiveTripUiState.MatchFailed

    /**
     * Chat is only open server-side for an assigned/active Trip; MATCHING,
     * RECOVERING and terminal states must not poll a badge.
     */
    private fun RiderActiveTripUiState.Canonical.isChatEligible(): Boolean =
        this is RiderActiveTripUiState.Assigned ||
            this is RiderActiveTripUiState.Accepted ||
            this is RiderActiveTripUiState.ReadyToStart ||
            this is RiderActiveTripUiState.InProgress

    override fun onCleared() {
        stopEventStream()
        routeGeneration++
        routeJob?.cancel()
        routeJob = null
        clearDriverLocation()
        clearDriverProfile()
        clearPlaceLabels()
        sandboxGeneration++
        sandboxTripId = null
        sandboxStartInFlight = false
        sandboxPollInFlight = false
        super.onCleared()
    }

    private companion object {
        const val INITIAL_EVENT_BACKOFF_MS = 1_000L
        const val MAX_EVENT_BACKOFF_MS = 15_000L
        const val CHAT_CLOSED_CODE = "CHAT_CLOSED"
        const val SANDBOX_POLL_WINDOW_MILLIS = 5 * 60 * 1_000L
        val TERMINAL_STATES = setOf("COMPLETED", "CANCELLED", "MATCH_FAILED")
    }
}
