package dev.ridehailing.mobile.presentation.toi

import kotlin.math.abs

/**
 * Maps the demo's fixed coordinates to human place names. The backend only
 * returns coordinates, so raw latitude/longitude must never reach the driver
 * screens. Unknown points get an intentional generic label instead.
 *
 * Tolerance is ~50 m at Hanoi's latitude, enough to absorb small rounding
 * differences without matching a different place.
 */
object ToiPlaceLabels {
    const val UNKNOWN_PICKUP = "Điểm đón đã chọn"
    const val UNKNOWN_DROPOFF = "Điểm trả đã chọn"
    private const val TOLERANCE_DEGREES = 0.0005

    private data class KnownPlace(
        val latitude: Double,
        val longitude: Double,
        val label: String,
    )

    private val knownPlaces = listOf(
        // Demo pickup on the east bank (Đinh Tiên Hoàng), not in the lake.
        KnownPlace(21.0285, 105.8538, "Hồ Hoàn Kiếm, Quận Hoàn Kiếm"),
        KnownPlace(21.0313, 105.8128, "Lotte Center, Quận Ba Đình"),
        KnownPlace(21.0245, 105.8490, "Hồ Hoàn Kiếm, Quận Hoàn Kiếm"),
    )

    /** Returns null when no known place is within tolerance. */
    fun labelFor(latitude: Double, longitude: Double): String? {
        if (!latitude.isFinite() || !longitude.isFinite()) return null
        return knownPlaces.firstOrNull { place ->
            abs(place.latitude - latitude) <= TOLERANCE_DEGREES &&
                abs(place.longitude - longitude) <= TOLERANCE_DEGREES
        }?.label
    }

    fun pickupLabel(latitude: Double, longitude: Double): String =
        labelFor(latitude, longitude) ?: UNKNOWN_PICKUP

    fun dropoffLabel(latitude: Double, longitude: Double): String =
        labelFor(latitude, longitude) ?: UNKNOWN_DROPOFF
}
