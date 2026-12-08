package dev.ridehailing.mobile.data.remote.dto

import kotlinx.serialization.Serializable

/**
 * `GET /driver/rating-summary` response (`{ "average": 4.5|null, "count": 2 }`).
 *
 * Trip owns the rating rows. `average` is null exactly when `count` is zero;
 * the nullable score is the server's honest "no ratings yet", never a default.
 */
@Serializable
data class DriverRatingSummaryDto(
    val average: Double? = null,
    val count: Int = 0
)
