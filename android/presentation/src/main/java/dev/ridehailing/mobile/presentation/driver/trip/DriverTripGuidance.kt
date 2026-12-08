package dev.ridehailing.mobile.presentation.driver.trip

import dev.ridehailing.mobile.domain.map.GeoPoint
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.asin
import kotlin.math.sqrt

/**
 * Pure turn-by-turn guidance over the real routed polyline.
 *
 * No Android types are used here: the ViewModel and the JVM unit tests share
 * these functions, and a missing/empty route stays missing instead of
 * inventing a straight pickup→dropoff line.
 */
internal enum class ManeuverDirection { LEFT, RIGHT, STRAIGHT }

internal data class DriverManeuver(
    val direction: ManeuverDirection,
    /** Distance along the polyline from the driver's projected fix to the turn. */
    val distanceMeters: Double,
    /** Stable per-maneuver identity used to speak each turn only once. */
    val key: String,
)

internal data class DriverGuidanceDisplay(
    val instruction: String,
    val remainingDistanceMeters: Double,
    val etaMinutes: Int,
    val maneuverKey: String,
    val direction: ManeuverDirection,
)

internal object DriverGuidanceEngine {

    const val TURN_THRESHOLD_DEGREES = 25.0
    const val URBAN_SPEED_METERS_PER_SECOND = 20_000.0 / 3_600.0
    const val STRAIGHT_INSTRUCTION = "Đi thẳng theo lộ trình"

    private const val EARTH_RADIUS_METERS = 6_371_000.0
    private const val MANEUVER_KEY_DECIMALS = 10_000.0

    private data class RouteProjection(
        val segmentIndex: Int,
        val segmentFraction: Double,
        val remainingDistanceMeters: Double,
        val totalDistanceMeters: Double,
    )

    /** Remaining distance from [fix] to the end of [points], or null without a route. */
    fun remainingDistanceMeters(points: List<GeoPoint>, fix: GeoPoint): Double? =
        project(points, fix)?.remainingDistanceMeters

    /**
     * ETA in minutes. A positive routing duration is apportioned by the
     * remaining share of the polyline; otherwise the urban 20 km/h fallback is
     * used. A non-zero remaining distance never reports 0 minutes.
     */
    fun estimateEtaMinutes(
        remainingDistanceMeters: Double,
        routeDurationSeconds: Double?,
        routeDistanceMeters: Double?,
    ): Int {
        if (remainingDistanceMeters <= 0.0) return 0
        val seconds = if (routeDurationSeconds != null && routeDurationSeconds > 0.0 &&
            routeDistanceMeters != null && routeDistanceMeters > 0.0
        ) {
            routeDurationSeconds * (remainingDistanceMeters / routeDistanceMeters)
        } else {
            remainingDistanceMeters / URBAN_SPEED_METERS_PER_SECOND
        }
        return ceil(seconds / 60.0).toInt().coerceAtLeast(1)
    }

    /** Next turn (>25° bearing change) ahead of [fix], or null on a straight route. */
    fun nextManeuver(points: List<GeoPoint>, fix: GeoPoint): DriverManeuver? {
        val projection = project(points, fix) ?: return null
        return nextManeuver(points, projection)
    }

    /** Full banner + speech projection for the current fix. */
    fun build(
        points: List<GeoPoint>,
        fix: GeoPoint,
        routeDurationSeconds: Double?,
    ): DriverGuidanceDisplay? {
        val projection = project(points, fix) ?: return null
        val maneuver = nextManeuver(points, projection)
        val remaining = projection.remainingDistanceMeters
        val eta = estimateEtaMinutes(
            remainingDistanceMeters = remaining,
            routeDurationSeconds = routeDurationSeconds,
            routeDistanceMeters = projection.totalDistanceMeters,
        )
        val instruction = if (maneuver == null) {
            STRAIGHT_INSTRUCTION
        } else {
            "Sau ${formatGuidanceDistance(maneuver.distanceMeters)}, " +
                when (maneuver.direction) {
                    ManeuverDirection.LEFT -> "rẽ trái"
                    ManeuverDirection.RIGHT -> "rẽ phải"
                    ManeuverDirection.STRAIGHT -> "đi thẳng"
                }
        }
        return DriverGuidanceDisplay(
            instruction = instruction,
            remainingDistanceMeters = remaining,
            etaMinutes = eta,
            maneuverKey = maneuver?.key ?: "straight",
            direction = maneuver?.direction ?: ManeuverDirection.STRAIGHT,
        )
    }

    private fun nextManeuver(
        points: List<GeoPoint>,
        projection: RouteProjection,
    ): DriverManeuver? {
        if (points.size < 3) return null
        val lengths = segmentLengths(points)
        if (lengths.isEmpty()) return null
        val segmentIndex = projection.segmentIndex.coerceIn(0, lengths.lastIndex)
        var distanceToVertex = lengths[segmentIndex] * (1.0 - projection.segmentFraction)
        for (vertex in segmentIndex + 1 until points.size - 1) {
            if (vertex > segmentIndex + 1) distanceToVertex += lengths[vertex - 1]
            val delta = bearingDelta(points[vertex - 1], points[vertex], points[vertex + 1])
            val direction = when {
                delta >= TURN_THRESHOLD_DEGREES -> ManeuverDirection.RIGHT
                delta <= -TURN_THRESHOLD_DEGREES -> ManeuverDirection.LEFT
                else -> null
            }
            if (direction != null) {
                return DriverManeuver(
                    direction = direction,
                    distanceMeters = distanceToVertex,
                    key = maneuverKey(points[vertex], direction),
                )
            }
        }
        return null
    }

    private fun project(points: List<GeoPoint>, fix: GeoPoint): RouteProjection? {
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
            val startX = Math.toRadians(start.longitude - fix.longitude) * cosLatitude * EARTH_RADIUS_METERS
            val startY = Math.toRadians(start.latitude - fix.latitude) * EARTH_RADIUS_METERS
            val endX = Math.toRadians(end.longitude - fix.longitude) * cosLatitude * EARTH_RADIUS_METERS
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
        val remaining = lengths[bestIndex] * (1.0 - bestFraction) + suffix[bestIndex + 1]
        return RouteProjection(
            segmentIndex = bestIndex,
            segmentFraction = bestFraction,
            remainingDistanceMeters = remaining,
            totalDistanceMeters = total,
        )
    }

    private fun segmentLengths(points: List<GeoPoint>): DoubleArray =
        DoubleArray((points.size - 1).coerceAtLeast(0)) { index ->
            distanceMeters(points[index], points[index + 1])
        }

    private fun distanceMeters(a: GeoPoint, b: GeoPoint): Double {
        val lat1 = Math.toRadians(a.latitude)
        val lat2 = Math.toRadians(b.latitude)
        val deltaLat = lat2 - lat1
        val deltaLon = Math.toRadians(b.longitude - a.longitude)
        val h = sin(deltaLat / 2.0) * sin(deltaLat / 2.0) +
            cos(lat1) * cos(lat2) * sin(deltaLon / 2.0) * sin(deltaLon / 2.0)
        return 2.0 * EARTH_RADIUS_METERS * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    private fun bearingDelta(previous: GeoPoint, vertex: GeoPoint, next: GeoPoint): Double {
        val incoming = bearingDegrees(previous, vertex)
        val outgoing = bearingDegrees(vertex, next)
        var delta = (outgoing - incoming) % 360.0
        if (delta > 180.0) delta -= 360.0
        if (delta < -180.0) delta += 360.0
        return delta
    }

    private fun bearingDegrees(a: GeoPoint, b: GeoPoint): Double {
        val meanLatitude = Math.toRadians((a.latitude + b.latitude) / 2.0)
        val east = Math.toRadians(b.longitude - a.longitude) * cos(meanLatitude)
        val north = Math.toRadians(b.latitude - a.latitude)
        return Math.toDegrees(atan2(east, north))
    }

    private fun maneuverKey(vertex: GeoPoint, direction: ManeuverDirection): String {
        val latitude = (vertex.latitude * MANEUVER_KEY_DECIMALS).roundToInt()
        val longitude = (vertex.longitude * MANEUVER_KEY_DECIMALS).roundToInt()
        return "$direction:$latitude:$longitude"
    }
}

/** Compact banner distance, e.g. "180 m" or "2,3 km". */
internal fun formatGuidanceDistance(meters: Double): String {
    if (meters.isNaN() || meters <= 0.0) return "0 m"
    if (meters < 1_000.0) {
        val rounded = (meters / 10.0).roundToInt() * 10
        return "$rounded m"
    }
    val tenthsOfKilometre = (meters / 100.0).roundToInt()
    return "${tenthsOfKilometre / 10},${tenthsOfKilometre % 10} km"
}

internal fun guidanceEtaLabel(minutes: Int): String =
    if (minutes <= 0) "dưới 1 phút" else "$minutes phút"

/** Reads the banner projection from any active trip state; null hides the banner. */
internal fun DriverTripUiState.guidanceDisplay(): DriverGuidanceDisplay? {
    val routeState: DriverTripUiState.DriverTripRouteState
    val remaining: Double?
    val eta: Int?
    val instruction: String?
    val key: String?
    when (this) {
        is DriverTripUiState.Accepted -> {
            routeState = this.routeState
            remaining = remainingDistanceMeters
            eta = etaMinutes
            instruction = nextInstruction
            key = maneuverKey
        }
        is DriverTripUiState.ReadyToStart -> {
            routeState = this.routeState
            remaining = remainingDistanceMeters
            eta = etaMinutes
            instruction = nextInstruction
            key = maneuverKey
        }
        is DriverTripUiState.InProgress -> {
            routeState = this.routeState
            remaining = remainingDistanceMeters
            eta = etaMinutes
            instruction = nextInstruction
            key = maneuverKey
        }
        else -> return null
    }
    if (routeState != DriverTripUiState.DriverTripRouteState.Loaded) return null
    if (remaining == null || eta == null || instruction.isNullOrBlank()) return null
    val direction = when {
        instruction.contains("rẽ phải") -> ManeuverDirection.RIGHT
        instruction.contains("rẽ trái") -> ManeuverDirection.LEFT
        else -> ManeuverDirection.STRAIGHT
    }
    return DriverGuidanceDisplay(
        instruction = instruction,
        remainingDistanceMeters = remaining,
        etaMinutes = eta,
        maneuverKey = key ?: instruction,
        direction = direction,
    )
}
