package dev.ridehailing.mobile.presentation.map

import dev.ridehailing.mobile.domain.map.GeoPoint
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.tan
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.spatialk.geojson.Position

/**
 * Resolves the camera that [RideMap] seeds into MapLibre.
 *
 * Explicit [initialCenter]/[initialZoom] win. Otherwise a simple Web-Mercator
 * fit of the route and driver keeps both visible; with neither, the canonical
 * demo camera is preserved so booking behavior is unchanged. The fit assumes a
 * fixed 320 dp viewport budget rather than querying MapLibre's live viewport.
 */
internal fun rideMapCameraSeed(
    route: List<GeoPoint>,
    driver: GeoPoint?,
    initialCenter: GeoPoint?,
    initialZoom: Double?,
    currentLocation: GeoPoint? = null,
): CameraPosition {
    val fitPoints = buildList {
        addAll(route)
        driver?.let(::add)
        currentLocation?.let(::add)
    }
    val bounds = fitBounds(fitPoints)
    val center = initialCenter ?: bounds?.center ?: RideMapStyle.DEMO_CENTER
    val zoom = initialZoom ?: bounds?.zoom ?: RideMapStyle.DEMO_ZOOM
    return CameraPosition(
        center = Position(longitude = center.longitude, latitude = center.latitude),
        zoom = zoom,
    )
}

private class MapBounds(
    private val minLatitude: Double,
    private val maxLatitude: Double,
    private val minLongitude: Double,
    private val maxLongitude: Double,
) {
    val center: GeoPoint
        get() = GeoPoint(
            latitude = (minLatitude + maxLatitude) / 2.0,
            longitude = (minLongitude + maxLongitude) / 2.0,
        )

    val zoom: Double
        get() {
            val longitudeSpan = (maxLongitude - minLongitude).coerceAtLeast(0.0) / 360.0
            val latitudeSpan = abs(
                mercatorY(maxLatitude) - mercatorY(minLatitude),
            ) / (2.0 * PI)
            val worldSpan = max(longitudeSpan, latitudeSpan)
            if (worldSpan <= MIN_SPAN) return SINGLE_POINT_ZOOM
            return (ln(VIEWPORT_WIDTH_PX / (worldSpan * TILE_SIZE_PX)) / ln(2.0))
                .coerceIn(MIN_FIT_ZOOM, MAX_FIT_ZOOM)
        }
}

private fun fitBounds(points: List<GeoPoint>): MapBounds? {
    if (points.isEmpty()) return null
    var minLatitude = Double.POSITIVE_INFINITY
    var maxLatitude = Double.NEGATIVE_INFINITY
    var minLongitude = Double.POSITIVE_INFINITY
    var maxLongitude = Double.NEGATIVE_INFINITY
    for (point in points) {
        if (point.latitude < minLatitude) minLatitude = point.latitude
        if (point.latitude > maxLatitude) maxLatitude = point.latitude
        if (point.longitude < minLongitude) minLongitude = point.longitude
        if (point.longitude > maxLongitude) maxLongitude = point.longitude
    }
    return MapBounds(
        minLatitude = minLatitude,
        maxLatitude = maxLatitude,
        minLongitude = minLongitude,
        maxLongitude = maxLongitude,
    )
}

/** Web-Mercator y in radians; clamped to the projection's usable latitude. */
private fun mercatorY(latitude: Double): Double {
    val clamped = latitude.coerceIn(-MERCATOR_LATITUDE_LIMIT, MERCATOR_LATITUDE_LIMIT)
    return ln(tan(PI / 4.0 + (clamped * PI / 180.0) / 2.0))
}

private const val TILE_SIZE_PX = 256.0
private const val VIEWPORT_WIDTH_PX = 320.0
private const val SINGLE_POINT_ZOOM = 15.0
private const val MIN_FIT_ZOOM = 3.0
private const val MAX_FIT_ZOOM = 16.0
private const val MIN_SPAN = 1e-9
private const val MERCATOR_LATITUDE_LIMIT = 85.05112878
