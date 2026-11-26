package dev.ridehailing.mobile.data.remote.dto

import kotlinx.serialization.Serializable

/** `GET /driver/earnings/summary` (DriverEarningsEndpoints.cs). */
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
    val byServiceTier: List<TierEarningsDto> = emptyList()
)

@Serializable
data class TierEarningsDto(
    val serviceTier: String,
    val trips: Int = 0,
    val grossFareMinor: Long = 0L,
    val tipsMinor: Long = 0L,
    val totalMinor: Long = 0L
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
    val totalMinor: Long = 0L
)
