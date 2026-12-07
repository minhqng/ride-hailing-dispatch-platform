package dev.ridehailing.mobile.presentation.driver.trips

import dev.ridehailing.mobile.domain.driver.DriverEarningsTrip
import dev.ridehailing.mobile.presentation.designsystem.components.isLegacyFareVersion

/**
 * State for completed trips from the driver earnings endpoint.
 * Pages use the server cursor and are ordered newest-first.
 * [Unavailable] leaves the aggregate view usable during backend rollout.
 */
sealed interface DriverEarningsTripsUiState {
    data object Unavailable : DriverEarningsTripsUiState
    data object Loading : DriverEarningsTripsUiState
    data class Loaded(
        val items: List<DriverEarningsTrip>,
        val nextCursor: String?,
        val isLoadingMore: Boolean = false,
        /** Typed append failure; the loaded rows stay on screen for retry. */
        val loadMoreError: String? = null
    ) : DriverEarningsTripsUiState
    data class Error(val message: String) : DriverEarningsTripsUiState
}

/** True when the load-more action can run (a cursor exists and none is in flight). */
internal fun canLoadMoreEarningsTrips(state: DriverEarningsTripsUiState): Boolean =
    state is DriverEarningsTripsUiState.Loaded &&
        state.nextCursor != null &&
        !state.isLoadingMore

/** True when at least one loaded row carries the p0-v1 no-breakdown flag. */
internal fun hasLegacyEarningsTripRows(state: DriverEarningsTripsUiState): Boolean =
    state is DriverEarningsTripsUiState.Loaded &&
        state.items.any { isLegacyFareVersion(it.priceVersion) }
