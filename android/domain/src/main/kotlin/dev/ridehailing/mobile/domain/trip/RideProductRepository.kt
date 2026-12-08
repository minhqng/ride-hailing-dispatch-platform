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

/** Truthful tip collection status. */
enum class TipStatus {
    /** No tip was recorded; a zero tip is genuine, not "missing". */
    NONE,
    /** CARD trip tip recorded but never charged: no tip payment operation exists. */
    RECORDED_NOT_COLLECTED,
    /** CASH trip tip: collected out-of-band, outside the app entirely. */
    OUT_OF_BAND
}

/**
 * Trip-owned receipt projection. No payment authority/key is carried here.
 *
 * The financial-correctness fields are nullable on
 * purpose: a backend that predates the contract omits them, and an omitted
 * field must render as "—"/absent — never as a fake zero amount. A genuine
 * server zero stays a zero; `null` vs `0` is the missing-vs-zero distinction.
 */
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
    /**
     * The server-reported payment-saga review condition. Independent of
     * [paymentStatus]: a CASH receipt can be pending collection AND require
     * review at the same time, and neither state may overwrite the other.
     */
    val paymentReviewRequired: Boolean = false,
    val driverId: String?,
    val requestedAt: String,
    /** Rider gross before any discount: `subtotalMinor + surgeMinor`. */
    val grossBeforeDiscountMinor: Long? = null,
    /** Frozen membership discount for the trip, top-level. */
    val membershipDiscountMinor: Long? = null,
    /** Min-fare clamp adjustment so displayed lines reconcile to [fareMinor]. */
    val minFareAdjustmentMinor: Long? = null,
    /** Informational VAT extraction; INCLUDED in every displayed amount. */
    val taxMinor: Long? = null,
    val taxMode: String? = null,
    /** Platform commission, informational transparency line. */
    val commissionMinor: Long? = null,
    /** Driver take-home from the fare, informational transparency line. */
    val driverNetMinor: Long? = null,
    /** Truthful tip status: recorded is never rendered as charged/earned. */
    val tipStatus: TipStatus? = null,
    /** `p0-v1` rows have no tax/commission/net breakdown; flag, never zero-fill. */
    val priceVersion: String? = null,
    /** Present only when a driver cash-collection attestation exists. */
    val cashCollection: CashCollectionRecord? = null,
    /**
     * Server truth for a completed CASH Trip: the assigned Driver confirmed
     * collection. False means still pending collection; never a fake paid state.
     */
    val cashCollected: Boolean = false,
    /** Immutable first confirmation timestamp; null until [cashCollected]. */
    val cashCollectedAt: String? = null,
    /** Server truth for a Trip paid through the internal mock PSP (sandbox). */
    val onlinePaid: Boolean = false,
    /** Immutable online payment timestamp; null until [onlinePaid]. */
    val onlinePaidAt: String? = null,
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
