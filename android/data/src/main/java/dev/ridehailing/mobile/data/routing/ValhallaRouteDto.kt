package dev.ridehailing.mobile.data.routing

import kotlinx.serialization.Serializable

/** Gateway Valhalla route request; order is pickup then dropoff. */
@Serializable
data class ValhallaRouteRequestDto(
    val locations: List<ValhallaLocationDto>,
    val costing: String = "auto",
    val units: String = "kilometers",
    val language: String = "vi-VN",
)

@Serializable
data class ValhallaLocationDto(
    val lat: Double,
    val lon: Double,
)

/** The subset of the Valhalla `/route` response the Rider map consumes. */
@Serializable
data class ValhallaRouteResponseDto(
    val trip: ValhallaTripDto,
)

@Serializable
data class ValhallaTripDto(
    val summary: ValhallaSummaryDto? = null,
    val legs: List<ValhallaLegDto> = emptyList(),
)

@Serializable
data class ValhallaSummaryDto(
    val length: Double = 0.0,
    val time: Double = 0.0,
)

@Serializable
data class ValhallaLegDto(
    val shape: String,
)
