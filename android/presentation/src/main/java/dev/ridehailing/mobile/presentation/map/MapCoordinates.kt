package dev.ridehailing.mobile.presentation.map

import dev.ridehailing.mobile.domain.map.GeoPoint
import java.util.Locale
import kotlin.math.abs

/**
 * Pure map-coordinate helpers between raw map input and the domain [GeoPoint]
 * (W14 map slice).
 *
 * Rules:
 * - The map surface is an INPUT device, never a business authority: a tap only
 *   becomes a [GeoPoint] after passing through here.
 * - Non-finite coordinates (NaN/Infinite, possible from degraded projection
 *   state) are rejected, never clamped.
 * - MapLibre tolerates world-copy longitudes outside ±180°; values are wrapped
 *   back into the canonical range so [GeoPoint] stays valid and stable.
 * - Latitude out of range is rejected (a tap beyond the poles is not a place).
 * - Rendering is locale-independent: coordinates always use `.` as the decimal
 *   separator so the summary matches what is submitted.
 */
object MapCoordinates {

    /**
     * Wraps a longitude into [-180, 180]; in-range values pass through
     * bit-for-bit (no floating point drift from double arithmetic).
     */
    fun normalizeLongitude(longitude: Double): Double {
        if (longitude in -180.0..180.0) return longitude
        return (longitude + 180.0).mod(360.0) - 180.0
    }

    /**
     * Converts a raw map tap into a validated [GeoPoint], or null when the tap
     * cannot represent a real place (non finite values, latitude out of
     * range). Never throws.
     */
    fun fromTap(latitude: Double, longitude: Double): GeoPoint? {
        if (!latitude.isFinite() || !longitude.isFinite()) return null
        return try {
            GeoPoint(latitude = latitude, longitude = normalizeLongitude(longitude))
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /** Fixed six-decimal, locale-independent rendering of one component. */
    fun formatCoordinate(value: Double): String =
        String.format(Locale.ROOT, "%.6f", value)

    /** Canonical "latitude, longitude" summary; this exact order is contractual. */
    fun formatPoint(point: GeoPoint): String =
        "${formatCoordinate(point.latitude)}, ${formatCoordinate(point.longitude)}"

    /** True when two points are distinguishably different places. */
    fun areDistinct(first: GeoPoint, second: GeoPoint): Boolean =
        abs(first.latitude - second.latitude) > 1e-9 ||
            abs(first.longitude - second.longitude) > 1e-9
}
