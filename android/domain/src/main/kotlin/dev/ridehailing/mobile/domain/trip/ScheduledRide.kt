package dev.ridehailing.mobile.domain.trip

import dev.ridehailing.mobile.domain.map.GeoPoint
import java.time.Instant

/**
 * Rider-owned scheduled ride returned by `POST /rides/scheduled` and
 * `GET /rides/scheduled`.
 *
 * [status] is the server value verbatim (`PENDING`, `DISPATCHED`, ...); the
 * client never infers a status or a dispatch time.
 */
data class ScheduledRide(
    val scheduledRideId: String,
    val scheduledAt: Instant,
    val status: String
)

/**
 * Rider-scoped scheduled-ride port. Implementations use the same authenticated
 * gateway stack and canonical error envelope as [TripRepository]; failures carry
 * [dev.ridehailing.mobile.domain.error.AppErrorException].
 */
interface ScheduledRideRepository {
    suspend fun createScheduledRide(
        pickup: GeoPoint,
        dropoff: GeoPoint,
        stops: List<GeoPoint>,
        serviceTier: String,
        paymentMethod: String,
        promoCode: String?,
        scheduledAt: Instant
    ): Result<ScheduledRide>

    suspend fun listScheduledRides(): Result<List<ScheduledRide>>

    suspend fun cancelScheduledRide(scheduledRideId: String): Result<Unit>
}
