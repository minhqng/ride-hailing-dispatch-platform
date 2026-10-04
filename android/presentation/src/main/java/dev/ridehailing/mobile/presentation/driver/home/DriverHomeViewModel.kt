package dev.ridehailing.mobile.presentation.driver.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * State holder and ViewModel for Driver Home shell (D-W03-M01, docs/02 §3.1).
 *
 * Rules:
 * - Does NOT claim OFFLINE as authoritative backend Driver status while Member B's contract is pending.
 * - Truthfully reports service status as unavailable without claiming fake online/offline state.
 * - Does NOT initiate location permissions, GPS, or foreground services in W3.
 */
class DriverHomeViewModel : ViewModel() {

    private val _uiState = MutableStateFlow<DriverHomeUiState>(DriverHomeUiState.Loading)
    val uiState: StateFlow<DriverHomeUiState> = _uiState.asStateFlow()

    init {
        loadDriverState()
    }

    fun onAction(action: DriverHomeUiAction) {
        when (action) {
            is DriverHomeUiAction.Refresh -> loadDriverState()
            is DriverHomeUiAction.DismissError -> {
                _uiState.value = DriverHomeUiState.Content()
            }
        }
    }

    private fun loadDriverState() {
        viewModelScope.launch {
            _uiState.value = DriverHomeUiState.Loading
            // In W3, backend Driver dispatch service is pending from Member B.
            // Truthfully report dispatch service as unavailable rather than fabricating OFFLINE authority.
            _uiState.value = DriverHomeUiState.Content(
                dispatchStatus = "Dispatch Service Unavailable",
                isDispatchAvailable = false,
                statusNotice = "Driver dispatch services are currently disconnected from backend."
            )
        }
    }
}
