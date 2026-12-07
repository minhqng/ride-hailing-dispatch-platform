package dev.ridehailing.mobile.presentation.driver.offer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRef
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRepository
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptCommands
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptContext
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptContextRepository
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult
import dev.ridehailing.mobile.domain.driver.offer.CurrentDriverOffer
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferActionResult
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferAuthority
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferQuery
import dev.ridehailing.mobile.domain.trip.TripRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * State holder and ViewModel for Driver Offer query orchestration (D-W06-03 local foundation).
 *
 * Rules:
 * - Owns and exposes single immutable [StateFlow] of [DriverOfferUiState].
 * - Queries [DriverOfferRepository] at the domain abstraction boundary only.
 * - Prefers [DriverOfferAuthority] when the port is available: ONE reply then
 *   supplies the offer identity, the acceptance context and the display
 *   deadline, and all three are published in the same pass. The presence-only
 *   port cannot supply the last two and falls back to separate reads. Extra
 *   round trips between "the sheet is visible" and "Accept is live" are a
 *   measured product defect, not an optimisation.
 * - Result.success(ref) maps to [DriverOfferUiState.OfferReady].
 * - Result.success(null) maps to [DriverOfferUiState.NoCurrentOffer].
 * - Result.failure(error) maps to [DriverOfferUiState.Error] with user-safe message; NEVER maps to [DriverOfferUiState.NoCurrentOffer].
 * - While a query or refresh is in flight, concurrent refresh requests are ignored to ensure deterministic coroutine execution.
 * - Refresh preserves previous offer reference if currently in [DriverOfferUiState.OfferReady], or null otherwise.
 * - Reject/Expire are explicit server commands through [DriverOfferAuthority]; no local timer or
 *   deadline can produce an outcome. The screen may only request Expire after the displayed
 *   server deadline passes, and the server replies NotExpired when it still owns the offer.
 * - Contains zero wire contracts and zero DI/navigation mutations.
 */
class DriverOfferViewModel(
    private val driverOfferRepository: DriverOfferRepository,
    private val acceptCommands: DriverAcceptCommands? = null,
    private val acceptContextRepository: DriverAcceptContextRepository? = null,
    private val offerAuthority: DriverOfferAuthority? = null,
    /**
     * Optional canonical Trip read. Used ONLY to fill card values the server
     * published (fare, currency, coordinates); it never supplies offer
     * identity, a deadline or any acceptance authority.
     */
    private val tripRepository: TripRepository? = null
) : ViewModel() {
    private val _acceptState = MutableStateFlow<DriverAcceptUiState>(DriverAcceptUiState.Unavailable)
    val acceptState: StateFlow<DriverAcceptUiState> = _acceptState.asStateFlow()
    private val _actionState = MutableStateFlow<DriverOfferActionUiState>(DriverOfferActionUiState.Unavailable)
    val actionState: StateFlow<DriverOfferActionUiState> = _actionState.asStateFlow()
    /**
     * One exclusion domain for every server command this destination can issue
     * for the displayed offer: Accept, status check, pending replay, Reject and
     * Expire. One offer never has two contradictory user decisions in flight;
     * a second request is dropped by `tryLock`, never queued.
     */
    private val commandLock = Mutex()
    private val sessionGeneration = java.util.concurrent.atomic.AtomicLong()
    /**
     * A server-owned deadline that passed while another command owned
     * [commandLock].
     *
     * `LaunchedEffect(deadline)` in the screen fires exactly once per deadline
     * value, so an Expire dropped by `tryLock` is never re-issued. Keeping the
     * intent here and re-issuing it when the lock is released is what makes a
     * due expiry always either reported to the server or conclusively
     * reconciled. It is a single flag, not a queue: expiry is a property of the
     * one displayed offer, and re-entering `submitAction` re-checks availability
     * and re-takes the lock, so the deferred attempt can never race the command
     * that deferred it into a duplicate submission.
     */
    private var dueExpiryPending = false
    /**
     * Canonical Trip projection per discovered offer, so the watcher does not
     * re-read an unchanged trip every tick. Bounded by offers per session, the
     * same shape as the Home presentation's consumed-identity set.
     */
    private val offerDetailsCache = mutableMapOf<String, DriverOfferTripDetails>()
    private val removeInvalidation = acceptCommands?.addSessionInvalidationListener {
        sessionGeneration.incrementAndGet()
        _acceptState.value = DriverAcceptUiState.Outcome(DriverAcceptResult.SessionChanged)
        _actionState.value = DriverOfferActionUiState.SessionChanged
    }

    fun accept() {
        val ready = _acceptState.value as? DriverAcceptUiState.Ready ?: return
        val commands = acceptCommands ?: return
        if (!commandLock.tryLock()) return
        val generation = sessionGeneration.get()
        // Refusal bound only. When the server-owned window provably closed, do
        // not spend a round trip on a doomed command, and never synthesise an
        // expiry: report the authoritative refusal and let the watcher re-read.
        if (isPastServerDeadline()) {
            _acceptState.value = DriverAcceptUiState.Outcome(DriverAcceptResult.ContextUnavailable)
            // Released through the shared tail like every other command path, so a
            // due expiry that lost `tryLock` while this refusal held the lock is
            // still reported instead of being stranded with nothing left to drain it.
            releaseCommandLock()
            return
        }
        _acceptState.value = DriverAcceptUiState.Submitting
        viewModelScope.launch {
            try {
                // Submit the context the sheet already holds. Re-reading the current offer
                // here was a second GET plus two grant resolutions (measured: four ~2 s
                // resolutions per tap) spent on a staleness check the server performs
                // authoritatively inside the accept transaction - and one that cannot police
                // the gap it opens. A superseded reservation is refused there with 409
                // Conflict, which maps to the same offer-superseded exit.
                val result = commands.submit(ready.context)
                if (generation == sessionGeneration.get()) {
                    _acceptState.value = DriverAcceptUiState.Outcome(result)
                    if (result is DriverAcceptResult.Acknowledged || result is DriverAcceptResult.Unknown) {
                        val reconciled = commands.reconcileFor(ready.context)
                        if (generation == sessionGeneration.get()) _acceptState.value = DriverAcceptUiState.Outcome(
                            if (result is DriverAcceptResult.Acknowledged && reconciled is DriverAcceptResult.Unknown) result else reconciled
                        )
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (generation == sessionGeneration.get()) _acceptState.value = DriverAcceptUiState.Unavailable
            } finally {
                releaseCommandLock()
            }
        }
    }

    /**
     * True only when this device can prove the server's own window closed.
     *
     * The deadline is anchored to the reply's `serverTime` when the server sent
     * one, so a wrong device clock cannot widen or narrow it. When it did not,
     * the raw server instant is the only value available and is used as a
     * refusal bound only.
     */
    private fun isPastServerDeadline(): Boolean {
        val offer = (_actionState.value as? DriverOfferActionUiState.Available)?.offer ?: return false
        return offer.isPastLocalDeadline(Instant.now())
    }

    /** A status check is always read-only. */
    fun reconcileAccept() {
        val commands = acceptCommands ?: return
        if (!commandLock.tryLock()) return
        val generation = sessionGeneration.get()
        _acceptState.value = DriverAcceptUiState.Checking
        viewModelScope.launch {
            try {
                val context = acceptContextRepository?.currentContext()
                val result = if (context == null) commands.reconcile() else commands.reconcileFor(context)
                if (generation == sessionGeneration.get()) _acceptState.value = DriverAcceptUiState.Outcome(result)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (generation == sessionGeneration.get()) _acceptState.value = DriverAcceptUiState.Unavailable }
            finally {
                releaseCommandLock()
            }
        }
    }

    /** Explicit retry reuses the durable command only after the adapter rechecks canonical authority. */
    fun retryPendingAccept() {
        val commands = acceptCommands ?: return
        val outcome = _acceptState.value as? DriverAcceptUiState.Outcome ?: return
        if (!outcome.retryAvailable) return
        val pending = outcome.result as? DriverAcceptResult.Unknown ?: return
        if (!commandLock.tryLock()) return
        val generation = sessionGeneration.get()
        _acceptState.value = DriverAcceptUiState.Submitting
        viewModelScope.launch {
            try {
                val current = acceptContextRepository?.currentContext()
                val result = if (current == pending.attempt.context) commands.retryPending(current)
                    else DriverAcceptResult.ContextUnavailable
                if (generation == sessionGeneration.get()) _acceptState.value = DriverAcceptUiState.Outcome(
                    result, retryAvailable = result !is DriverAcceptResult.Unknown)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (generation == sessionGeneration.get()) _acceptState.value = DriverAcceptUiState.Outcome(
                    pending, retryAvailable = false)
            } finally {
                releaseCommandLock()
            }
        }
    }

    /**
     * Explicit reject request for the server-confirmed current offer. The
     * server decides the outcome; a local deadline is never consulted.
     *
     * Shares [commandLock] with Accept: an offer never carries two
     * contradictory decisions at once.
     */
    fun reject() = submitAction(DriverOfferAction.Reject)

    /**
     * Explicit expiry request. The UI may call this when the displayed
     * server-owned deadline passes, but the server alone decides [NotExpired]
     * or [DriverOfferActionResult.Expired].
     */
    fun expire() = submitAction(DriverOfferAction.Expire)

    private fun submitAction(action: DriverOfferAction) {
        val authority = offerAuthority ?: return
        val available = _actionState.value as? DriverOfferActionUiState.Available ?: return
        if (!commandLock.tryLock()) {
            // A due expiry must survive the lock it could not take. Accept holds
            // this lock across its POST and reconcile read, and the screen
            // never re-fires the same deadline, so dropping the intent here is
            // exactly the defect: the offer would be neither expired nor
            // reconciled. Reject is a user choice that the user can repeat, so
            // only expiry is remembered.
            if (action == DriverOfferAction.Expire) dueExpiryPending = true
            return
        }
        val generation = sessionGeneration.get()
        _actionState.value = when (action) {
            DriverOfferAction.Reject -> DriverOfferActionUiState.Rejecting
            DriverOfferAction.Expire -> DriverOfferActionUiState.Expiring
        }
        viewModelScope.launch {
            try {
                val result = when (action) {
                    DriverOfferAction.Reject -> authority.reject(available.offer)
                    DriverOfferAction.Expire -> authority.expire(available.offer)
                }
                if (generation == sessionGeneration.get()) {
                    _actionState.value = result.fold(
                        onSuccess = { outcome -> outcome.toUiState() },
                        onFailure = { DriverOfferActionUiState.ServerUnavailable }
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (generation == sessionGeneration.get()) {
                    _actionState.value = DriverOfferActionUiState.ServerUnavailable
                }
            } finally {
                releaseCommandLock()
            }
        }
    }

    /**
     * The single release tail for [commandLock].
     *
     * Every path that takes the lock releases it here, so no path can forget the
     * deferred expiry and leave the offer neither expired nor reconciled. A
     * refusal that needs no command never takes the lock at all, so it cannot be
     * the release that strands one.
     *
     * An acknowledged Accept is the conclusive resolution of this offer:
     * re-issuing a due expiry afterwards would be a contradictory command for a
     * Trip the Driver now owns. Any other outcome leaves the offer unresolved (a
     * Conflict, a stale reservation or an Unknown), which is exactly when the due
     * expiry must still reach the server.
     */
    private fun releaseCommandLock() {
        if (isOfferConclusivelyAccepted()) dueExpiryPending = false
        commandLock.unlock()
        runDeferredExpiryIfDue()
    }

    /**
     * Re-issues a due expiry that arrived while another command owned
     * [commandLock], then clears the intent before re-entering [submitAction] so
     * the nested release cannot drain it twice.
     *
     * The re-entry re-checks everything: no authority, no displayed offer, a
     * session change or a lock taken meanwhile all stop it, and the server
     * still decides the outcome (`OFFER_NOT_EXPIRED` / `STALE_OFFER` are
     * preserved as distinct states).
     */
    private fun runDeferredExpiryIfDue() {
        if (!dueExpiryPending) return
        dueExpiryPending = false
        submitAction(DriverOfferAction.Expire)
    }

    /** True only when the server confirmed this Driver owns the offer. */
    private fun isOfferConclusivelyAccepted(): Boolean =
        (_acceptState.value as? DriverAcceptUiState.Outcome)?.result is DriverAcceptResult.Acknowledged

    private fun DriverOfferActionResult.toUiState(): DriverOfferActionUiState = when (this) {
        DriverOfferActionResult.Rejected -> DriverOfferActionUiState.Rejected
        DriverOfferActionResult.Expired -> DriverOfferActionUiState.Expired
        DriverOfferActionResult.AlreadyResolved -> DriverOfferActionUiState.AlreadyResolved
        DriverOfferActionResult.Stale -> DriverOfferActionUiState.Stale
        DriverOfferActionResult.NotExpired -> DriverOfferActionUiState.NotExpired
        DriverOfferActionResult.SessionChanged -> DriverOfferActionUiState.SessionChanged
        DriverOfferActionResult.Unavailable -> DriverOfferActionUiState.ServerUnavailable
    }

    private enum class DriverOfferAction { Reject, Expire }

    override fun onCleared() { removeInvalidation?.invoke(); super.onCleared() }

    private val _uiState = MutableStateFlow<DriverOfferUiState>(DriverOfferUiState.Loading)
    val uiState: StateFlow<DriverOfferUiState> = _uiState.asStateFlow()

    private var activeJob: Job? = null

    init {
        loadOffer()
    }

    fun refresh() {
        if (commandLock.isLocked) return
        _acceptState.value = DriverAcceptUiState.Unavailable
        _actionState.value = DriverOfferActionUiState.Unavailable
        if (activeJob?.isActive == true) return

        val previousOffer: DriverOfferRef? = when (val current = _uiState.value) {
            is DriverOfferUiState.OfferReady -> current.offer
            is DriverOfferUiState.Refreshing -> current.previousOffer
            else -> null
        }
        _uiState.value = DriverOfferUiState.Refreshing(previousOffer = previousOffer)
        executeFetch()
    }

    fun retry() {
        refresh()
    }

    private fun loadOffer() {
        if (activeJob?.isActive == true) return

        _uiState.value = DriverOfferUiState.Loading
        executeFetch()
    }

    private fun executeFetch() {
        val generation = sessionGeneration.get()
        activeJob = viewModelScope.launch {
            // Prefer the full-authority port: ONE reply then supplies the offer
            // identity, the acceptance context and the display deadline. The
            // presence-only port is kept for fixtures and cannot supply the
            // latter two, so it falls back to a second read.
            val authority = offerAuthority
            if (authority != null) {
                authority.currentOffer().fold(
                    onSuccess = { query -> applyQuery(generation, query) },
                    onFailure = { error -> failLoad(generation, error) }
                )
            } else {
                driverOfferRepository.getCurrentOffer().fold(
                    onSuccess = { offer -> applyOffer(generation, offer) },
                    onFailure = { error -> failLoad(generation, error) }
                )
            }
        }
    }

    private fun failLoad(generation: Long, error: Throwable) {
        if (generation == sessionGeneration.get()) {
            _actionState.value = DriverOfferActionUiState.Unavailable
        }
        // The load message reaches the Driver's screen, so it carries a stable
        // user-facing category rather than the transport's own exception text.
        // Transport detail stays in the failure itself, where it is diagnosable
        // without being rendered into the UI.
        _uiState.value = DriverOfferUiState.Error(
            message = "Không thể tải ưu đãi ngay bây giờ. Kiểm tra kết nối và thử lại.",
            canRetry = true,
            cause = error
        )
    }

    /**
     * Projects ONE authoritative reply into every surface it governs.
     *
     * This is the D-1 repair. The card used to be published from the
     * presence-only read and `DriverAcceptUiState.Ready` then waited for a
     * SECOND `GET /driver-offers/current` (`acceptContextRepository
     * .currentContext()`), with a third in [syncActionOffer]. Each is a full
     * round trip, so on a real link the sheet was on screen and the Accept
     * control existed but stayed **disabled for ~7.2 s** — measured on trip
     * `6925ff58`: offer rendered at +14.5 s, Accept enabled at +21.7 s — which
     * consumed most of the 30 s reservation TTL before the Driver could act.
     *
     * Identity, acceptance context and the deadline now come from the same
     * reply in the same pass, so they cannot disagree and nothing stands
     * between "the offer is visible" and "the offer is actionable". Nothing is
     * invented: a value the reply does not carry stays absent.
     */
    private suspend fun applyQuery(generation: Long, query: DriverOfferQuery) {
        if (generation != sessionGeneration.get()) return
        when (query) {
            is DriverOfferQuery.Current -> {
                val offer = query.offer
                val tripId = offer.context.tripId
                // Published together and synchronously, from one reply.
                _uiState.value = DriverOfferUiState.OfferReady(
                    offer = DriverOfferRef(tripId),
                    details = offerDetailsCache[tripId]
                )
                _acceptState.value = if (acceptCommands != null) {
                    DriverAcceptUiState.Ready(offer.context)
                } else {
                    DriverAcceptUiState.Unavailable
                }
                _actionState.value = DriverOfferActionUiState.Available(offer)

                // A durable, unresolved command still owns the Accept surface
                // when one exists. It can only replace the prompt: the command
                // layer refuses a duplicate identity, so this can never enable a
                // second dispatch.
                if (reconcilePendingAccept(generation, offer.context)) return

                // Enrichment is deliberately NOT on the path to Ready: a Trip
                // read in front of it would reintroduce exactly the window this
                // repair removes.
                val details = detailsFor(tripId) ?: return
                if (generation != sessionGeneration.get()) return
                val current = _uiState.value
                if (current is DriverOfferUiState.OfferReady &&
                    current.offer.tripId == tripId &&
                    current.details != details
                ) {
                    _uiState.value = current.copy(details = details)
                }
            }
            DriverOfferQuery.Expired -> {
                _uiState.value = DriverOfferUiState.ExpiredConflict()
                _acceptState.value = DriverAcceptUiState.Unavailable
                _actionState.value = DriverOfferActionUiState.Unavailable
                reconcilePendingAccept(generation, null)
            }
            DriverOfferQuery.None -> {
                _uiState.value = DriverOfferUiState.NoCurrentOffer
                _acceptState.value = DriverAcceptUiState.Unavailable
                _actionState.value = DriverOfferActionUiState.Unavailable
                reconcilePendingAccept(generation, null)
            }
        }
    }

    /**
     * Presence-only projection: the port cannot supply the acceptance context or
     * the deadline, so both are read separately and nothing is invented.
     */
    private suspend fun applyOffer(generation: Long, offer: DriverOfferRef?) {
        if (generation != sessionGeneration.get()) return
        _uiState.value = if (offer != null) {
            DriverOfferUiState.OfferReady(offer = offer, details = detailsFor(offer.tripId))
        } else {
            DriverOfferUiState.NoCurrentOffer
        }
        val context = acceptContextRepository?.currentContext()
        if (generation != sessionGeneration.get()) return
        if (!reconcilePendingAccept(generation, context)) {
            _acceptState.value =
                if (context != null && context.tripId == offer?.tripId && acceptCommands != null) {
                    DriverAcceptUiState.Ready(context)
                } else {
                    // The server no longer confirms this offer (or this surface
                    // has no accept path). Withdraw the Accept control instead
                    // of leaving a Ready prompt for a reservation that is gone.
                    DriverAcceptUiState.Unavailable
                }
        }
        syncActionOffer(generation, offer)
    }

    /**
     * Reconciles a durable, unresolved Accept attempt for this server reply.
     * Returns true when the outcome owns the Accept surface, so the caller must
     * not overwrite it with a fresh Ready/Unavailable prompt.
     */
    private suspend fun reconcilePendingAccept(
        generation: Long,
        context: DriverAcceptContext?
    ): Boolean {
        val pending = if (context == null) acceptCommands?.reconcile()
            else acceptCommands?.reconcileFor(context)
        if (generation != sessionGeneration.get()) return true
        if (pending != null && pending != DriverAcceptResult.NoPendingOperation) {
            _acceptState.value = DriverAcceptUiState.Outcome(pending)
            return true
        }
        return false
    }

    /**
     * Re-reads the exact server offer before enabling lifecycle actions.
     * The repository reference alone carries no reservation identity, so this
     * query is the only source of the [CurrentDriverOffer] sent back with
     * Reject/Expire. Failure or a non-current reply disables the actions.
     */
    private suspend fun syncActionOffer(generation: Long, offer: DriverOfferRef?) {
        val authority = offerAuthority
        if (authority == null || offer == null) {
            if (generation == sessionGeneration.get()) {
                _actionState.value = DriverOfferActionUiState.Unavailable
            }
            return
        }
        try {
            val query = authority.currentOffer().getOrNull()
            if (generation != sessionGeneration.get()) return
            _actionState.value = if (
                query is DriverOfferQuery.Current && query.offer.context.tripId == offer.tripId
            ) {
                DriverOfferActionUiState.Available(query.offer)
            } else {
                DriverOfferActionUiState.Unavailable
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (generation == sessionGeneration.get()) {
                _actionState.value = DriverOfferActionUiState.Unavailable
            }
        }
    }

    /**
     * Optional canonical Trip read used only to enrich the card with values the
     * server actually published (fare, currency, coordinates). The offer
     * identity and every deadline still come from the offer authority; a null
     * read leaves the corresponding field absent so the sheet renders its
     * explicit placeholder instead of inventing a fare or an address.
     */
    private suspend fun detailsFor(tripId: String): DriverOfferTripDetails? {
        val repository = tripRepository ?: return null
        offerDetailsCache[tripId]?.let { return it }
        val snapshot = repository.getDriverTripById(tripId).getOrNull() ?: return null
        if (snapshot.tripId != tripId) return null
        val details = DriverOfferTripDetails(
            // The Trip contract publishes coordinates only; no address is ever
            // invented here, so these stay null and the sheet says so.
            pickupLabel = null,
            dropoffLabel = null,
            pickup = snapshot.pickup,
            dropoff = snapshot.dropoff,
            fareAmountMinor = snapshot.fareAmountMinor,
            fareCurrency = snapshot.fareCurrency,
            distanceMeters = null,
            etaSeconds = null
        )
        offerDetailsCache[tripId] = details
        return details
    }

    companion object {
        fun provideFactory(
            driverOfferRepository: DriverOfferRepository,
            acceptCommands: DriverAcceptCommands? = null,
            acceptContextRepository: DriverAcceptContextRepository? = null,
            offerAuthority: DriverOfferAuthority? = null,
            tripRepository: TripRepository? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return DriverOfferViewModel(
                    driverOfferRepository = driverOfferRepository,
                    acceptCommands = acceptCommands,
                    acceptContextRepository = acceptContextRepository,
                    offerAuthority = offerAuthority,
                    tripRepository = tripRepository
                ) as T
            }
        }
    }
}
