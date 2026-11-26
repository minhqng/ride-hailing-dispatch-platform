package dev.ridehailing.mobile.domain.driver

/**
 * Driver earnings projection capability (`GET /driver/earnings/summary|daily`).
 *
 * The projection is Trip-owned and gross: fare + Rider tip, never a payout,
 * commission or tax statement. Fixture/legacy wiring does not implement this
 * port, so production home state stays `Unavailable` instead of inventing an
 * income amount.
 */
interface DriverEarningsRepository {
    /** A backend without the earnings endpoints fails with [UnsupportedOperationException]. */
    suspend fun getEarningsSummary(days: Int = 30): Result<DriverEarningsSummary>

    suspend fun getDailyEarnings(days: Int = 30): Result<DriverDailyEarnings>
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
    val byServiceTier: List<ServiceTierEarnings> = emptyList()
)

data class ServiceTierEarnings(
    val serviceTier: String,
    val trips: Int,
    val grossFareMinor: Long,
    val tipsMinor: Long,
    val totalMinor: Long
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
    val totalMinor: Long
)
