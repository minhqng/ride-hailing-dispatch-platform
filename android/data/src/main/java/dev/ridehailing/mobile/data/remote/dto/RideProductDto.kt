package dev.ridehailing.mobile.data.remote.dto

import kotlinx.serialization.Serializable

/** `GET /rides?limit&cursor` page (Trip RiderProductEndpoints.cs). */
@Serializable
data class RideHistoryPageDto(
    val items: List<RideHistoryItemDto> = emptyList(),
    val nextCursor: String? = null
)

@Serializable
data class RideHistoryItemDto(
    val tripId: String,
    val state: String,
    val statusVersion: Long = 0L,
    val serviceTier: String = "MOTORBIKE",
    val paymentMethod: String = "CASH",
    val pickup: GeoDto,
    val dropoff: GeoDto,
    val fare: FareDto,
    val createdAt: String,
    val lastUpdatedAt: String,
    val arrivedAt: String? = null,
    val completedAt: String? = null
)

/** `GET /rides/{tripId}/receipt` (terminal Trips only). */
@Serializable
data class RideReceiptDto(
    val tripId: String,
    val state: String,
    val serviceTier: String = "MOTORBIKE",
    val paymentMethod: String = "CASH",
    val pickup: GeoDto,
    val dropoff: GeoDto,
    val distanceKm: Double = 0.0,
    val fare: ReceiptFareDto,
    val payment: ReceiptPaymentDto,
    val driverId: String? = null,
    val requestedAt: String,
    val arrivedAt: String? = null,
    val completedAt: String? = null,
    val rating: RideRatingDto? = null
)

@Serializable
data class ReceiptFareDto(
    val fareMinor: Long,
    val tipMinor: Long = 0L,
    val discountMinor: Long = 0L,
    val totalMinor: Long,
    val chargedMinor: Long,
    val currency: String
)

@Serializable
data class ReceiptPaymentDto(
    val method: String,
    val authorized: Boolean,
    val status: String
)

/** `POST /rides/{tripId}/rating` body/response. */
@Serializable
data class RateRideRequestDto(
    val stars: Int,
    val tipMinor: Long = 0L
)

@Serializable
data class RideRatingDto(
    val tripId: String,
    val stars: Int,
    val tipMinor: Long = 0L,
    val driverId: String = "",
    val createdAt: String
)
