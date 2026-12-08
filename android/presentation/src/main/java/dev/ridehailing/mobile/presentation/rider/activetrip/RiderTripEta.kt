package dev.ridehailing.mobile.presentation.rider.activetrip

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.DriverLocationSnapshot
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.math.asin
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Pickup approach before StartTrip, or the riding leg to the dropoff after it. */
internal enum class RiderEtaTarget { PICKUP, DROPOFF }

/** A straight-line/route estimate derived only from real server location data. */
internal data class RiderEtaEstimate(
    val target: RiderEtaTarget,
    val minutes: Int,
    val distanceMeters: Double,
    val routeBased: Boolean,
)

/**
 * Rider-facing remaining-time estimate for the active trip.
 *
 * The input is always the latest authenticated Driver location the screen
 * already holds (`RiderActiveTripMapState.driverLocation`), never a demo or
 * interpolated point. A missing location, an unparseable/missing `capturedAt`
 * or a location older than [MAX_LOCATION_AGE_MILLIS] returns null so the screen
 * hides the line instead of inventing one.
 *
 * Distance is the remaining routed polyline for the riding leg when a route is
 * available; otherwise (and for every pickup approach, where no Driver→pickup
 * route is loaded) it is the Haversine straight-line distance. Time uses the
 * same 20 km/h urban fallback as the Driver guidance engine, and the rendered
 * label is explicitly an estimate ("~").
 */
internal object RiderTripEta {

    /** A location older than this is too stale to estimate from. */
    const val MAX_LOCATION_AGE_MILLIS: Long = 120_000L

    /** Urban fallback speed when no routed duration is available. */
    const val URBAN_SPEED_METERS_PER_SECOND: Double = 20_000.0 / 3_600.0

    /** At or below this distance the Driver is treated as already there. */
    const val ARRIVED_DISTANCE_METERS: Double = 50.0

    private const val EARTH_RADIUS_METERS = 6_371_000.0

    fun estimate(
        state: RiderActiveTripUiState.Canonical?,
        driver: DriverLocationSnapshot?,
        routePoints: List<GeoPoint> = emptyList(),
        nowEpochMillis: Long,
    ): RiderEtaEstimate? {
        val current = state ?: return null
        val target = when (current) {
            is RiderActiveTripUiState.Assigned,
            is RiderActiveTripUiState.Accepted,
            is RiderActiveTripUiState.ReadyToStart -> RiderEtaTarget.PICKUP
            is RiderActiveTripUiState.InProgress -> RiderEtaTarget.DROPOFF
            else -> return null
        }
        val destination = when (target) {
            RiderEtaTarget.PICKUP -> current.trip.pickup
            RiderEtaTarget.DROPOFF -> current.trip.dropoff
        } ?: return null
        val location = driver ?: return null
        // The estimate may only use a location published under this exact
        // assignment. A stale/foreign point must never move the Rider's ETA.
        val assignedDriverId = current.trip.assignedDriverId
        if (assignedDriverId.isNullOrBlank() || location.driverId != assignedDriverId) return null
        val capturedAtMillis = parseCapturedAtMillis(location.capturedAt) ?: return null
        if (nowEpochMillis - capturedAtMillis > MAX_LOCATION_AGE_MILLIS) return null

        // Only the riding leg can reuse the loaded pickup→dropoff polyline; the
        // Driver→pickup approach has no route yet, so it stays straight-line.
        val routeDistanceMeters = if (target == RiderEtaTarget.DROPOFF && routePoints.size >= 2) {
            remainingRouteMeters(routePoints, location.point)
        } else {
            null
        }
        val distanceMeters = routeDistanceMeters
            ?: haversineMeters(location.point, destination)
        val minutes = if (distanceMeters < ARRIVED_DISTANCE_METERS) {
            0
        } else {
            ceil(distanceMeters / URBAN_SPEED_METERS_PER_SECOND / 60.0)
                .toInt()
                .coerceAtLeast(1)
        }
        return RiderEtaEstimate(
            target = target,
            minutes = minutes,
            distanceMeters = distanceMeters,
            routeBased = routeDistanceMeters != null,
        )
    }

    /** "Tài xế còn ~N phút" before StartTrip, "Còn ~N phút tới điểm trả" after. */
    fun headline(estimate: RiderEtaEstimate): String = when {
        estimate.minutes <= 0 && estimate.target == RiderEtaTarget.PICKUP ->
            "Tài xế đã ở điểm hẹn"
        estimate.minutes <= 0 -> "Sắp tới điểm trả"
        estimate.target == RiderEtaTarget.PICKUP ->
            "Tài xế còn ~${estimate.minutes} phút"
        else -> "Còn ~${estimate.minutes} phút tới điểm trả"
    }

    /** Distance and its basis; always marked as an estimate. */
    fun detail(estimate: RiderEtaEstimate): String {
        val basis = if (estimate.routeBased) "theo lộ trình" else "theo đường chim bay"
        return "~${formatDistance(estimate.distanceMeters)} $basis · ước tính"
    }

    fun formatDistance(meters: Double): String {
        if (!meters.isFinite() || meters <= 0.0) return "0 m"
        if (meters < 1_000.0) {
            val rounded = (meters / 10.0).roundToInt() * 10
            return "$rounded m"
        }
        val tenthsOfKilometre = (meters / 100.0).roundToInt()
        return "${tenthsOfKilometre / 10},${tenthsOfKilometre % 10} km"
    }

    /** Parses the server capture instant; null means the age cannot be proven. */
    fun parseCapturedAtMillis(raw: String?): Long? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        val instant = runCatching { Instant.parse(value) }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(value).toInstant() }.getOrNull()
        return instant?.toEpochMilli()
    }

    private fun remainingRouteMeters(points: List<GeoPoint>, fix: GeoPoint): Double? {
        if (points.size < 2) return null
        val lengths = segmentLengths(points)
        val total = lengths.sum()
        if (total <= 0.0) return null
        val suffix = DoubleArray(points.size)
        for (index in points.size - 2 downTo 0) {
            suffix[index] = suffix[index + 1] + lengths[index]
        }
        val cosLatitude = cos(Math.toRadians(fix.latitude))
        var bestIndex = -1
        var bestFraction = 0.0
        var bestOffset = Double.MAX_VALUE
        for (index in 0 until points.size - 1) {
            val start = points[index]
            val end = points[index + 1]
            val startX = Math.toRadians(start.longitude - fix.longitude) *
                cosLatitude * EARTH_RADIUS_METERS
            val startY = Math.toRadians(start.latitude - fix.latitude) * EARTH_RADIUS_METERS
            val endX = Math.toRadians(end.longitude - fix.longitude) *
                cosLatitude * EARTH_RADIUS_METERS
            val endY = Math.toRadians(end.latitude - fix.latitude) * EARTH_RADIUS_METERS
            val dx = endX - startX
            val dy = endY - startY
            val lengthSquared = dx * dx + dy * dy
            val fraction = if (lengthSquared <= 0.0) {
                0.0
            } else {
                (-(startX * dx + startY * dy) / lengthSquared).coerceIn(0.0, 1.0)
            }
            val offset = hypot(startX + dx * fraction, startY + dy * fraction)
            if (offset < bestOffset) {
                bestOffset = offset
                bestIndex = index
                bestFraction = fraction
            }
        }
        if (bestIndex < 0) return null
        // Connector to the closest route point plus the routed remainder, so an
        // off-route Driver is not credited with a shorter trip than they face.
        val remaining = lengths[bestIndex] * (1.0 - bestFraction) + suffix[bestIndex + 1]
        return bestOffset + remaining
    }

    private fun segmentLengths(points: List<GeoPoint>): DoubleArray =
        DoubleArray((points.size - 1).coerceAtLeast(0)) { index ->
            haversineMeters(points[index], points[index + 1])
        }

    private fun haversineMeters(a: GeoPoint, b: GeoPoint): Double {
        val lat1 = Math.toRadians(a.latitude)
        val lat2 = Math.toRadians(b.latitude)
        val deltaLat = lat2 - lat1
        val deltaLon = Math.toRadians(b.longitude - a.longitude)
        val h = sin(deltaLat / 2.0) * sin(deltaLat / 2.0) +
            cos(lat1) * cos(lat2) * sin(deltaLon / 2.0) * sin(deltaLon / 2.0)
        return 2.0 * EARTH_RADIUS_METERS * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }
}
