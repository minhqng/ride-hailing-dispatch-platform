package dev.ridehailing.mobile.data.membership

import dev.ridehailing.mobile.domain.membership.MembershipBenefits
import dev.ridehailing.mobile.domain.membership.MembershipProgress
import dev.ridehailing.mobile.domain.membership.MembershipStats
import dev.ridehailing.mobile.domain.membership.MembershipTier
import dev.ridehailing.mobile.domain.membership.RiderMembership
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * Pure wire-to-domain mapping for Rider membership.
 *
 * The tier is parsed verbatim and fails closed on an unknown value: there is
 * no default tier and no count-based inference. Timestamps accept the .NET
 * serializer's ISO-8601 variants, including sub-second precision and a numeric
 * offset.
 */
object MembershipMapper {

    fun toDomain(dto: RiderMembershipDto): RiderMembership = RiderMembership(
        riderId = dto.riderId,
        tier = parseTier(dto.tier),
        isOverride = dto.isOverride,
        benefits = MembershipBenefits(
            discountPercent = dto.benefits.discountPercent,
            discountBps = dto.benefits.discountBps,
            maxDiscountMinor = dto.benefits.maxDiscountMinor
        ),
        stats = MembershipStats(
            from = parseInstant(dto.stats.from),
            to = parseInstant(dto.stats.to),
            windowDays = dto.stats.windowDays,
            completedTrips = dto.stats.completedTrips,
            spendMinor = dto.stats.spendMinor
        ),
        nextTier = dto.nextTier?.let(::parseTier),
        progress = dto.progress?.let(::toDomain),
        updatedAt = parseInstant(dto.updatedAt)
    )

    fun toDomain(dto: MembershipProgressDto): MembershipProgress = MembershipProgress(
        nextTier = parseTier(dto.nextTier),
        tripsRequired = dto.tripsRequired,
        spendRequiredMinor = dto.spendRequiredMinor,
        tripsRemaining = dto.tripsRemaining,
        spendRemainingMinor = dto.spendRemainingMinor,
        tripsProgressPercent = dto.tripsProgressPercent,
        spendProgressPercent = dto.spendProgressPercent,
        overallProgressPercent = dto.overallProgressPercent
    )

    fun parseTier(raw: String): MembershipTier {
        val normalized = raw.trim()
        return MembershipTier.entries.firstOrNull { it.name.equals(normalized, ignoreCase = true) }
            ?: throw IllegalArgumentException("Unknown membership tier: $raw")
    }

    fun parseInstant(raw: String): Instant {
        val value = raw.trim()
        // OffsetDateTime accepts both `Z` and `+07:00`, with optional
        // fractional seconds. Instant.parse is the strict fast path; the
        // local-time fallback covers a backend that serializes without a zone.
        return runCatching { OffsetDateTime.parse(value).toInstant() }
            .recoverCatching { Instant.parse(value) }
            .recoverCatching { LocalDateTime.parse(value).toInstant(ZoneOffset.UTC) }
            .getOrElse { throw IllegalArgumentException("Invalid ISO-8601 timestamp: $raw", it) }
    }
}
