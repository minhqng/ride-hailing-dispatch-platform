package dev.ridehailing.mobile.data.scheduled

import dev.ridehailing.mobile.data.remote.dto.GeoDto
import kotlinx.serialization.Serializable

/**
 * `POST /rides/scheduled` body. [stops] is ordered and omitted stops serialize
 * as an empty list, matching the Trip contract. [scheduledAt] is an ISO-8601
 * instant inside the server window (now +5m .. now +24h).
 */
@Serializable
data class CreateScheduledRideRequestDto(
    val pickup: GeoDto,
    val dropoff: GeoDto,
    val stops: List<GeoDto> = emptyList(),
    val serviceTier: String? = null,
    val paymentMethod: String? = null,
    val promoCode: String? = null,
    val scheduledAt: String
)

/** `POST /rides/scheduled` 201 response and `GET /rides/scheduled` list row. */
@Serializable
data class ScheduledRideDto(
    val scheduledRideId: String,
    val scheduledAt: String,
    val status: String = ""
)

/** `GET /rides/scheduled` envelope: `{"items":[...]}`. */
@Serializable
data class ScheduledRideListDto(
    val items: List<ScheduledRideDto> = emptyList()
)
