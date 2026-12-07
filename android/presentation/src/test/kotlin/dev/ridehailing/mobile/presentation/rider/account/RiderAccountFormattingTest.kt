package dev.ridehailing.mobile.presentation.rider.account

import dev.ridehailing.mobile.domain.membership.MembershipBenefits
import dev.ridehailing.mobile.domain.membership.MembershipStats
import dev.ridehailing.mobile.domain.membership.MembershipTier
import dev.ridehailing.mobile.domain.membership.RiderMembership
import dev.ridehailing.mobile.presentation.rider.membership.RiderMembershipUiState
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The account header may only repeat a session display name supplied by
 * composition. These proofs keep the fallback brand copy and initials stable;
 * no test supplies a fabricated profile.
 */
class RiderAccountFormattingTest {

    @Test
    fun `missing or blank display names use the TỚI account fallback`() {
        assertEquals("Tài khoản TỚI", accountDisplayName(null))
        assertEquals("Tài khoản TỚI", accountDisplayName(""))
        assertEquals("Tài khoản TỚI", accountDisplayName("   "))
        assertEquals("TỚI", accountInitials(null))
        assertEquals("TỚI", accountInitials("   "))
    }

    @Test
    fun `a real display name is trimmed and reduced to two initials`() {
        assertEquals("Nguyễn An", accountDisplayName("  Nguyễn An  "))
        assertEquals("NA", accountInitials("  Nguyễn An  "))
        assertEquals("NA", accountInitials("nguyễn an"))
    }

    @Test
    fun `a single word name keeps one initial`() {
        assertEquals("An", accountDisplayName(" An "))
        assertEquals("A", accountInitials(" An "))
    }

    @Test
    fun `the account identifier comes only from the canonical membership read`() {
        assertEquals("rider-7", riderAccountIdentifier(RiderMembershipUiState.Content(membership(" rider-7 "))))
        assertEquals("rider-7", riderAccountIdentifier(RiderMembershipUiState.Content(membership("rider-7"))))
    }

    @Test
    fun `an unavailable membership never becomes an invented identifier`() {
        assertEquals(AccountIdentifierUnavailable, riderAccountIdentifier(null))
        assertEquals(
            AccountIdentifierUnavailable,
            riderAccountIdentifier(RiderMembershipUiState.Loading)
        )
        assertEquals(
            AccountIdentifierUnavailable,
            riderAccountIdentifier(RiderMembershipUiState.Unauthenticated)
        )
        assertEquals(
            AccountIdentifierUnavailable,
            riderAccountIdentifier(
                RiderMembershipUiState.Error(message = "offline", retryable = true)
            )
        )
    }

    @Test
    fun `a blank server identifier is treated as unavailable`() {
        assertEquals(
            AccountIdentifierUnavailable,
            riderAccountIdentifier(RiderMembershipUiState.Content(membership("   ")))
        )
    }

    private fun membership(riderId: String) = RiderMembership(
        riderId = riderId,
        tier = MembershipTier.GOLD,
        isOverride = false,
        benefits = MembershipBenefits(discountPercent = 5, discountBps = 500, maxDiscountMinor = 50_000),
        stats = MembershipStats(
            from = Instant.EPOCH,
            to = Instant.EPOCH,
            windowDays = 30,
            completedTrips = 0,
            spendMinor = 0
        ),
        nextTier = null,
        progress = null,
        updatedAt = Instant.EPOCH
    )
}
