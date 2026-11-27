package dev.ridehailing.mobile.presentation.driver.offer

import dev.ridehailing.mobile.domain.map.GeoPoint

/**
 * Optional real Trip projection for the current offer.
 *
 * The production `/driver-offers/current` reply carries the offer identity and
 * server deadline only. A caller that also has the canonical Trip snapshot may
 * attach these fields so the sheet can show the real fare, distance, ETA,
 * pickup and dropoff. Every field is optional and null/empty means "the server
 * did not supply it"; the UI must render an explicit placeholder and must
 * never invent a fare, address, distance, ETA or route.
 */
data class DriverOfferTripDetails(
    val pickupLabel: String? = null,
    val dropoffLabel: String? = null,
    val pickup: GeoPoint? = null,
    val dropoff: GeoPoint? = null,
    val route: List<GeoPoint> = emptyList(),
    val fareAmountMinor: Long? = null,
    val fareCurrency: String? = null,
    val distanceMeters: Double? = null,
    val etaSeconds: Long? = null
)
