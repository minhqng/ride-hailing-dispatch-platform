package dev.ridehailing.mobile.presentation.driver.home

import dev.ridehailing.mobile.domain.driver.DriverDailyEarnings
import dev.ridehailing.mobile.domain.driver.DriverEarningsSummary

/**
 * Production Driver income presentation derived from the Trip-owned earnings
 * projection (`GET /driver/earnings/summary|daily`).
 *
 * These are gross Trip-side facts (fare + Rider tip); they are not a payout,
 * commission or tax statement. [Unavailable] is used when the backend mode is
 * off or the backend predates the earnings endpoints, so no amount is invented.
 */
sealed interface DriverEarningsUiState {
    data object Unavailable : DriverEarningsUiState
    data object Loading : DriverEarningsUiState
    data class Loaded(
        val summary: DriverEarningsSummary,
        val daily: DriverDailyEarnings,
        val periodDays: Int
    ) : DriverEarningsUiState

    data class Error(val message: String) : DriverEarningsUiState
}
