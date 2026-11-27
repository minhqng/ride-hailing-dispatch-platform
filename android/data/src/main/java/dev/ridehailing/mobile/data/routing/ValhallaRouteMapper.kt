package dev.ridehailing.mobile.data.routing

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.TripRoute

/**
 * Decodes a Valhalla polyline (precision 6) into validated [GeoPoint]s.
 * Malformed or out-of-range coordinates throw so the repository maps the
 * response to a typed failure and the map never draws a corrupt route.
 */
internal fun decodeValhallaPolyline6(encoded: String): List<GeoPoint> {
    require(encoded.isNotEmpty()) { "Encoded polyline is empty" }

    val points = ArrayList<GeoPoint>()
    var index = 0
    var latitude = 0L
    var longitude = 0L

    while (index < encoded.length) {
        val (latDelta, afterLatitude) = decodePolylineValue(encoded, index)
        index = afterLatitude
        val (lonDelta, afterLongitude) = decodePolylineValue(encoded, index)
        index = afterLongitude

        latitude += latDelta
        longitude += lonDelta
        val lat = latitude / POLYLINE_PRECISION
        val lon = longitude / POLYLINE_PRECISION
        require(lat.isFinite() && lon.isFinite()) { "Polyline produced a non-finite point" }
        require(lat in -90.0..90.0 && lon in -180.0..180.0) {
            "Polyline produced an out-of-range point"
        }
        points += GeoPoint(latitude = lat, longitude = lon)
    }
    return points
}

private fun decodePolylineValue(encoded: String, startIndex: Int): Pair<Long, Int> {
    var index = startIndex
    var result = 0L
    var shift = 0
    var byte: Int

    do {
        require(index < encoded.length) { "Truncated polyline" }
        byte = encoded[index++].code - 63
        require(byte in 0..63) { "Invalid polyline character" }
        result = result or ((byte and 0x1f).toLong() shl shift)
        shift += 5
        require(shift <= 60) { "Polyline delta is too large" }
    } while (byte >= 0x20)

    val value = if (result and 1L != 0L) (result shr 1).inv() else result shr 1
    return value to index
}

/** Pure mapping from a Gateway route response to the domain route. */
internal fun ValhallaRouteResponseDto.toDomain(): TripRoute {
    val leg = trip.legs.firstOrNull() ?: throw IllegalArgumentException("Route has no legs")
    val points = decodeValhallaPolyline6(leg.shape)
    require(points.size >= 2) { "Route geometry needs at least two points" }
    val distanceKm = trip.summary?.length ?: 0.0
    val durationSeconds = trip.summary?.time ?: 0.0
    require(distanceKm.isFinite() && distanceKm >= 0.0) {
        "Route distance must not be negative"
    }
    require(durationSeconds.isFinite() && durationSeconds >= 0.0) {
        "Route duration must not be negative"
    }
    return TripRoute(
        points = points,
        distanceKm = distanceKm,
        durationSeconds = durationSeconds,
    )
}

private const val POLYLINE_PRECISION: Double = 1_000_000.0
