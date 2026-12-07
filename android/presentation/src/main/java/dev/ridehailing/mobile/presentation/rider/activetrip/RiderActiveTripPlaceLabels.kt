package dev.ridehailing.mobile.presentation.rider.activetrip

import dev.ridehailing.mobile.presentation.geocode.PlaceLabelUiState

/**
 * Reverse-geocoded labels for the active trip's canonical endpoints.
 *
 * The map still renders the real pickup/dropoff points; these labels only
 * replace the raw coordinate copy in the sheet and status pill. A null side
 * has no requested label yet, [PlaceLabelUiState.Loading] means a real read is
 * in flight, and [PlaceLabelUiState.Unavailable] falls back to the neutral stop
 * name. No coordinate is ever used as the label.
 */
data class RiderActiveTripPlaceLabels(
    val pickup: PlaceLabelUiState? = null,
    val dropoff: PlaceLabelUiState? = null,
    /** Labels for ordered intermediate stops; empty when the payload has none. */
    val stops: List<PlaceLabelUiState> = emptyList()
)
