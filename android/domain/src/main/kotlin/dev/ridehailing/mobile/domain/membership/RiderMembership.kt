package dev.ridehailing.mobile.domain.membership

import java.time.Instant

/**
 * Canonical Rider membership tier as published by `GET /membership/me`.
 * The tier is always server-supplied; the client never infers one from
 * spend or trip counts.
 */
enum class MembershipTier {
    BRONZE,
    SILVER,
    GOLD,
    PLATINUM
}

/** Discount entitlements granted by the current tier. */
data class MembershipBenefits(
    val discountPercent: Int,
    val discountBps: Int,
    val maxDiscountMinor: Long
)

/** Completed-trip window that feeds the tier ladder. */
data class MembershipStats(
    val from: Instant,
    val to: Instant,
    val windowDays: Int,
    val completedTrips: Int,
    val spendMinor: Long
)

/**
 * Server-computed progress toward [nextTier]. All percentages are already
 * clamped/derived server-side; presentation only formats them.
 */
data class MembershipProgress(
    val nextTier: MembershipTier,
    val tripsRequired: Int,
    val spendRequiredMinor: Long,
    val tripsRemaining: Int,
    val spendRemainingMinor: Long,
    val tripsProgressPercent: Double,
    val spendProgressPercent: Double,
    val overallProgressPercent: Double
)

/**
 * Rider membership projection. [nextTier] and [progress] are both null for
 * the highest tier (or when the server cannot compute a ladder); neither is
 * synthesized locally.
 */
data class RiderMembership(
    val riderId: String,
    val tier: MembershipTier,
    val isOverride: Boolean,
    val benefits: MembershipBenefits,
    val stats: MembershipStats,
    val nextTier: MembershipTier?,
    val progress: MembershipProgress?,
    val updatedAt: Instant
)

/** Rider-scoped read of the authenticated account's membership. */
interface MembershipRepository {
    suspend fun getMine(): Result<RiderMembership>
}
