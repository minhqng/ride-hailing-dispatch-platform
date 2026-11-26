package dev.ridehailing.mobile.presentation.driver.offer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRef
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRepository
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptCommands
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptContextRepository
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult
import dev.ridehailing.mobile.domain.driver.offer.CurrentDriverOffer
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferActionResult
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferAuthority
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferQuery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * State holder and ViewModel for Driver Offer query orchestration (D-W06-03 local foundation).
 *
 * Rules:
 * - Owns and exposes single immutable [StateFlow] of [DriverOfferUiState].
 * - Queries [DriverOfferRepository] at the domain abstraction boundary only.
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
    private val offerAuthority: DriverOfferAuthority? = null
) : ViewModel() {
    private val _acceptState = MutableStateFlow<DriverAcceptUiState>(DriverAcceptUiState.Unavailable)
    val acceptState: StateFlow<DriverAcceptUiState> = _acceptState.asStateFlow()
    private val _actionState = MutableStateFlow<DriverOfferActionUiState>(DriverOfferActionUiState.Unavailable)
    val actionState: StateFlow<DriverOfferActionUiState> = _actionState.asStateFlow()
    private val commandLock = Mutex()
    private val actionLock = Mutex()
    private val sessionGeneration = java.util.concurrent.atomic.AtomicLong()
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
        _acceptState.value = DriverAcceptUiState.Submitting
        viewModelScope.launch {
            try {
                val current = acceptContextRepository?.currentContext()
                val result = if (current != ready.context) DriverAcceptResult.ContextUnavailable else commands.submit(current)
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
            } finally { commandLock.unlock() }
        }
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
            finally { commandLock.unlock() }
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
            } finally { commandLock.unlock() }
        }
    }

    /**
     * Explicit reject request for the server-confirmed current offer. The
     * server decides the outcome; a local deadline is never consulted.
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
        if (!actionLock.tryLock()) return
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
                actionLock.unlock()
            }
        }
    }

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
        if (commandLock.isLocked || actionLock.isLocked) return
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
            driverOfferRepository.getCurrentOffer().fold(
                onSuccess = { offer ->
                    if (generation != sessionGeneration.get()) return@launch
                    _uiState.value = if (offer != null) {
                        DriverOfferUiState.OfferReady(offer = offer)
                    } else {
                        DriverOfferUiState.NoCurrentOffer
                    }
                    val context = acceptContextRepository?.currentContext()
                    val pending = if (context == null) acceptCommands?.reconcile()
                        else acceptCommands?.reconcileFor(context)
                    if (generation != sessionGeneration.get()) return@launch
                    if (pending != null && pending != DriverAcceptResult.NoPendingOperation) {
                        _acceptState.value = DriverAcceptUiState.Outcome(pending)
                    } else if (context != null && context.tripId == offer?.tripId && acceptCommands != null) {
                        _acceptState.value = DriverAcceptUiState.Ready(context)
                    }
                    syncActionOffer(generation, offer)
                },
                onFailure = { error ->
                    if (generation == sessionGeneration.get()) {
                        _actionState.value = DriverOfferActionUiState.Unavailable
                    }
                    _uiState.value = DriverOfferUiState.Error(
                        message = error.message ?: "Failed to load driver offer.",
                        canRetry = true
                    )
                }
            )
        }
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

    companion object {
        fun provideFactory(
            driverOfferRepository: DriverOfferRepository,
            acceptCommands: DriverAcceptCommands? = null,
            acceptContextRepository: DriverAcceptContextRepository? = null,
            offerAuthority: DriverOfferAuthority? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return DriverOfferViewModel(
                    driverOfferRepository = driverOfferRepository,
                    acceptCommands = acceptCommands,
                    acceptContextRepository = acceptContextRepository,
                    offerAuthority = offerAuthority
                ) as T
            }
        }
    }
}
