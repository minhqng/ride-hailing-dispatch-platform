package dev.ridehailing.mobile.presentation.driver.home

/**
 * Screen UiState for Driver Home shell (D-W03-M01).
 *
 * Rules:
 * - Does NOT claim OFFLINE as authoritative backend state while Member B's Driver contract is pending.
 * - Represents dispatch availability truthfully as Unavailable or Checking.
 */
sealed interface DriverHomeUiState {
    data object Loading : DriverHomeUiState

    data class Content(
        val dispatchStatus: String = "Dispatch Service Unavailable",
        val isDispatchAvailable: Boolean = false,
        val statusNotice: String? = "Driver dispatch services are currently disconnected from backend."
    ) : DriverHomeUiState

    data class Error(
        val message: String
    ) : DriverHomeUiState
}
