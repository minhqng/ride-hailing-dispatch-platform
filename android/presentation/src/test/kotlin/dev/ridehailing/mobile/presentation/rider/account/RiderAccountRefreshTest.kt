package dev.ridehailing.mobile.presentation.rider.account

import dev.ridehailing.mobile.domain.membership.MembershipBenefits
import dev.ridehailing.mobile.domain.membership.MembershipStats
import dev.ridehailing.mobile.domain.membership.MembershipTier
import dev.ridehailing.mobile.domain.membership.RiderMembership
import dev.ridehailing.mobile.presentation.rider.membership.RiderMembershipUiState
import java.time.Instant
import kotlin.time.Duration.Companion.seconds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * The account tab's automatic membership poll must keep the settled card (or
 * its error) on screen while a 30s refresh is in flight, so the skeleton only
 * appears for the first read.
 */
class RiderAccountRefreshTest {

    private fun membership() = RiderMembership(
        riderId = "rider-a",
        tier = MembershipTier.BRONZE,
        isOverride = false,
        benefits = MembershipBenefits(
            discountPercent = 5,
            discountBps = 500,
            maxDiscountMinor = 10_000L
        ),
        stats = MembershipStats(
            from = Instant.EPOCH,
            to = Instant.EPOCH,
            windowDays = 30,
            completedTrips = 0,
            spendMinor = 0L
        ),
        nextTier = MembershipTier.SILVER,
        progress = null,
        updatedAt = Instant.EPOCH
    )

    @Test
    fun `automatic refresh keeps the settled membership card`() {
        val content = RiderMembershipUiState.Content(membership())

        assertSame(
            content,
            retainedMembershipState(RiderMembershipUiState.Loading, content)
        )
        assertSame(
            content,
            retainedMembershipState(content, lastSettled = null)
        )
    }

    @Test
    fun `automatic refresh preserves an error for the manual retry`() {
        val error = RiderMembershipUiState.Error("offline", retryable = true)

        assertSame(
            error,
            retainedMembershipState(RiderMembershipUiState.Loading, error)
        )
    }

    @Test
    fun `first read and terminal states keep their real state`() {
        assertSame(
            RiderMembershipUiState.Loading,
            retainedMembershipState(RiderMembershipUiState.Loading, lastSettled = null)
        )
        assertSame(
            RiderMembershipUiState.Unauthenticated,
            retainedMembershipState(
                RiderMembershipUiState.Unauthenticated,
                lastSettled = RiderMembershipUiState.Content(membership())
            )
        )
        assertSame(
            RiderMembershipUiState.Loading,
            retainedMembershipState(
                RiderMembershipUiState.Loading,
                lastSettled = RiderMembershipUiState.Unauthenticated
            )
        )
    }

    @Test
    fun `account polls every thirty seconds`() {
        assertEquals(30.seconds, RiderAccountRefreshInterval)
    }
}
