package dev.ridehailing.mobile.presentation.driver.offer

import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptContext
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult

sealed interface DriverAcceptUiState {
    data object Unavailable : DriverAcceptUiState
    data class Ready(val context: DriverAcceptContext) : DriverAcceptUiState
    data object Submitting : DriverAcceptUiState
    data object Checking : DriverAcceptUiState
    data class Outcome(val result: DriverAcceptResult, val retryAvailable: Boolean = true) : DriverAcceptUiState
}
