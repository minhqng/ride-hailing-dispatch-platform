package dev.ridehailing.mobile.presentation.rider.membership

import dev.ridehailing.mobile.domain.membership.MembershipTier
import org.junit.Assert.assertEquals
import org.junit.Test

class RiderMembershipFormattingTest {

    @Test
    fun `every tier has a Vietnamese name`() {
        assertEquals("Đồng", RiderMembershipFormatting.tierName(MembershipTier.BRONZE))
        assertEquals("Bạc", RiderMembershipFormatting.tierName(MembershipTier.SILVER))
        assertEquals("Vàng", RiderMembershipFormatting.tierName(MembershipTier.GOLD))
        assertEquals("Bạch kim", RiderMembershipFormatting.tierName(MembershipTier.PLATINUM))
        assertEquals("Hạng Vàng", RiderMembershipFormatting.tierTitle(MembershipTier.GOLD))
    }

    @Test
    fun `discount uses the server percentage`() {
        assertEquals("Giảm 5%", RiderMembershipFormatting.discountLabel(5))
    }

    @Test
    fun `max discount is formatted as whole VND`() {
        assertEquals("Tối đa 50.000 ₫", RiderMembershipFormatting.maxDiscountLabel(50_000L))
        assertEquals("Tối đa 1.250.000 ₫", RiderMembershipFormatting.maxDiscountLabel(1_250_000L))
    }

    @Test
    fun `stats keep the server window`() {
        assertEquals(
            "12 chuyến trong 30 ngày",
            RiderMembershipFormatting.tripsInWindowLabel(12, 30)
        )
        assertEquals(
            "1.250.000 ₫ trong 30 ngày",
            RiderMembershipFormatting.spendInWindowLabel(1_250_000L, 30)
        )
    }

    @Test
    fun `progress percentages are clamped and rounded`() {
        assertEquals("0%", RiderMembershipFormatting.percentLabel(-4.0))
        assertEquals("31%", RiderMembershipFormatting.percentLabel(30.6))
        assertEquals("100%", RiderMembershipFormatting.percentLabel(140.0))
    }

    @Test
    fun `override label is subtle and explicit`() {
        assertEquals("Ưu đãi thử nghiệm", RiderMembershipFormatting.OVERRIDE_LABEL)
    }

    @Test
    fun `remaining summary uses server values`() {
        assertEquals(
            "Còn 3 chuyến và 150.000 ₫",
            RiderMembershipFormatting.remainingLabel(3, 150_000L)
        )
        assertEquals("Còn 1 chuyến", RiderMembershipFormatting.remainingLabel(1, 0L))
    }
}
