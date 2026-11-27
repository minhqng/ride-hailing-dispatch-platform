package dev.ridehailing.mobile.data.membership

import kotlinx.serialization.Serializable

/**
 * Wire DTOs for `GET /membership/me` (Trip MembershipEndpoints.cs).
 * Timestamps stay strings at the wire boundary; the mapper owns tolerant
 * ISO-8601 parsing so offsets and fractional seconds are accepted.
 */
@Serializable
data class RiderMembershipDto(
    val riderId: String,
    val tier: String,
    val isOverride: Boolean = false,
    val benefits: MembershipBenefitsDto,
    val stats: MembershipStatsDto,
    val nextTier: String? = null,
    val progress: MembershipProgressDto? = null,
    val updatedAt: String
)

@Serializable
data class MembershipBenefitsDto(
    val discountPercent: Int,
    val discountBps: Int,
    val maxDiscountMinor: Long
)

@Serializable
data class MembershipStatsDto(
    val from: String,
    val to: String,
    val windowDays: Int,
    val completedTrips: Int,
    val spendMinor: Long
)

@Serializable
data class MembershipProgressDto(
    val nextTier: String,
    val tripsRequired: Int,
    val spendRequiredMinor: Long,
    val tripsRemaining: Int,
    val spendRemainingMinor: Long,
    val tripsProgressPercent: Double,
    val spendProgressPercent: Double,
    val overallProgressPercent: Double
)
