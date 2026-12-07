package dev.ridehailing.mobile.domain.driver

/**
 * Driver earnings projection capability (`GET /driver/earnings/summary|daily`).
 *
 * The projection is Trip-owned and gross: fare + Rider tip, never a payout,
 * commission or tax statement. Fixture/legacy wiring does not implement this
 * port, so production home state stays `Unavailable` instead of inventing an
 * income amount.
 *
 * Financial-correctness fields are
 * nullable on purpose: a backend that predates the contract omits them, and an
 * omitted field must render as "—", never as a fake zero amount. A genuine
 * server zero stays a zero; `null` vs `0` is the missing-vs-zero distinction.
 */
interface DriverEarningsRepository {
    /** A backend without the earnings endpoints fails with [UnsupportedOperationException]. */
    suspend fun getEarningsSummary(days: Int = 30): Result<DriverEarningsSummary>

    suspend fun getDailyEarnings(days: Int = 30): Result<DriverDailyEarnings>

    /**
     * Completed trips assigned to this driver via `GET /driver/earnings/trips`, keyset-paginated
     * newest-first with an opaque [cursor]. A backend without the endpoint
     * fails with [UnsupportedOperationException]; the UI then keeps its
     * aggregate-only view instead of inventing rows.
     */
    suspend fun getEarningsTrips(
        limit: Int = 20,
        cursor: String? = null
    ): Result<DriverEarningsTripPage> =
        Result.failure(UnsupportedOperationException("Driver earnings trip history is unavailable."))
}

data class DriverEarningsSummary(
    val driverId: String,
    val currency: String,
    val from: String,
    val to: String,
    val completedTrips: Int,
    val paymentAuthorizedTrips: Int,
    val capturedTrips: Int,
    val grossFareMinor: Long,
    val tipsMinor: Long,
    val totalMinor: Long,
    /** Informational VAT sum across the window; INCLUDED in the displayed gross. */
    val taxMinor: Long? = null,
    /** Platform commission sum across the window. */
    val commissionMinor: Long? = null,
    /** Driver take-home sum from fares, excluding tips. */
    val driverNetMinor: Long? = null,
    /** driverNet + tips; includes tips that were recorded but not collected. */
    val netTotalMinor: Long? = null,
    val byServiceTier: List<ServiceTierEarnings> = emptyList(),
    val legacyTrips: Int? = null
)

data class ServiceTierEarnings(
    val serviceTier: String,
    val trips: Int,
    val grossFareMinor: Long,
    val tipsMinor: Long,
    val totalMinor: Long,
    val taxMinor: Long? = null,
    val commissionMinor: Long? = null,
    val driverNetMinor: Long? = null,
    val netTotalMinor: Long? = null,
    val legacyTrips: Int? = null
)

data class DriverDailyEarnings(
    val driverId: String,
    val currency: String,
    val from: String,
    val to: String,
    val days: List<DailyEarnings> = emptyList()
)

data class DailyEarnings(
    val date: String,
    val trips: Int,
    val paymentAuthorizedTrips: Int,
    val capturedTrips: Int,
    val grossFareMinor: Long,
    val tipsMinor: Long,
    val totalMinor: Long,
    val taxMinor: Long? = null,
    val commissionMinor: Long? = null,
    val driverNetMinor: Long? = null,
    val netTotalMinor: Long? = null,
    val legacyTrips: Int? = null
)

/**
 * One page of the per-trip driver earnings history.
 * [nextCursor] is the server's opaque keyset cursor; null means the last page.
 */
data class DriverEarningsTripPage(
    val items: List<DriverEarningsTrip>,
    val nextCursor: String? = null
)

/**
 * Per-trip earnings row — every field comes from the frozen fare snapshot and
 * recorded facts, never recomputed client-side. Nullable fields follow the
 * same missing-vs-zero rule as the aggregates: legacy `p0-v1` rows carry no
 * tax/commission/net breakdown and must be flagged, not zero-filled.
 */
data class DriverEarningsTrip(
    val tripId: String,
    val completedAt: String,
    val serviceTier: String,
    val paymentMethod: String,
    /** Rider gross (post-discount total the driver handles); never recomputed. */
    val fareMinor: Long,
    val taxMinor: Long? = null,
    val commissionMinor: Long? = null,
    val driverNetMinor: Long? = null,
    val tipMinor: Long = 0L,
    /** Truthful tip status; null = server did not disclose it (no claim made). */
    val tipStatus: dev.ridehailing.mobile.domain.trip.TipStatus? = null,
    /** Truthful money state; null = unknown, never "captured". */
    val paymentStatus: String? = null,
    /** True only when a cash-collection attestation exists for this trip. */
    val cashConfirmed: Boolean? = null,
    /** `p0-v1` rows: no breakdown exists; "không tách hoa hồng/thuế". */
    val priceVersion: String? = null,
    val currency: String = "VND"
)
