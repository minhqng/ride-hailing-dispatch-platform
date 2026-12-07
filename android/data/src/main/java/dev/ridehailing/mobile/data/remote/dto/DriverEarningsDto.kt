package dev.ridehailing.mobile.data.remote.dto

import kotlinx.serialization.Serializable

/**
 * `GET /driver/earnings/summary` (DriverEarningsEndpoints.cs).
 *
 * Financial-correctness fields are nullable so a backend that
 * predates the contract still parses: an omitted field must render as absent,
 * never as a fake zero amount. A genuine server zero stays a zero.
 */
@Serializable
data class DriverEarningsSummaryDto(
    val driverId: String,
    val currency: String = "VND",
    val from: String,
    val to: String,
    val completedTrips: Int = 0,
    val paymentAuthorizedTrips: Int = 0,
    val capturedTrips: Int = 0,
    val grossFareMinor: Long = 0L,
    val tipsMinor: Long = 0L,
    val totalMinor: Long = 0L,
    val taxMinor: Long? = null,
    val commissionMinor: Long? = null,
    val driverNetMinor: Long? = null,
    val netTotalMinor: Long? = null,
    val byServiceTier: List<TierEarningsDto> = emptyList(),
    val legacyTrips: Int? = null
)

@Serializable
data class TierEarningsDto(
    val serviceTier: String,
    val trips: Int = 0,
    val grossFareMinor: Long = 0L,
    val tipsMinor: Long = 0L,
    val totalMinor: Long = 0L,
    val taxMinor: Long? = null,
    val commissionMinor: Long? = null,
    val driverNetMinor: Long? = null,
    val netTotalMinor: Long? = null,
    val legacyTrips: Int? = null
)

/** `GET /driver/earnings/daily` (DriverEarningsEndpoints.cs). */
@Serializable
data class DriverDailyEarningsDto(
    val driverId: String,
    val currency: String = "VND",
    val from: String,
    val to: String,
    val days: List<DailyEarningsDto> = emptyList()
)

@Serializable
data class DailyEarningsDto(
    val date: String,
    val trips: Int = 0,
    val paymentAuthorizedTrips: Int = 0,
    val capturedTrips: Int = 0,
    val grossFareMinor: Long = 0L,
    val tipsMinor: Long = 0L,
    val totalMinor: Long = 0L,
    val taxMinor: Long? = null,
    val commissionMinor: Long? = null,
    val driverNetMinor: Long? = null,
    val netTotalMinor: Long? = null,
    val legacyTrips: Int? = null
)

/**
 * `GET /driver/earnings/trips?limit&cursor` page for the driver's completed trips, keyset-paginated
 * newest-first. [nextCursor] is opaque; null means the last page.
 */
@Serializable
data class DriverEarningsTripPageDto(
    val items: List<DriverEarningsTripDto> = emptyList(),
    val nextCursor: String? = null
)

/**
 * Per-trip earnings row. Nullable fields keep the
 * missing-vs-zero distinction: legacy `p0-v1` rows carry no breakdown
 * and must render flagged, never as computed zeros.
 */
@Serializable
data class DriverEarningsTripDto(
    val tripId: String,
    val completedAt: String,
    val serviceTier: String = "MOTORBIKE",
    val paymentMethod: String = "CASH",
    /** Rider gross (post-discount total the driver handles). */
    val fareMinor: Long,
    val taxMinor: Long? = null,
    val commissionMinor: Long? = null,
    val driverNetMinor: Long? = null,
    val tipMinor: Long = 0L,
    /** NONE / RECORDED_NOT_COLLECTED / OUT_OF_BAND. */
    val tipStatus: String? = null,
    /** Truthful money state. */
    val paymentStatus: String? = null,
    /** True only when a cash-collection attestation exists. */
    val cashConfirmed: Boolean? = null,
    val priceVersion: String? = null,
    val currency: String = "VND"
)
