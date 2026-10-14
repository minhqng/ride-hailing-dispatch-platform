package dev.ridehailing.mobile.presentation.driver.offer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRef
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRepository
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
    private val driverOfferRepository: DriverOfferRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow<DriverOfferUiState>(DriverOfferUiState.Loading)
    val uiState: StateFlow<DriverOfferUiState> = _uiState.asStateFlow()

    private var activeJob: Job? = null

    init {
        loadOffer()
    }

    fun refresh() {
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
        activeJob = viewModelScope.launch {
            driverOfferRepository.getCurrentOffer().fold(
                onSuccess = { offer ->
                    _uiState.value = if (offer != null) {
                        DriverOfferUiState.OfferReady(offer = offer)
                    } else {
                        DriverOfferUiState.NoCurrentOffer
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
            driverOfferRepository: DriverOfferRepository
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return DriverOfferViewModel(
                    driverOfferRepository = driverOfferRepository
                ) as T
            }
        }
    }
}
