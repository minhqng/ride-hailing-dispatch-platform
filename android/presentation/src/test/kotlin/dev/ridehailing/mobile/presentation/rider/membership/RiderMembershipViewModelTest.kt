package dev.ridehailing.mobile.presentation.rider.membership

import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.membership.MembershipBenefits
import dev.ridehailing.mobile.domain.membership.MembershipProgress
import dev.ridehailing.mobile.domain.membership.MembershipRepository
import dev.ridehailing.mobile.domain.membership.MembershipStats
import dev.ridehailing.mobile.domain.membership.MembershipTier
import dev.ridehailing.mobile.domain.membership.RiderMembership
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RiderMembershipViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun goldMembership() = RiderMembership(
        riderId = "rider-1",
        tier = MembershipTier.GOLD,
        isOverride = false,
        benefits = MembershipBenefits(
            discountPercent = 5,
            discountBps = 500,
            maxDiscountMinor = 50_000L
        ),
        stats = MembershipStats(
            from = Instant.parse("2026-10-28T00:00:00Z"),
            to = Instant.parse("2026-11-27T00:00:00Z"),
            windowDays = 30,
            completedTrips = 12,
            spendMinor = 1_250_000L
        ),
        nextTier = MembershipTier.PLATINUM,
        progress = MembershipProgress(
            nextTier = MembershipTier.PLATINUM,
            tripsRequired = 40,
            spendRequiredMinor = 4_000_000L,
            tripsRemaining = 28,
            spendRemainingMinor = 2_750_000L,
            tripsProgressPercent = 30.0,
            spendProgressPercent = 31.25,
            overallProgressPercent = 30.6
        ),
        updatedAt = Instant.parse("2026-11-27T08:00:00Z")
    )

    @Test
    fun `success exposes the server membership`() = runTest {
        val repository = FakeMembershipRepository(Result.success(goldMembership()))
        val viewModel = RiderMembershipViewModel(repository)

        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as RiderMembershipUiState.Content
        assertEquals(MembershipTier.GOLD, content.data.tier)
        assertEquals(1, repository.calls)
    }

    @Test
    fun `gold tier formats five percent and max discount`() = runTest {
        val repository = FakeMembershipRepository(Result.success(goldMembership()))
        val viewModel = RiderMembershipViewModel(repository)

        testDispatcher.scheduler.advanceUntilIdle()

        val membership = (viewModel.uiState.value as RiderMembershipUiState.Content).data
        assertEquals(MembershipTier.GOLD, membership.tier)
        assertEquals("Giảm 5%", RiderMembershipFormatting.discountLabel(membership.benefits.discountPercent))
        assertEquals(
            "Tối đa 50.000 ₫",
            RiderMembershipFormatting.maxDiscountLabel(membership.benefits.maxDiscountMinor)
        )
        assertEquals("Hạng Vàng", RiderMembershipFormatting.tierTitle(membership.tier))
    }

    @Test
    fun `transient error is retryable and retry reloads`() = runTest {
        val repository = FakeMembershipRepository(
            Result.failure(AppErrorException(AppError.Transient("Membership is temporarily unavailable.")))
        )
        val viewModel = RiderMembershipViewModel(repository)

        testDispatcher.scheduler.advanceUntilIdle()

        val error = viewModel.uiState.value as RiderMembershipUiState.Error
        assertTrue(error.retryable)

        repository.result = Result.success(goldMembership())
        viewModel.retry()
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as RiderMembershipUiState.Content
        assertEquals(MembershipTier.GOLD, content.data.tier)
        assertEquals(2, repository.calls)
    }

    @Test
    fun `unauthenticated response is terminal for the section`() = runTest {
        val repository = FakeMembershipRepository(
            Result.failure(AppErrorException(AppError.Auth("Authentication required.")))
        )
        val viewModel = RiderMembershipViewModel(repository)

        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(viewModel.uiState.value is RiderMembershipUiState.Unauthenticated)
    }

    @Test
    fun `non retryable failure hides retry`() = runTest {
        val repository = FakeMembershipRepository(
            Result.failure(AppErrorException(AppError.Validation("Invalid membership payload.")))
        )
        val viewModel = RiderMembershipViewModel(repository)

        testDispatcher.scheduler.advanceUntilIdle()

        val error = viewModel.uiState.value as RiderMembershipUiState.Error
        assertFalse(error.retryable)
    }

    private class FakeMembershipRepository(
        var result: Result<RiderMembership>
    ) : MembershipRepository {
        var calls = 0

        override suspend fun getMine(): Result<RiderMembership> {
            calls++
            return result
        }
    }
}
