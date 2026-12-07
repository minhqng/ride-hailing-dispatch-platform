package dev.ridehailing.mobile.presentation.rider.membership

import dev.ridehailing.mobile.domain.membership.MembershipTier
import dev.ridehailing.mobile.presentation.designsystem.components.formatFareAmount
import java.util.Locale

/**
 * Vietnamese presentation strings for server-supplied membership data.
 * Nothing here derives a tier or a discount; values are only formatted.
 */
object RiderMembershipFormatting {

    const val OVERRIDE_LABEL = "Ưu đãi thử nghiệm"

    fun tierName(tier: MembershipTier): String = when (tier) {
        MembershipTier.BRONZE -> "Đồng"
        MembershipTier.SILVER -> "Bạc"
        MembershipTier.GOLD -> "Vàng"
        MembershipTier.PLATINUM -> "Bạch kim"
    }

    fun tierTitle(tier: MembershipTier): String = "Hạng ${tierName(tier)}"

    fun discountLabel(discountPercent: Int): String = "Giảm $discountPercent%"

    fun maxDiscountLabel(maxDiscountMinor: Long): String =
        "Tối đa ${formatVnd(maxDiscountMinor)}"

    fun tripsInWindowLabel(completedTrips: Int, windowDays: Int): String =
        "$completedTrips chuyến trong $windowDays ngày"

    fun spendInWindowLabel(spendMinor: Long, windowDays: Int): String =
        "${formatVnd(spendMinor)} trong $windowDays ngày"

    fun nextTierLabel(nextTier: MembershipTier): String =
        "Tiến độ lên hạng ${tierName(nextTier)}"

    fun percentLabel(value: Double): String =
        String.format(Locale.US, "%.0f%%", value.coerceIn(0.0, 100.0))

    fun remainingLabel(tripsRemaining: Int, spendRemainingMinor: Long): String {
        val trips = "$tripsRemaining chuyến"
        return if (spendRemainingMinor > 0L) {
            "Còn $trips và ${formatVnd(spendRemainingMinor)}"
        } else {
            "Còn $trips"
        }
    }

    /**
     * Whole-đồng VND formatting; server amounts carry no minor-unit decimals.
     * Delegates to [formatFareAmount] so a membership figure and a trip fare for
     * the same amount never render two different currency forms.
     */
    fun formatVnd(amountMinor: Long): String = formatFareAmount(amountMinor, "VND")
}
