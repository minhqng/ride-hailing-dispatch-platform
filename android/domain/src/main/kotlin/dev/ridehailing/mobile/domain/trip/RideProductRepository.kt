package dev.ridehailing.mobile.domain.trip

import dev.ridehailing.mobile.domain.map.GeoPoint

/**
 * Rider product-parity read/write surface added by the Trip service:
 * paginated history (`GET /rides`), terminal receipt
 * (`GET /rides/{tripId}/receipt`) and one rating per completed Trip
 * (`POST /rides/{tripId}/rating`).
 *
 * This is a capability port, deliberately separate from [TripRepository]:
 * fixture/legacy wiring does not implement it, so callers keep the previous
 * recovery-marker history shell when the backend mode is off or the backend
 * predates the history endpoint.
 */
interface RideProductRepository {
    /**
     * Rider-scoped keyset history, newest first. [cursor] is the opaque
     * `nextCursor` from the previous page. A backend without the endpoint
     * fails with [UnsupportedOperationException] so callers can fall back to
     * the v1 shell instead of presenting an error.
     */
    suspend fun getRideHistory(limit: Int = 20, cursor: String? = null): Result<RideHistoryPage>

    /** Terminal-Trip receipt projection. Active Trips fail with a typed Conflict. */
    suspend fun getRideReceipt(tripId: String): Result<RideReceipt>

    /** Records one rating for a COMPLETED owned Trip; identical retries are idempotent. */
    suspend fun rateRide(tripId: String, stars: Int, tipMinor: Long = 0L): Result<RideRating>
}

/** One Trip row from the Rider history page. Fare is the frozen server value. */
data class RideHistoryItem(
    val tripId: String,
    val state: String,
    val statusVersion: Long,
    val serviceTier: String,
    val paymentMethod: String,
    val pickup: GeoPoint,
    val dropoff: GeoPoint,
    val fareAmountMinor: Long,
    val fareCurrency: String,
    val createdAt: String,
    val lastUpdatedAt: String,
    val arrivedAt: String? = null,
    val completedAt: String? = null
)

data class RideHistoryPage(
    val items: List<RideHistoryItem>,
    val nextCursor: String? = null
)

/** Trip-owned receipt projection. No payment authority/key is carried here. */
data class RideReceipt(
    val tripId: String,
    val state: String,
    val serviceTier: String,
    val paymentMethod: String,
    val pickup: GeoPoint,
    val dropoff: GeoPoint,
    val distanceKm: Double,
    val fareMinor: Long,
    val tipMinor: Long,
    val discountMinor: Long,
    val totalMinor: Long,
    val chargedMinor: Long,
    val currency: String,
    val paymentAuthorized: Boolean,
    val paymentStatus: String,
    val driverId: String?,
    val requestedAt: String,
    val arrivedAt: String? = null,
    val completedAt: String? = null,
    val rating: RideRating? = null
)

data class RideRating(
    val tripId: String,
    val stars: Int,
    val tipMinor: Long,
    val driverId: String,
    val createdAt: String
)
