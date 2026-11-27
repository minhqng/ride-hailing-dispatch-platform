package dev.ridehailing.mobile.domain.trip

import dev.ridehailing.mobile.domain.map.GeoPoint

/**
 * Road-routed path between the canonical Trip pickup and dropoff.
 *
 * Points come from the backend Valhalla proxy (`POST /routing/route`); the
 * client never interpolates a straight line when routing is unavailable.
 * [distanceKm]/[durationSeconds] are the backend summary values and are not
 * recalculated locally.
 */
data class TripRoute(
    val points: List<GeoPoint>,
    val distanceKm: Double,
    val durationSeconds: Double,
)

/**
 * Read-only routing port. Implementations use the existing authenticated
 * Gateway stack. A failed call must be surfaced as [Result.failure] so the
 * Rider map keeps its markers without drawing a fabricated polyline.
 */
interface RouteRepository {
    suspend fun getRoute(pickup: GeoPoint, dropoff: GeoPoint): Result<TripRoute>
}
