package dev.ridehailing.mobile.presentation.driver.offer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRef
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRepository
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptCommands
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptContextRepository
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult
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
 * - Contains zero command execution, zero timer or local expiration authority, zero wire contracts, and zero DI/navigation mutations.
 */
class DriverOfferViewModel(
    private val driverOfferRepository: DriverOfferRepository,
    private val acceptCommands: DriverAcceptCommands? = null,
    private val acceptContextRepository: DriverAcceptContextRepository? = null
) : ViewModel() {
    private val _acceptState = MutableStateFlow<DriverAcceptUiState>(DriverAcceptUiState.Unavailable)
    val acceptState: StateFlow<DriverAcceptUiState> = _acceptState.asStateFlow()
    private val commandLock = Mutex()
    private val sessionGeneration = java.util.concurrent.atomic.AtomicLong()
    private val removeInvalidation = acceptCommands?.addSessionInvalidationListener {
        sessionGeneration.incrementAndGet()
        _acceptState.value = DriverAcceptUiState.Outcome(DriverAcceptResult.SessionChanged)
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
                settle(commands, result, generation)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (generation == sessionGeneration.get()) _acceptState.value = DriverAcceptUiState.Unavailable
            } finally { commandLock.unlock() }
        }
    }

    /**
     * Explicit same-operation recovery for an uncertain Accept. The command layer
     * reconciles canonical state first and refuses to resend unless the original
     * reservation, round, Driver version and session authority still permit it.
     */
    fun retryAccept() {
        val commands = acceptCommands ?: return
        val outcome = _acceptState.value as? DriverAcceptUiState.Outcome ?: return
        val attempt = (outcome.result as? DriverAcceptResult.Unknown)?.attempt ?: return
        if (!commandLock.tryLock()) return
        val generation = sessionGeneration.get()
        _acceptState.value = DriverAcceptUiState.Submitting
        viewModelScope.launch {
            try {
                settle(commands, commands.retryPending(attempt.context), generation)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (generation == sessionGeneration.get()) _acceptState.value = DriverAcceptUiState.Unavailable
            } finally { commandLock.unlock() }
        }
    }

    private suspend fun settle(
        commands: DriverAcceptCommands,
        result: DriverAcceptResult,
        generation: Long
    ) {
        if (generation != sessionGeneration.get()) return
        _acceptState.value = DriverAcceptUiState.Outcome(result)
        if (result is DriverAcceptResult.Acknowledged || result is DriverAcceptResult.Unknown) {
            val reconciled = commands.reconcile()
            if (generation == sessionGeneration.get()) _acceptState.value = DriverAcceptUiState.Outcome(
                if (result is DriverAcceptResult.Acknowledged && reconciled is DriverAcceptResult.Unknown) result else reconciled
            )
        }
    }

    /** Explicit Retry checks canonical state; it never sends a second Accept. */
    fun reconcileAccept() {
        val commands = acceptCommands ?: return
        if (!commandLock.tryLock()) return
        val generation = sessionGeneration.get()
        _acceptState.value = DriverAcceptUiState.Checking
        viewModelScope.launch {
            try {
                val result = commands.reconcile()
                if (generation == sessionGeneration.get()) _acceptState.value = DriverAcceptUiState.Outcome(result)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (generation == sessionGeneration.get()) _acceptState.value = DriverAcceptUiState.Unavailable }
            finally { commandLock.unlock() }
        }
    }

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
                    val pending = acceptCommands?.reconcile()
                    if (generation != sessionGeneration.get()) return@launch
                    if (pending != null && pending != DriverAcceptResult.NoPendingOperation) {
                        _acceptState.value = DriverAcceptUiState.Outcome(pending)
                    } else if (context != null && context.tripId == offer?.tripId && acceptCommands != null) {
                        _acceptState.value = DriverAcceptUiState.Ready(context)
                    }
                },
                onFailure = { error ->
                    _uiState.value = DriverOfferUiState.Error(
                        message = error.message ?: "Failed to load driver offer.",
                        canRetry = true
                    )
                }
            )
        }
    }

    companion object {
        fun provideFactory(
            driverOfferRepository: DriverOfferRepository,
            acceptCommands: DriverAcceptCommands? = null,
            acceptContextRepository: DriverAcceptContextRepository? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return DriverOfferViewModel(
                    driverOfferRepository = driverOfferRepository,
                    acceptCommands = acceptCommands,
                    acceptContextRepository = acceptContextRepository
                ) as T
            }
        }
    }
}
